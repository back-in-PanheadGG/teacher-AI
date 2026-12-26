package com.teacherai.block5.controller;

import com.teacherai.block5.runtime.DebugRuntimeAdapter;
import com.teacherai.block5.runtime.PythonRuntimeAdapter;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import java.security.Principal;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodeBlockDTO;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@RestController
@RequestMapping("/api/code-sessions")
@ConditionalOnProperty(name = "teacherai.mock.block5-runtime", havingValue = "false")
public class PythonSandboxController {
    static final int MAX_SESSIONS_PER_USER = 3;
    static final int MAX_GLOBAL_SESSIONS = 10;

    private final LessonCodeQueryService lessons;
    private final ObjectProvider<LessonSnapshotQueryService> snapshots;
    private final ObjectMapper json;
    private final Principal teacher;
    private final ObjectProvider<ActorContextProvider> actors;
    private final ObjectProvider<PublishedCourseQueryService> courses;
    private final String python;
    private final Semaphore slots = new Semaphore(MAX_GLOBAL_SESSIONS);
    private final ConcurrentHashMap<Owner, AtomicInteger> activeByOwner = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public PythonSandboxController(LessonCodeQueryService lessons, ObjectMapper json, Principal teacher,
                                   String python) {
        this(lessons, null, json, teacher, python, null, null);
    }

    @Autowired
    public PythonSandboxController(LessonCodeQueryService lessons,
                                   ObjectProvider<LessonSnapshotQueryService> snapshots,
                                   ObjectMapper json, Principal teacher,
                                   @Value("${app.sandbox.python:python}") String python,
                                   ObjectProvider<ActorContextProvider> actors,
                                   ObjectProvider<PublishedCourseQueryService> courses) {
        this.snapshots = snapshots;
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

    private void requirePublishedSandboxAllowedForStudent(String versionId) {
        if (versionId == null || versionId.isBlank()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "学生端必须绑定已发布的编程课程版本才能使用代码沙箱");
        }
        var query = courses == null ? null : courses.getIfAvailable();
        if (query == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "课程发布校验服务不可用，拒绝学生端代码沙箱请求");
        }
        if (!query.isCodeSandboxAllowedForPublishedVersion(versionId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前课程未发布、已撤回发布或不支持代码调试");
        }
    }

