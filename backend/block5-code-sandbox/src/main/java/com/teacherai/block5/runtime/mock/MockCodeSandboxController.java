package com.teacherai.block5.runtime.mock;

import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 *
 * <p>熔断判定只看屏蔽掉字符串字面量与注释后的代码，因此 {@code print("while True")}
 * 这类正常教学代码不会被误判为死循环。</p>
 */
@RestController
@RequestMapping("/api/code-sessions")
@ConditionalOnProperty(name = "teacherai.mock.block5-runtime", havingValue = "true", matchIfMissing = true)
public class MockCodeSandboxController {

    private static final int MAX_SESSIONS = 10;
    /** 单次输出上限 16KB，按 UTF-8 字节数计算（任务书第 61 行）。 */
    private static final int MAX_STDOUT_BYTES = 16 * 1024;
    /** 单会话可模拟的最大源码行数，避免超长代码把逐行快照放大成内存问题。 */
    private static final int MAX_SOURCE_LINES = 5000;
    /** 单会话保留的事件快照上限，避免反复调试时无限增长。 */
    private static final int MAX_EVENT_HISTORY = 200;
    private static final List<String> CAPABILITIES = List.of("BREAKPOINT", "STEP_OVER", "INSPECT_LOCALS", "TIMEOUT_GUARD", "MOCK_RUNTIME");
    private static final List<String> BLACKLIST = List.of("import os", "subprocess", "socket", "__import__", "eval(");
    private static final String TIMEOUT_MESSAGE =
            "执行超过 5 秒超时阈值（可能存在死循环，例如链表指针形成了环），沙箱已安全中止。";
    private static final String ERROR_MESSAGE =
            "代码包含被禁止的操作或发生运行错误（如 import os / 文件 IO），已按安全策略中止。";
    /** 死循环判定：词边界 + 条件数值化，覆盖 while True / while 1 / while 1.0 / while 0x1。 */
    private static final Pattern WHILE_LOOP = Pattern.compile(
            "\\bwhile\\s+([^:\\n]+):", Pattern.CASE_INSENSITIVE);
    /** 恒真条件字面量（支持 True / 1 / 1. / 1.0 / 0x1 / 0b1 / 0o1）。 */
    private static final Pattern TRUTHY_LITERAL = Pattern.compile(
            "^(?:true|1|1\\.0*|0x1|0b1|0o1)$", Pattern.CASE_INSENSITIVE);
    /** iter(int, 1) 无限迭代器。 */
    private static final Pattern INFINITE_ITER = Pattern.compile(
            "\\biter\\s*\\(\\s*int\\s*,\\s*1\\s*\\)", Pattern.CASE_INSENSITIVE);
    /** 显式抛错。 */
    private static final Pattern EXPLICIT_RAISE = Pattern.compile(
            "\\braise\\b|\\bZeroDivisionError\\b", Pattern.CASE_INSENSITIVE);
    /** 文件 IO。 */
    private static final Pattern FILE_IO = Pattern.compile("\\bopen\\s*\\(", Pattern.CASE_INSENSITIVE);
    /** 除零：覆盖 /、//、/=、//=，捕获分母字面量后再数值化判断，避免 0x2 误判、0.0/-0x0 漏判。 */
    private static final Pattern DIVISION = Pattern.compile(
            "/=?\\s*(-?(?:0[xX][0-9a-fA-F]+|0[bB][01]+|0[oO][0-7]+|\\d+(?:\\.\\d*)?|\\.\\d+))");

    private final LessonCodeQueryService lessonCodeQueryService;
    private final ObjectProvider<ActorContextProvider> actors;
    private final ObjectProvider<PublishedCourseQueryService> courses;
    private final ConcurrentHashMap<String, MockDebugSession> sessions = new ConcurrentHashMap<>();

    public MockCodeSandboxController() {
        this(null);
    }

    public MockCodeSandboxController(LessonCodeQueryService lessonCodeQueryService) {
        this(lessonCodeQueryService, null, null);
    }

    @Autowired
    public MockCodeSandboxController(LessonCodeQueryService lessonCodeQueryService,
                                     ObjectProvider<ActorContextProvider> actors,
                                     ObjectProvider<PublishedCourseQueryService> courses) {
        this.lessonCodeQueryService = lessonCodeQueryService;
        this.actors = actors;
        this.courses = courses;
    }

    private record Owner(boolean student, String id) {}

