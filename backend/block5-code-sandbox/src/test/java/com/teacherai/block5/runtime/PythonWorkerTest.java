package com.teacherai.block5.runtime;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.sandbox.DebugCommandRequest;
import com.teacherai.contract.sandbox.DebugCommandType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;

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

    @Test void rejectsImportsAndCapsExecution() {
        var error = assertThrows(BusinessException.class, () -> new PythonWorker(PYTHON, json, "import os"));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.SANDBOX_SECURITY_BLOCKED);
        for (String code : List.of("while True: pass", "print('字' * 20000)")) {
            try (var worker = new PythonWorker(PYTHON, json, code)) {
                var end = worker.exchange(new DebugCommandRequest(DebugCommandType.RUN, List.of()));
                assertThat(end.status()).isEqualTo("TIMEOUT");
                assertThat(end.output().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(16384);
            }
        }
    }
}
