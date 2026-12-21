package com.teacherai.block5.runtime;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Each worker owns one interpreter. The deadline includes both pipe writes and reads. */
public final class PythonWorker implements AutoCloseable {
    public record Reply(String status, Integer line, Map<String, String> values, String output, String message) {}

    private final Process child;
    private final BufferedReader reader;
    private final BufferedWriter writer;
    private final ObjectMapper json;

    public PythonWorker(String python, ObjectMapper json, String source) {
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
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "无法启动 Python，请检查解释器配置", java.util.Map.of("runtimeAvailable", false));
        }
        Reply reply = exchange(Map.of("source", source));
        if (!"READY".equals(reply.status())) {
            close();
            throw new BusinessException("BLOCKED".equals(reply.status())
                    ? ErrorCode.SANDBOX_SECURITY_BLOCKED : ErrorCode.BAD_REQUEST, reply.message());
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
            close();
            return new Reply("TIMEOUT", null, Map.of(), "", "执行超过 4 秒，请检查循环或计算规模");
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            close();
            return new Reply("ERROR", null, Map.of(), "", "解释器异常退出，请检查代码和内存占用");
        }
    }

    @Override public void close() {
        child.destroyForcibly();
        try {
            child.waitFor(500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
