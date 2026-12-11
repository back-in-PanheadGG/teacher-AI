package com.teacherai.block5.runtime.mock;

import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.lesson.CodeBlockDTO;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.sandbox.CloseCodeSessionDTO;
import com.teacherai.contract.sandbox.CodeSessionDTO;
import com.teacherai.contract.sandbox.CreateCodeSessionRequest;
import com.teacherai.contract.sandbox.DebugCommandAckDTO;
import com.teacherai.contract.sandbox.DebugCommandRequest;
import com.teacherai.contract.sandbox.DebugCommandType;
import com.teacherai.contract.sandbox.DebugEventDTO;
import com.teacherai.contract.sandbox.DebugEventType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntPredicate;

/**
 * 区块 5 Mock 步进调试控制器：遵循统一调试协议（REST 指令 + SSE 事件流），
 * 供 Swagger 聚合展示与组长前端 Tab 4 断点高亮、单步执行与变量观测演示。
 *
 * <p>本轮增强：</p>
 * <ul>
 *   <li>请求携带 {@code customCode}（单变量对照变体）时优先在同等沙箱按其逐行模拟；</li>
 *   <li>{@code locals} 使用确定性顺序（按变量名排序）并做 ≤200 字符单值截断，保证前端步骤 Diff 稳定；</li>
 *   <li>死循环 / 非法操作等安全熔断时推送带清晰中文教学提示的 {@code TIMEOUT} / {@code ERROR} 事件。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/code-sessions")
@ConditionalOnProperty(name = "teacherai.mock.block5-runtime", havingValue = "true", matchIfMissing = true)
public class MockCodeSandboxController {

    private static final int MAX_SESSIONS = 10;
    private static final int MAX_LOCAL_VALUE_LEN = 200;
    private static final int MAX_STDOUT_LEN = 16 * 1024;
    private static final List<String> CAPABILITIES = List.of("BREAKPOINT", "STEP_OVER", "INSPECT_LOCALS", "TIMEOUT_GUARD", "MOCK_RUNTIME");
    private static final List<String> BLACKLIST = List.of("import os", "subprocess", "socket", "__import__", "eval(");
    private static final String TIMEOUT_MESSAGE =
            "执行超过 5 秒超时阈值（可能存在死循环，例如链表指针形成了环），沙箱已安全中止。";
    private static final String ERROR_MESSAGE =
            "代码包含被禁止的操作或发生运行错误（如 import os / 文件 IO），已按安全策略中止。";

    private final LessonCodeQueryService lessonCodeQueryService;
    private final ConcurrentHashMap<String, MockDebugSession> sessions = new ConcurrentHashMap<>();

    public MockCodeSandboxController(LessonCodeQueryService lessonCodeQueryService) {
        this.lessonCodeQueryService = lessonCodeQueryService;
    }

    @PostMapping
    public ApiResponse<CodeSessionDTO> createSession(@RequestBody CreateCodeSessionRequest req) {
        if (sessions.size() >= MAX_SESSIONS) {
            throw new BusinessException(ErrorCode.SANDBOX_CAPACITY_FULL);
        }
        String language;
        String sourceCode;
        String versionId = req == null ? null : req.versionId();
        String codeBlockId = req == null ? null : req.codeBlockId();

        if (req != null && req.customCode() != null && !req.customCode().isBlank()) {
            // 单变量对照变体：优先使用前端传入的变体源码，同等安全隔离沙箱内模拟运行
            sourceCode = req.customCode();
            language = (req.language() == null || req.language().isBlank()) ? "python" : req.language();
        } else if (versionId != null && codeBlockId != null) {
            CodeBlockDTO block = lessonCodeQueryService.getCodeBlock(versionId, codeBlockId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.BLOCK_NOT_FOUND, "未找到代码块: " + codeBlockId));
            language = block.language();
            sourceCode = block.sourceCode();
        } else {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请提供 (versionId + codeBlockId) 或 customCode");
        }

        for (String forbidden : BLACKLIST) {
            if (sourceCode.contains(forbidden)) {
                throw new BusinessException(ErrorCode.SANDBOX_SECURITY_BLOCKED, "检测到高危关键字: " + forbidden);
            }
        }

        String sessionId = "dbg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        MockDebugSession session = new MockDebugSession(sessionId, versionId, codeBlockId, language, sourceCode);
        sessions.put(sessionId, session);
        return ApiResponse.ok(session.toDto());
    }

    @GetMapping(value = "/{sessionId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(@PathVariable String sessionId) {
        MockDebugSession session = requireSession(sessionId);
        SseEmitter emitter = new SseEmitter(600_000L);
        session.emitters.add(emitter);
        emitter.onCompletion(() -> session.emitters.remove(emitter));
        emitter.onTimeout(() -> {
            session.emitters.remove(emitter);
            emitter.complete();
        });
        emitter.onError(ex -> session.emitters.remove(emitter));
        try {
            emitter.send(SseEmitter.event().name("connected").data(sessionId));
        } catch (IOException | IllegalStateException ex) {
            session.emitters.remove(emitter);
            emitter.completeWithError(ex);
        }
        return emitter;
    }

    @PostMapping("/{sessionId}/commands")
    public ApiResponse<DebugCommandAckDTO> sendCommand(@PathVariable String sessionId,
                                                       @RequestBody DebugCommandRequest req) {
        MockDebugSession session = requireSession(sessionId);
        if (req == null || req.command() == null) {
            throw new BusinessException(ErrorCode.INVALID_DEBUG_COMMAND, "调试指令不能为空");
        }
        DebugCommandType cmd = req.command();
        switch (cmd) {
            case SET_BREAKPOINT -> {
                session.breakpoints.clear();
                if (req.breakpoints() != null) {
                    session.breakpoints.addAll(req.breakpoints());
                }
            }
            case RUN -> {
                session.frameIndex = -1;
                session.advance(line -> session.breakpoints.isEmpty() || session.breakpoints.contains(line));
            }
            case STEP -> session.advance(line -> true);
            case CONTINUE -> session.advance(session.breakpoints::contains);
            case STOP -> {
                session.status = "STOPPED";
                session.pushEvent(new DebugEventDTO(
                        sessionId, DebugEventType.COMPLETED, null,
                        Map.of(), "[Mock Runtime] 调试会话已手动停止\n", "用户主动结束调试"
                ));
            }
        }
        return ApiResponse.ok(new DebugCommandAckDTO(true, session.status));
    }

    @DeleteMapping("/{sessionId}")
    public ApiResponse<CloseCodeSessionDTO> closeSession(@PathVariable String sessionId) {
        MockDebugSession removed = sessions.remove(sessionId);
        if (removed == null) {
            throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND, "调试会话不存在: " + sessionId);
        }
        for (SseEmitter emitter : List.copyOf(removed.emitters)) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
        }
        removed.emitters.clear();
        return ApiResponse.ok(new CloseCodeSessionDTO(true, true));
    }

    /**
     * 供单元测试读取某会话已推送过的事件快照（不改动对外 REST 契约）。
     */
    List<DebugEventDTO> eventHistory(String sessionId) {
        MockDebugSession session = sessions.get(sessionId);
        return session == null ? List.of() : List.copyOf(session.history);
    }

    private MockDebugSession requireSession(String sessionId) {
        MockDebugSession s = sessions.get(sessionId);
        if (s == null) {
            throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND, "调试会话不存在: " + sessionId);
        }
        return s;
    }

    private static Map<String, String> stableLocals(Map<String, String> locals) {
        Map<String, String> ordered = new TreeMap<>();
        if (locals != null) {
            for (Map.Entry<String, String> entry : locals.entrySet()) {
                ordered.put(entry.getKey(), truncate(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(ordered);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_LOCAL_VALUE_LEN ? value : value.substring(0, MAX_LOCAL_VALUE_LEN);
    }

    private static String capStdout(String stdoutDelta) {
        if (stdoutDelta == null) {
            return null;
        }
        return stdoutDelta.length() <= MAX_STDOUT_LEN ? stdoutDelta : stdoutDelta.substring(0, MAX_STDOUT_LEN);
    }

    /** 归一化：locals 确定性排序 + 单值 ≤200 截断 + stdout ≤16KB 截断，保证事件序列化稳定。 */
    private static DebugEventDTO normalize(DebugEventDTO event) {
        return new DebugEventDTO(
                event.sessionId(),
                event.eventType(),
                event.currentLine(),
                stableLocals(event.locals()),
                capStdout(event.stdoutDelta()),
                event.message()
        );
    }

    private static boolean looksLikeInfiniteLoop(String source) {
        if (source == null) {
            return false;
        }
        String lower = source.toLowerCase();
        return lower.contains("while true") || lower.contains("while 1") || lower.contains("iter(int, 1)");
    }

    private static boolean looksLikeRuntimeError(String source) {
        if (source == null) {
            return false;
        }
        String lower = source.toLowerCase();
        return lower.contains("raise ") || lower.contains("1/0") || lower.contains("zerodivisionerror")
                || lower.contains("open(");
    }

    private static final class MockDebugSession {
        final String sessionId;
        final String versionId;
        final String codeBlockId;
        final String language;
        final String sourceCode;
        final MockDebugTrace trace;
        final TreeSet<Integer> breakpoints = new TreeSet<>();
        final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<DebugEventDTO> history = new CopyOnWriteArrayList<>();
        final boolean timeoutDemo;
        final boolean errorDemo;
        volatile String status = "READY";
        int frameIndex = -1;

        MockDebugSession(String sessionId, String versionId, String codeBlockId, String language, String sourceCode) {
            this.sessionId = sessionId;
            this.versionId = versionId;
            this.codeBlockId = codeBlockId;
            this.language = language;
            this.sourceCode = sourceCode;
            this.trace = MockDebugTrace.forSource(language, sourceCode);
            this.timeoutDemo = looksLikeInfiniteLoop(sourceCode);
            this.errorDemo = !this.timeoutDemo && looksLikeRuntimeError(sourceCode);
        }

        CodeSessionDTO toDto() {
            return new CodeSessionDTO(sessionId, versionId, codeBlockId, language, sourceCode, CAPABILITIES, status);
        }

        void advance(IntPredicate shouldPause) {
            // 安全熔断优先：命中死循环 / 非法操作时直接推送教学化 TIMEOUT / ERROR，绝不空转
            if (timeoutDemo) {
                status = "TIMEOUT";
                pushEvent(new DebugEventDTO(sessionId, DebugEventType.TIMEOUT, null, Map.of(), "", TIMEOUT_MESSAGE));
                return;
            }
            if (errorDemo) {
                status = "ERROR";
                pushEvent(new DebugEventDTO(sessionId, DebugEventType.ERROR, null, Map.of(), "", ERROR_MESSAGE));
                return;
            }
            StringBuilder output = new StringBuilder();
            while (++frameIndex < trace.frames().size()) {
                var frame = trace.frames().get(frameIndex);
                output.append(frame.outputBefore());
                if (shouldPause.test(frame.line())) {
                    status = "PAUSED";
                    pushEvent(new DebugEventDTO(sessionId, DebugEventType.PAUSED, frame.line(),
                            frame.locals(), output.toString(), "模拟暂停于第 " + frame.line() + " 行"));
                    return;
                }
            }
            if ("COMPLETED".equals(status)) {
                return;
            }
            status = "COMPLETED";
            output.append(trace.finalOutput());
            String message = trace.finalOutput().isEmpty() ? "模拟步进结束，当前代码无预设执行结果" : "模拟演示完成";
            pushEvent(new DebugEventDTO(sessionId, DebugEventType.COMPLETED, null, trace.finalLocals(),
                    output.toString(), message));
        }

        void pushEvent(DebugEventDTO event) {
            DebugEventDTO normalized = normalize(event);
            history.add(normalized);
            for (SseEmitter emitter : List.copyOf(emitters)) {
                try {
                    emitter.send(SseEmitter.event().name("debug_event").data(normalized));
                } catch (IOException | IllegalStateException ex) {
                    emitters.remove(emitter);
                }
            }
        }
    }
}
