package com.teacherai.block5.runtime;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.sandbox.CodePreflightResultDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Each worker owns one interpreter. The deadline includes both pipe writes and reads. */
public final class PythonWorker implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(PythonWorker.class);

    public record Reply(String status, Integer line, Map<String, String> values, String output, String message, String rule) {
        public Reply(String status, Integer line, Map<String, String> values, String output, String message) {
            this(status, line, values, output, message, null);
        }
    }

    private final Process child;
    private final BufferedReader reader;
    private final BufferedWriter writer;
    private final ObjectMapper json;

    public PythonWorker(String python, ObjectMapper json, String source) {
        this(python, json, source, false);
    }

    private PythonWorker(String python, ObjectMapper json, String source, boolean checkOnly) {
        this.json = json;
        try {
            String script = new ClassPathResource("sandbox/debug.py").getContentAsString(StandardCharsets.UTF_8);
            ProcessBuilder builder = new ProcessBuilder(python, "-I", "-S", "-X", "utf8", "-c",
                    "import base64;exec(base64.b64decode('" + java.util.Base64.getEncoder()
                            .encodeToString(script.getBytes(StandardCharsets.UTF_8)) + "'))");
            builder.environment().keySet().removeIf(k -> !k.equalsIgnoreCase("SystemRoot")
                    && !k.equalsIgnoreCase("WINDIR") && !k.equalsIgnoreCase("PATH"));
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            child = builder.start();
            reader = child.inputReader(StandardCharsets.UTF_8);
            writer = child.outputWriter(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "无法启动 Python，请检查解释器配置",
                    Map.of("runtimeAvailable", false));
        }
        Reply reply = exchange(Map.of("source", source, "checkOnly", checkOnly));
        if (!"READY".equals(reply.status())) {
            close();
            boolean blocked = "BLOCKED".equals(reply.status());
            log.warn("Python sandbox rejected code: status={}, rule={}, line={}, message={}",
                    reply.status(), reply.rule(), reply.line(), reply.message());
            Map<String, Object> detail = new LinkedHashMap<>();
            if (reply.rule() != null) {
                detail.put("rule", reply.rule());
            }
            if (reply.line() != null) {
                detail.put("line", reply.line());
            }
            detail.put("status", reply.status());
            throw new BusinessException(
                    blocked ? ErrorCode.SANDBOX_SECURITY_BLOCKED : ErrorCode.BAD_REQUEST,
                    reply.message(),
                    detail
            );
        }
    }

    /** 仅运行 AST 与编译预检，不启动调试会话也不常驻进程。 */
    public static CodePreflightResultDTO preflight(String python, ObjectMapper json, String source) {
        if (source == null || source.isBlank()) {
            return CodePreflightResultDTO.fail("EMPTY_SOURCE", null, "代码内容为空");
        }
        try (PythonWorker worker = new PythonWorker(python, json, source, true)) {
            return CodePreflightResultDTO.ok();
        } catch (BusinessException ex) {
            String rule = null;
            Integer line = null;
            if (ex.getDetail() instanceof Map<?, ?> map) {
                Object r = map.get("rule");
                Object l = map.get("line");
                if (r != null) {
                    rule = String.valueOf(r);
                }
                if (l instanceof Number n) {
                    line = n.intValue();
                }
            }
            return CodePreflightResultDTO.fail(
                    rule != null ? rule : ex.getErrorCode().name(),
                    line,
                    ex.getMessage()
            );
        }
    }

    public Reply exchange(Object request) {
        var task = new FutureTask<>(() -> {
            writer.write(json.writeValueAsString(request));
            writer.newLine();
            writer.flush();
            String response = reader.readLine();
            if (response == null) throw new IOException("Python worker exited");
            return json.readValue(response, Reply.class);
        });
        Thread.startVirtualThread(task);
        try {
            return task.get(4, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            task.cancel(true);
            close();
            return new Reply("TIMEOUT", null, Map.of(), "", "执行超过 4 秒，请检查循环或计算规模", "EXECUTION_TIMEOUT");
        } catch (Exception failure) {
            task.cancel(true);
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            close();
            return new Reply("ERROR", null, Map.of(), "", "解释器异常退出，请检查代码和内存占用", "WORKER_CRASHED");
        }
    }

    @Override
    public void close() {
        try {
            child.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (RuntimeException ignored) {
        }
        child.destroyForcibly();
        try {
            child.waitFor(1000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        try {
            writer.close();
        } catch (IOException ignored) {
        }
        try {
            reader.close();
        } catch (IOException ignored) {
        }
    }
}