    private Session require(String id, boolean enforcePublishedCheck) {
        Owner owner = currentOwner();
        Session session = sessions.get(id);
        if (session == null) throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND);
        if (!session.owner.equals(owner)) throw new BusinessException(ErrorCode.FORBIDDEN);
        if (enforcePublishedCheck && owner.student()) {
            try {
                requirePublishedSandboxAllowedForStudent(session.versionId);
            } catch (BusinessException revoked) {
                session.dispose();
                throw revoked;
            }
        }
        session.lastUse = System.nanoTime();
        return session;
    }

    private void acquireQuota(Owner owner) {
        boolean[] acquiredUser = {false};
        activeByOwner.compute(owner, (k, counter) -> {
            if (counter == null) {
                acquiredUser[0] = true;
                return new AtomicInteger(1);
            }
            if (counter.get() >= MAX_SESSIONS_PER_USER) {
                return counter;
            }
            counter.incrementAndGet();
            acquiredUser[0] = true;
            return counter;
        });
        if (!acquiredUser[0]) {
            throw new BusinessException(ErrorCode.SANDBOX_CAPACITY_FULL, "当前用户活跃调试会话已达上限，请先关闭旧会话");
        }
        if (!slots.tryAcquire()) {
            releaseUserSlot(owner);
            throw new BusinessException(ErrorCode.SANDBOX_CAPACITY_FULL);
        }
    }

    private void releaseUserSlot(Owner owner) {
        activeByOwner.computeIfPresent(owner, (k, counter) -> {
            int remaining = counter.decrementAndGet();
            return remaining <= 0 ? null : counter;
        });
    }

    private void releaseQuota(Owner owner) {
        releaseUserSlot(owner);
        slots.release();
    }

    int availableGlobalSlots() {
        return slots.availablePermits();
    }

    int activeSessionCountForOwner(boolean student, String id) {
        String keyId = student ? "student:" + id : id;
        AtomicInteger count = activeByOwner.get(new Owner(student, keyId));
        return count == null ? 0 : count.get();
    }

    @PostMapping
    public ApiResponse<CodeSessionDTO> create(@RequestBody CreateCodeSessionRequest req) {
        Owner owner = currentOwner();
        if (owner.student()) {
            requirePublishedSandboxAllowedForStudent(req.versionId());
        }
        String source = req.customCode();
        String language = req.language();
        if (source == null || source.isBlank()) {
            if (req.versionId() == null || req.codeBlockId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST);
            var block = loadCodeBlock(owner, req.versionId(), req.codeBlockId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.BLOCK_NOT_FOUND));
            source = block.sourceCode();
            language = block.language();
        }
        if (language != null && !language.isBlank() && !"python".equalsIgnoreCase(language))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "当前运行时仅支持 Python");
        if (source == null || source.isBlank() || source.length() > 65536 || source.lines().count() > 5000)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请提供不超过 5000 行、65536 字符的代码");

        acquireQuota(owner);
        AtomicBoolean quotaReleased = new AtomicBoolean(false);
        try {
            Session session = new Session(owner, req.versionId(), req.codeBlockId(), source, quotaReleased);
            sessions.put(session.id, session);
            return ApiResponse.ok(new CodeSessionDTO(session.id, req.versionId(), req.codeBlockId(), "python", source,
                    session.runtime.capabilities(), "READY"));
        } catch (Throwable failure) {
            if (quotaReleased.compareAndSet(false, true)) {
                releaseQuota(owner);
            }
            if (failure instanceof RuntimeException re) throw re;
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "沙箱会话创建失败");
        }
    }

    private java.util.Optional<CodeBlockDTO> loadCodeBlock(Owner owner, String versionId, String codeBlockId) {
        if (owner.student() && snapshots != null) {
            var snapshotQuery = snapshots.getIfAvailable();
            if (snapshotQuery != null) {
                return snapshotQuery.findVersionSnapshot(versionId)
                        .flatMap(s -> s.blocks().stream()
                                .filter(b -> b.blockType() == BlockType.CODE && b.codePayload() != null
                                        && codeBlockId.equals(b.blockId()))
                                .findFirst()
                                .map(b -> new CodeBlockDTO(s.versionId(), b.blockId(), b.title(),
                                        b.codePayload().language(), b.codePayload().sourceCode())));
            }
        }
        return lessons.getCodeBlock(versionId, codeBlockId);
    }

    @GetMapping(value = "/{id}/events",
            produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public SseEmitter events(@PathVariable String id) throws IOException {
        Session session = require(id, true);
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
        return ApiResponse.ok(require(id, true).execute(cmd));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<CloseCodeSessionDTO> close(@PathVariable String id) {
        require(id, false).dispose();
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
        final String versionId;
        final String codeBlockId;
        final AtomicBoolean quotaReleased;
        final DebugRuntimeAdapter runtime = new PythonRuntimeAdapter(python, json);
        final List<SseEmitter> listeners = new CopyOnWriteArrayList<>();
        volatile long lastUse = System.nanoTime();
        String status = "READY";
        DebugEventDTO last;
        boolean closed;

        Session(Owner owner, String versionId, String codeBlockId, String source, AtomicBoolean quotaReleased) {
            this.owner = owner;
            this.versionId = versionId;
            this.codeBlockId = codeBlockId;
            this.quotaReleased = quotaReleased;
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
            if (closed) return;
            closed = true;
            sessions.remove(id, this);
            try {
                runtime.destroySession(id);
            } finally {
                if (quotaReleased.compareAndSet(false, true)) {
                    releaseQuota(owner);
                }
                listeners.forEach(SseEmitter::complete);
                listeners.clear();
            }
        }
    }
}
