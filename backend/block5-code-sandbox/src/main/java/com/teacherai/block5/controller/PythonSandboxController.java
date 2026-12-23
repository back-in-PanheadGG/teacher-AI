package com.teacherai.block5.controller;

import com.teacherai.block5.runtime.DebugRuntimeAdapter;
import com.teacherai.block5.runtime.PythonRuntimeAdapter;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import java.security.Principal;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.sandbox.*;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final Principal teacher;
    private final ObjectProvider<ActorContextProvider> actors;
    private final ObjectProvider<PublishedCourseQueryService> courses;
    private final String python;
    private final Semaphore slots = new Semaphore(10);
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public PythonSandboxController(LessonCodeQueryService lessons, ObjectMapper json, Principal teacher,
                                   String python) {
        this(lessons, json, teacher, python, null, null);
    }

    @Autowired
    public PythonSandboxController(LessonCodeQueryService lessons, ObjectMapper json, Principal teacher,
                                   @Value("${app.sandbox.python:python}") String python,
                                   ObjectProvider<ActorContextProvider> actors,
                                   ObjectProvider<PublishedCourseQueryService> courses) {
        this.actors = actors;
        this.courses = courses;
        this.teacher = teacher;
        this.lessons = lessons;
        this.json = json;
        this.python = python;
    }

    // Keep the role separate even if a teacher ID literally starts with "student:".
    private record Owner(boolean student, String id) {}

    private Owner currentOwner() {
        var provider = actors == null ? null : actors.getIfAvailable();
        if (provider == null) return new Owner(false, teacher.getName());
        var actor = provider.currentActor();
        if (actor == null || actor.effectiveId() == null || actor.effectiveId().isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        String id = actor.effectiveId();
        return new Owner(actor.isStudent(), actor.isStudent() ? "student:" + id : id);
    }

    private Session require(String id) {
        Owner owner = currentOwner();
        Session session = sessions.get(id);
        if (session == null) throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND);
        if (!session.owner.equals(owner)) throw new BusinessException(ErrorCode.FORBIDDEN);
        session.lastUse = System.nanoTime();
        return session;
    }

    @PostMapping
    public ApiResponse<CodeSessionDTO> create(@RequestBody CreateCodeSessionRequest req) {
        Owner owner = currentOwner();
        if (owner.student() && req.versionId() != null && courses != null) {
            var query = courses.getIfAvailable();
            if (query != null && !query.isCodeSandboxAllowedForPublishedVersion(req.versionId())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "当前课程未发布或不支持代码调试");
            }
        }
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
                    session.runtime.capabilities(), "READY"));
        } catch (RuntimeException failure) {
            slots.release();
            throw failure;
        }
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable String id) throws IOException {
        Session session = require(id);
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
    public ApiResponse<DebugCommandAckDTO> command(@PathVariable String id, @RequestBody DebugCommandRequest cmd) {
        return ApiResponse.ok(require(id).execute(cmd));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<CloseCodeSessionDTO> close(@PathVariable String id) {
        require(id).dispose();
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
        final Owner owner;
        final DebugRuntimeAdapter runtime = new PythonRuntimeAdapter(python, json);
        final List<SseEmitter> listeners = new CopyOnWriteArrayList<>();
        volatile long lastUse = System.nanoTime();
        String status = "READY";
        DebugEventDTO last;
        boolean closed;

        Session(Owner owner, String source) {
            this.owner = owner;
            runtime.startSession(id, "python", source, this::publish);
        }

        synchronized DebugCommandAckDTO execute(DebugCommandRequest req) {
            if (closed) throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND);
            runtime.executeCommand(id, req);
            if (req.command() == DebugCommandType.STOP) status = "STOPPED";
            return new DebugCommandAckDTO(true, status);
        }

        private void publish(DebugEventDTO event) {
            last = event;
            status = event.eventType().name();
            for (var listener : listeners) {
                try {
                    listener.send(SseEmitter.event().name("debug_event").data(event));
                } catch (IOException | IllegalStateException disconnected) {
                    listeners.remove(listener);
                }
            }
        }

        synchronized void dispose() {
            if (!sessions.remove(id, this)) return;
            closed = true;
            runtime.destroySession(id);
            slots.release();
            listeners.forEach(SseEmitter::complete);
            listeners.clear();
        }
    }
}
