package com.teacherai.block5.controller;

import com.teacherai.block5.runtime.PythonWorker;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.sandbox.*;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/code-sessions")
@ConditionalOnProperty(name = "teacherai.mock.block5-runtime", havingValue = "false")
public class PythonSandboxController {
    private final LessonCodeQueryService lessons;
    private final ObjectMapper json;
    private final String python;
    private final Semaphore slots = new Semaphore(10);
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public PythonSandboxController(LessonCodeQueryService lessons, ObjectMapper json,
                                   @Value("${app.sandbox.python:python}") String python) {
        this.lessons = lessons;
        this.json = json;
        this.python = python;
    }

    private Session require(String id, String owner) {
        Session session = sessions.get(id);
        if (session == null) throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND);
        if (!session.owner.equals(owner)) throw new BusinessException(ErrorCode.FORBIDDEN);
        session.lastUse = System.nanoTime();
        return session;
    }

    @PostMapping
    public ApiResponse<CodeSessionDTO> create(@RequestBody CreateCodeSessionRequest req,
                                              @RequestAttribute("teacherai.teacherId") String owner) {
        String source = req.customCode();
        String language = req.language();
        if (source == null || source.isBlank()) {
            if (req.versionId() == null || req.codeBlockId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST);
            var block = lessons.getCodeBlock(req.versionId(), req.codeBlockId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BLOCK_NOT_FOUND));
            source = block.sourceCode();
            language = block.language();
        }
        if (language != null && !language.isBlank() && !"python".equalsIgnoreCase(language))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "当前运行时仅支持 Python");
        if (source == null || source.isBlank() || source.length() > 65536 || source.lines().count() > 5000)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请提供不超过 5000 行、65536 字符的代码");
        if (!slots.tryAcquire()) throw new BusinessException(ErrorCode.SANDBOX_CAPACITY_FULL);
        try {
            Session session = new Session(owner, source);
            sessions.put(session.id, session);
            return ApiResponse.ok(new CodeSessionDTO(session.id, req.versionId(), req.codeBlockId(), "python", source,
                    List.of("BREAKPOINT", "STEP", "INSPECT_LOCALS", "TIMEOUT_GUARD", "PYTHON"), "READY"));
        } catch (RuntimeException failure) {
            slots.release();
            throw failure;
        }
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable String id,
                             @RequestAttribute("teacherai.teacherId") String owner) throws IOException {
        Session session = require(id, owner);
        synchronized (session) {
            if (session.closed) throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND);
            SseEmitter stream = new SseEmitter(180000L);
            stream.onCompletion(() -> session.listeners.remove(stream));
            stream.onTimeout(() -> session.listeners.remove(stream));
            stream.onError(error -> session.listeners.remove(stream));
            stream.send(SseEmitter.event().name("connected").data(id));
            if (session.last != null) stream.send(SseEmitter.event().name("debug_event").data(session.last));
            session.listeners.add(stream);
            return stream;
        }
    }

    @PostMapping("/{id}/commands")
    public ApiResponse<DebugCommandAckDTO> command(@PathVariable String id, @RequestBody DebugCommandRequest cmd,
                                                   @RequestAttribute("teacherai.teacherId") String owner) {
        return ApiResponse.ok(require(id, owner).execute(cmd));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<CloseCodeSessionDTO> close(@PathVariable String id,
                                                 @RequestAttribute("teacherai.teacherId") String owner) {
        require(id, owner).dispose();
        return ApiResponse.ok(new CloseCodeSessionDTO(true, true));
    }

    @Scheduled(fixedDelay = 30000)
    void reap() {
        sessions.values().forEach(s -> {
            if (System.nanoTime() - s.lastUse > TimeUnit.MINUTES.toNanos(3)) s.dispose();
        });
    }

    @PreDestroy void shutdown() { sessions.values().forEach(Session::dispose); }

    private final class Session {
        final String id = IdGenerator.prefixed("dbg-", 24);
        final String owner;
        final String source;
        final List<SseEmitter> listeners = new CopyOnWriteArrayList<>();
        volatile long lastUse = System.nanoTime();
        PythonWorker worker;
        String status = "READY";
        List<Integer> points = List.of();
        DebugEventDTO last;
        boolean closed;

        Session(String owner, String source) {
            this.owner = owner;
            this.source = source;
            worker = new PythonWorker(python, json, source);
        }

        synchronized DebugCommandAckDTO execute(DebugCommandRequest req) {
            if (closed) throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND);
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
                    publish(new DebugEventDTO(id, DebugEventType.COMPLETED, null, Map.of(), "", "已停止"));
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
                    publish(new DebugEventDTO(id, DebugEventType.valueOf(status), reply.line(), reply.values(),
                            reply.output(), reply.message()));
                }
            }
            return new DebugCommandAckDTO(true, status);
        }

        private void publish(DebugEventDTO event) {
            last = event;
            for (var listener : listeners) {
                try {
                    listener.send(SseEmitter.event().name("debug_event").data(event));
                } catch (IOException | IllegalStateException disconnected) {
                    listeners.remove(listener);
                }
            }
        }

        private void stopWorker() {
            if (worker != null) worker.close();
            worker = null;
        }

        synchronized void dispose() {
            if (!sessions.remove(id, this)) return;
            closed = true;
            stopWorker();
            slots.release();
            listeners.forEach(SseEmitter::complete);
            listeners.clear();
        }
    }
}
