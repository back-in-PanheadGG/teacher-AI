package com.teacherai.block5.runtime;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.sandbox.CodePreflightResultDTO;
import com.teacherai.contract.sandbox.DebugCommandRequest;
import com.teacherai.contract.sandbox.DebugCommandType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PythonWorkerTest {
    private static final String PYTHON = System.getProperty("app.sandbox.python", "python");
    private final ObjectMapper json = new ObjectMapper();

    @BeforeAll static void interpreterAvailable() throws InterruptedException {
        try {
            assumeTrue(new ProcessBuilder(PYTHON, "-I", "-S", "-c",
                    "import sys;sys.exit(sys.version_info < (3,10))").start().waitFor() == 0);
        } catch (IOException missing) {
            assumeTrue(false, "Python is optional for mock-only installations");
        }
    }

    @Test void observesRealStateAndContinues() {
        try (var worker = new PythonWorker(PYTHON, json, "x = 17\nx *= 3\nprint(x)")) {
            var before = worker.exchange(new DebugCommandRequest(DebugCommandType.RUN, List.of(2)));
            assertThat(before.line()).isEqualTo(2);
            assertThat(before.values()).containsEntry("x", "17");
            var after = worker.exchange(new DebugCommandRequest(DebugCommandType.STEP, List.of()));
            assertThat(after.values()).containsEntry("x", "51");
            var done = worker.exchange(new DebugCommandRequest(DebugCommandType.CONTINUE, List.of()));
            assertThat(done.status()).isEqualTo("COMPLETED");
            assertThat(done.output()).isEqualTo("51\n");
        }
    }

    @Test void supportsMainEntryGuardAndStandardTeachingSyntax() {
        String binarySearch = """
                def binary_search(nums, target):
                    \"\"\"在升序列表 nums 中查找 target 的下标；找不到时返回 -1。\"\"\"
                    left: int = 0
                    right: int = len(nums) - 1
                    while left <= right:
                        mid = (left + right) // 2
                        if nums[mid] == target:
                            return mid
                        elif nums[mid] < target:
                            left = mid + 1
                        else:
                            right = mid - 1
                    return -1

                if __name__ == "__main__":
                    data = [1, 3, 5, 7, 9]
                    for _ in range(1):
                        print(binary_search(data, 7))
                        print(binary_search(data, 4))
                        print(binary_search(data, 9))
                """;
        CodePreflightResultDTO check = PythonWorker.preflight(PYTHON, json, binarySearch);
        assertThat(check.valid()).isTrue();

        try (var worker = new PythonWorker(PYTHON, json, binarySearch)) {
            var paused = worker.exchange(new DebugCommandRequest(DebugCommandType.RUN, List.of(6)));
            assertThat(paused.status()).isEqualTo("PAUSED");
            assertThat(paused.line()).isEqualTo(6);
            assertThat(paused.values()).containsKeys("left", "right", "target");

            var stepped = worker.exchange(new DebugCommandRequest(DebugCommandType.STEP, List.of()));
            assertThat(stepped.status()).isEqualTo("PAUSED");
            assertThat(stepped.values()).containsKey("mid");

            var done = worker.exchange(new DebugCommandRequest(DebugCommandType.CONTINUE, List.of()));
            assertThat(done.status()).isEqualTo("COMPLETED");
            assertThat(done.output()).isEqualTo("3\n-1\n4\n");
        }
    }

    @Test void rejectsImportsAndCapsExecution() {
        var error = assertThrows(BusinessException.class, () -> new PythonWorker(PYTHON, json, "import os"));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.SANDBOX_SECURITY_BLOCKED);
        assertThat(error.getMessage()).contains("第 1 行").contains("Import");
        assertThat(error.getDetail()).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) error.getDetail()).get("line")).isEqualTo(1);

        for (String code : List.of("while True: pass", "print('字' * 20000)")) {
            try (var worker = new PythonWorker(PYTHON, json, code)) {
                var end = worker.exchange(new DebugCommandRequest(DebugCommandType.RUN, List.of()));
                assertThat(end.status()).isEqualTo("TIMEOUT");
                assertThat(end.output().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(16384);
            }
        }
    }

    @Test void keepsSecurityBoundaryTightWithSanitizedRuleAndLineDiagnostics() {
        List<String> forbiddenSamples = List.of(
                "x = 1\neval('1+1')",
                "open('secret.txt')",
                "__import__('os')",
                "a = ().__class__.__bases__",
                "__name__ = 'hacked'",
                "from math import sqrt\nprint(sqrt(4))"
        );
        for (String code : forbiddenSamples) {
            CodePreflightResultDTO result = PythonWorker.preflight(PYTHON, json, code);
            assertThat(result.valid()).as("应拦截危险代码: %s", code).isFalse();
            assertThat(result.rule()).isNotBlank();
            assertThat(result.line()).isNotNull().isPositive();
            assertThat(result.message()).contains("第 " + result.line() + " 行");
        }
    }
}