    private Owner currentOwner() {
        var provider = actors == null ? null : actors.getIfAvailable();
        if (provider == null) return new Owner(false, "teacher-demo-01");
        var actor = provider.currentActor();
        if (actor == null || actor.effectiveId() == null || actor.effectiveId().isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        String id = actor.effectiveId();
        return new Owner(actor.isStudent(), actor.isStudent() ? "student:" + id : id);
    }

    @PostMapping
    public ApiResponse<CodeSessionDTO> createSession(@RequestBody CreateCodeSessionRequest req) {
        Owner owner = currentOwner();
        String versionId = req == null ? null : req.versionId();
        if (owner.student()) {
            if (versionId == null || versionId.isBlank()) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "学生端必须绑定已发布的编程课程版本才能使用代码沙箱");
            }
            var query = courses == null ? null : courses.getIfAvailable();
            if (query != null && !query.isCodeSandboxAllowedForPublishedVersion(versionId)) {
                throw new BusinessException(ErrorCode.FORBIDDEN);
            }
        }
        if (sessions.size() >= MAX_SESSIONS) {
            throw new BusinessException(ErrorCode.SANDBOX_CAPACITY_FULL);
        }
        String language;
        String sourceCode;
        String codeBlockId = req == null ? null : req.codeBlockId();

