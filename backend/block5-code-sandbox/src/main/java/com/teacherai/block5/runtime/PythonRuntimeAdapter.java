package com.teacherai.block5.runtime;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.sandbox.*;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** One instance per debug session. The gateway serializes commands and disposal. */
public final class PythonRuntimeAdapter implements DebugRuntimeAdapter {
    private final String python;
    private final ObjectMapper json;
    private PythonWorker worker;
    private Consumer<DebugEventDTO> sink;
    private String source;
    private String status = "READY";
    private List<Integer> points = List.of();

    public PythonRuntimeAdapter(String python, ObjectMapper json) {
        this.python = python;
        this.json = json;
    }

    @Override public String runtimeMode() { return "PYTHON"; }
    @Override public List<String> supportedLanguages() { return List.of("python"); }
    @Override public List<String> capabilities() {
        return List.of("BREAKPOINT", "STEP", "INSPECT_LOCALS", "TIMEOUT_GUARD", "PYTHON");
    }

    @Override public void startSession(String id, String language, String source, Consumer<DebugEventDTO> sink) {
        this.source = source;
        this.sink = sink;
        worker = new PythonWorker(python, json, source);
    }

    @Override public void executeCommand(String id, DebugCommandRequest req) {
        if (req.command() == null) throw new BusinessException(ErrorCode.INVALID_DEBUG_COMMAND);
        switch (req.command()) {
            case SET_BREAKPOINT -> {
                var lines = req.breakpoints();
                if (lines != null && (lines.size() > 5000 || lines.stream().anyMatch(n -> n == null || n < 1 || n > 5000)))
                    throw new BusinessException(ErrorCode.INVALID_DEBUG_COMMAND);
                points = lines == null ? List.of() : List.copyOf(lines);
            }
            case STOP -> {
                stopWorker();
                status = "STOPPED";
                sink.accept(new DebugEventDTO(id, DebugEventType.COMPLETED, null, Map.of(), "", "已停止"));
            }
            case RUN, STEP, CONTINUE -> {
                if (req.command() == DebugCommandType.RUN && !"READY".equals(status)) {
                    stopWorker();
                    worker = new PythonWorker(python, json, source);
                }
                if (worker == null || (req.command() == DebugCommandType.CONTINUE && !"PAUSED".equals(status)))
                    throw new BusinessException(ErrorCode.INVALID_DEBUG_COMMAND);
                var reply = worker.exchange(new DebugCommandRequest(req.command(), points));
                status = reply.status();
                if (!"PAUSED".equals(status)) stopWorker();
                DebugEventType eventType = parseEventType(status);
                sink.accept(new DebugEventDTO(id, eventType, reply.line(), reply.values(),
                        reply.output(), reply.message()));
            }
        }
    }

    private static DebugEventType parseEventType(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return DebugEventType.ERROR;
        }
        try {
            return DebugEventType.valueOf(rawStatus);
        } catch (IllegalArgumentException unknown) {
            return DebugEventType.ERROR;
        }
    }

    @Override public void destroySession(String id) { stopWorker(); }

    private void stopWorker() {
        if (worker != null) worker.close();
        worker = null;
    }
}
