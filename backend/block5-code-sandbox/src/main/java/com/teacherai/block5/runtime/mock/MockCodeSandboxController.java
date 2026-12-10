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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 区块 5 Mock 步进调试控制器：遵循统一调试协议（REST 指令 + SSE 事件流），
 * 供 Swagger 聚合展示与组长前端 Tab 4 断点高亮、单步执行与变量观测演示。
 */
@RestController
@RequestMapping("/api/code-sessions")
@ConditionalOnProperty(name = "teacherai.mock.block5-runtime", havingValue = "true", matchIfMissing = true)
public class MockCodeSandboxController {

    private static final int MAX_SESSIONS = 10;
    private static final List<String> CAPABILITIES = List.of("BREAKPOINT", "STEP_OVER", "INSPECT_LOCALS", "TIMEOUT_GUARD");
    private static final List<String> BLACKLIST = List.of("import os", "subprocess", "socket", "__import__", "eval(");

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
                session.stepIndex = 0;
                session.status = "RUNNING";
                int targetLine = session.breakpoints.isEmpty() ? 1 : session.breakpoints.first();
                session.currentLine = Math.min(targetLine, session.totalLines);
                session.status = "PAUSED";
                session.pushEvent(new DebugEventDTO(
                        sessionId, DebugEventType.PAUSED, session.currentLine,
                        session.mockLocalsForLine(session.currentLine),
                        "[Mock Runtime] 已在第 " + session.currentLine + " 行命中暂停\n",
                        "暂停于第 " + session.currentLine + " 行"
                ));
            }
            case STEP -> {
                if (session.currentLine >= session.totalLines) {
                    finishSession(session);
                } else {
                    session.currentLine++;
                    session.stepIndex++;
                    session.status = "PAUSED";
                    session.pushEvent(new DebugEventDTO(
                            sessionId, DebugEventType.PAUSED, session.currentLine,
                            session.mockLocalsForLine(session.currentLine),
                            "[step] line " + session.currentLine + ": total=" + (session.stepIndex * 10) + "\n",
                            "单步步进至第 " + session.currentLine + " 行"
                    ));
                }
            }
            case CONTINUE -> {
                Integer nextBp = session.breakpoints.higher(session.currentLine);
                if (nextBp != null && nextBp <= session.totalLines) {
                    session.currentLine = nextBp;
                    session.stepIndex++;
                    session.status = "PAUSED";
                    session.pushEvent(new DebugEventDTO(
                            sessionId, DebugEventType.PAUSED, session.currentLine,
                            session.mockLocalsForLine(session.currentLine),
                            "[continue] 命中下一断点第 " + session.currentLine + " 行\n",
                            "命中断点第 " + session.currentLine + " 行"
                    ));
                } else {
                    finishSession(session);
                }
            }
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

    private void finishSession(MockDebugSession session) {
        session.status = "COMPLETED";
        session.pushEvent(new DebugEventDTO(
                session.sessionId, DebugEventType.COMPLETED, null,
                Map.of("total", "100", "status", "done"),
                "final total = 100\n",
                "程序执行完成"
        ));
    }

    private MockDebugSession requireSession(String sessionId) {
        MockDebugSession s = sessions.get(sessionId);
        if (s == null) {
            throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND, "调试会话不存在: " + sessionId);
        }
        return s;
    }

    private static final class MockDebugSession {
        final String sessionId;
        final String versionId;
        final String codeBlockId;
        final String language;
        final String sourceCode;
        final int totalLines;
        final TreeSet<Integer> breakpoints = new TreeSet<>();
        final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();
        volatile String status = "READY";
        volatile int currentLine = 0;
        volatile int stepIndex = 0;

        MockDebugSession(String sessionId, String versionId, String codeBlockId, String language, String sourceCode) {
            this.sessionId = sessionId;
            this.versionId = versionId;
            this.codeBlockId = codeBlockId;
            this.language = language;
            this.sourceCode = sourceCode;
            this.totalLines = Math.max(1, sourceCode.split("\\R").length);
        }

        CodeSessionDTO toDto() {
            return new CodeSessionDTO(sessionId, versionId, codeBlockId, language, sourceCode, CAPABILITIES, status);
        }

        Map<String, String> mockLocalsForLine(int line) {
            Map<String, String> locals = new LinkedHashMap<>();
            locals.put("nums", "[10, 20, 30, 40]");
            locals.put("i", String.valueOf(Math.max(0, stepIndex)));
            locals.put("val", String.valueOf(Math.min(40, (stepIndex + 1) * 10)));
            locals.put("total", String.valueOf((stepIndex + 1) * 10));
            locals.put("line", String.valueOf(line));
            return locals;
        }

        void pushEvent(DebugEventDTO event) {
            for (SseEmitter emitter : List.copyOf(emitters)) {
                try {
                    emitter.send(SseEmitter.event().name("debug_event").data(event));
                } catch (IOException | IllegalStateException ex) {
                    emitters.remove(emitter);
                }
            }
        }
    }
}