        if (req != null && req.customCode() != null && !req.customCode().isBlank()) {
            // 单变量对照变体：优先使用前端传入的变体源码，同等安全隔离沙箱内模拟运行
            sourceCode = req.customCode();
            language = (req.language() == null || req.language().isBlank()) ? "python" : req.language();
        } else if (versionId != null && codeBlockId != null) {
            if (lessonCodeQueryService == null) throw new BusinessException(ErrorCode.BLOCK_NOT_FOUND);
            CodeBlockDTO block = lessonCodeQueryService.getCodeBlock(versionId, codeBlockId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.BLOCK_NOT_FOUND, "未找到代码块: " + codeBlockId));
            language = block.language();
            sourceCode = block.sourceCode();
        } else {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请提供 (versionId + codeBlockId) 或 customCode");
        }

        // 先做行数上限校验，再算一次“屏蔽字面量（含跨行三引号）后的代码”并复用
        int lineCount = sourceCode == null ? 0 : sourceCode.split("\\R", -1).length;
        if (lineCount > MAX_SOURCE_LINES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "代码行数超过模拟上限 " + MAX_SOURCE_LINES + " 行，请拆分后再调试");
        }
        String codeOnly = codeOnly(sourceCode);
        for (String forbidden : BLACKLIST) {
            if (codeOnly.contains(forbidden)) {
                throw new BusinessException(ErrorCode.SANDBOX_SECURITY_BLOCKED, "检测到高危关键字: " + forbidden);
            }
        }

        String sessionId = IdGenerator.prefixed("dbg-", 10);
        MockDebugSession session = new MockDebugSession(owner, sessionId, versionId, codeBlockId, language, sourceCode, codeOnly);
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
        String updatedStatus;
        synchronized (session) {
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
            updatedStatus = session.status;
        }
        return ApiResponse.ok(new DebugCommandAckDTO(true, updatedStatus));
    }

    @DeleteMapping("/{sessionId}")
    public ApiResponse<CloseCodeSessionDTO> closeSession(@PathVariable String sessionId) {
        MockDebugSession removed = requireSession(sessionId);
        if (!sessions.remove(sessionId, removed)) {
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
     * 供单元测试读取某会话最近推送过的事件快照（不改动对外 REST 契约）。
     */
    List<DebugEventDTO> eventHistory(String sessionId) {
        MockDebugSession session = sessions.get(sessionId);
        return session == null ? List.of() : session.historySnapshot();
    }

    private MockDebugSession requireSession(String sessionId) {
        MockDebugSession s = sessions.get(sessionId);
        if (s == null) {
            throw new BusinessException(ErrorCode.CODE_SESSION_NOT_FOUND, "调试会话不存在: " + sessionId);
        }
        if (!s.owner.equals(currentOwner())) throw new BusinessException(ErrorCode.FORBIDDEN);
        return s;
    }

    /** 屏蔽注释与字符串字面量（含跨行三引号）后的代码，用于关键字类判定。 */
    private static String codeOnly(String source) {
        return MockDebugTrace.maskSource(source);
    }

    private static Map<String, String> stableLocals(Map<String, String> locals) {
        Map<String, String> ordered = new TreeMap<>();
        if (locals != null) {
            for (Map.Entry<String, String> entry : locals.entrySet()) {
                ordered.put(entry.getKey(), MockDebugTrace.truncate(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(ordered);
    }

    /** 按 UTF-8 字节截断 stdout，且不切断多字节字符。 */
    private static String capStdout(String stdoutDelta) {
        if (stdoutDelta == null) {
            return null;
        }
        if (stdoutDelta.getBytes(StandardCharsets.UTF_8).length <= MAX_STDOUT_BYTES) {
            return stdoutDelta;
        }
        int bytes = 0;
        int index = 0;
        while (index < stdoutDelta.length()) {
            int codePoint = stdoutDelta.codePointAt(index);
            int charCount = Character.charCount(codePoint);
            int byteLen = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + byteLen > MAX_STDOUT_BYTES) {
                break;
            }
            bytes += byteLen;
            index += charCount;
        }
        return stdoutDelta.substring(0, index);
    }

    /** 归一化：locals 确定性排序 + 单值 ≤200 截断 + stdout ≤16KB(UTF-8) 截断，保证事件序列化稳定。 */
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

    private static boolean looksLikeInfiniteLoop(String codeOnlySource) {
        if (INFINITE_ITER.matcher(codeOnlySource).find()) {
            return true;
        }
        Matcher matcher = WHILE_LOOP.matcher(codeOnlySource);
        while (matcher.find()) {
            String condition = stripOuterParens(matcher.group(1));
            if (TRUTHY_LITERAL.matcher(condition).matches()) {
                return true;
            }
        }
        return false;
    }

    /** 剥离成对包裹整段条件的外层括号（如 {@code (True)} → {@code True}），不误拆 {@code (a) and (b)}。 */
    private static String stripOuterParens(String expr) {
        String s = expr.strip();
        while (isWrappedBySingleParenPair(s)) {
            s = s.substring(1, s.length() - 1).strip();
        }
        return s;
    }

    private static boolean isWrappedBySingleParenPair(String s) {
        if (s.length() < 2 || s.charAt(0) != '(' || s.charAt(s.length() - 1) != ')') {
            return false;
        }
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && i < s.length() - 1) {
                    return false;
                }
            }
        }
        return depth == 0;
    }

    private static boolean looksLikeRuntimeError(String codeOnlySource) {
        if (EXPLICIT_RAISE.matcher(codeOnlySource).find() || FILE_IO.matcher(codeOnlySource).find()) {
            return true;
        }
        Matcher matcher = DIVISION.matcher(codeOnlySource);
        while (matcher.find()) {
            if (isZeroLiteral(matcher.group(1))) {
                return true;
            }
        }
        return false;
    }

    /** 数值化判断分母是否为 0，兼容 0 / 0.0 / 0x0 / 0b0 / 0o0 及前导负号。 */
    private static boolean isZeroLiteral(String literal) {
        String text = literal.strip();
        if (text.startsWith("-")) {
            text = text.substring(1);
        }
        try {
            if (text.startsWith("0x") || text.startsWith("0X")) {
                return Long.parseLong(text.substring(2), 16) == 0;
            }
            if (text.startsWith("0b") || text.startsWith("0B")) {
                return Long.parseLong(text.substring(2), 2) == 0;
            }
            if (text.startsWith("0o") || text.startsWith("0O")) {
                return Long.parseLong(text.substring(2), 8) == 0;
            }
            return Double.parseDouble(text) == 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static final class MockDebugSession {
        final Owner owner;
        final String sessionId;
        final String versionId;
        final String codeBlockId;
        final String language;
        final String sourceCode;
        final MockDebugTrace trace;
        final TreeSet<Integer> breakpoints = new TreeSet<>();
        final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();
        private final Deque<DebugEventDTO> history = new ArrayDeque<>();
        final boolean timeoutDemo;
        final boolean errorDemo;
        volatile String status = "READY";
        int frameIndex = -1;

        MockDebugSession(Owner owner, String sessionId, String versionId, String codeBlockId, String language,
                         String sourceCode, String codeOnlySource) {
            this.owner = owner;
            this.sessionId = sessionId;
            this.versionId = versionId;
            this.codeBlockId = codeBlockId;
            this.language = language;
            this.sourceCode = sourceCode;
            this.trace = MockDebugTrace.forSource(language, sourceCode);
            this.timeoutDemo = looksLikeInfiniteLoop(codeOnlySource);
            this.errorDemo = !this.timeoutDemo && looksLikeRuntimeError(codeOnlySource);
        }

        CodeSessionDTO toDto() {
            return new CodeSessionDTO(sessionId, versionId, codeBlockId, language, sourceCode, CAPABILITIES, status);
        }

        synchronized List<DebugEventDTO> historySnapshot() {
            return List.copyOf(history);
        }

        synchronized void advance(IntPredicate shouldPause) {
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

        synchronized void pushEvent(DebugEventDTO event) {
            DebugEventDTO normalized = normalize(event);
            history.addLast(normalized);
            while (history.size() > MAX_EVENT_HISTORY) {
                history.removeFirst();
            }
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
