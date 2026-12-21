package com.teacherai.block3.mock;

import com.teacherai.contract.chat.ChatMessageDTO;
import com.teacherai.contract.chat.ChatReplyDTO;
import com.teacherai.contract.chat.GenerateLessonRequest;
import com.teacherai.contract.chat.GenerateLessonResponse;
import com.teacherai.contract.chat.InputType;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.chat.SendMessageRequest;
import com.teacherai.contract.chat.SessionDTO;
import com.teacherai.contract.chat.SessionMessagesResponse;
import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 区块 3 Mock 会话状态机与意图提取服务：
 * 维护 {@code COLLECTING -> READY_TO_GENERATE -> GENERATING -> COMPLETED} 状态流转、
 * 增量意图合并与项目归属权校验，并将异步生成委托给 {@link MockLessonOrchestrator}。
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "true", matchIfMissing = true)
public class MockChatSessionService {

    private static final Pattern DURATION_PATTERN = Pattern.compile("(\\d{1,10})\\s*(?:分钟|min)");

    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final TaskEventPublisher taskEventPublisher;
    private final MockLessonOrchestrator orchestrator;

    private final ConcurrentHashMap<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final AtomicLong msgIdSeq = new AtomicLong(1);

    public MockChatSessionService(ProjectOwnershipChecker projectOwnershipChecker,
                                  TaskEventPublisher taskEventPublisher,
                                  MockLessonOrchestrator orchestrator) {
        this.projectOwnershipChecker = projectOwnershipChecker;
        this.taskEventPublisher = taskEventPublisher;
        this.orchestrator = orchestrator;
    }

    public SessionDTO createSession(String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        String sessionId = IdGenerator.prefixed("sess-", 10);
        Instant now = Instant.now();
        IntentSnapshotDTO emptyIntent = new IntentSnapshotDTO(
                null, null, null, List.of(), List.of(), true,
                List.of("topic", "targetAudience", "durationMinutes", "keyPoints")
        );
        SessionState state = new SessionState(sessionId, projectId, SessionStatus.COLLECTING, emptyIntent, now);
        sessions.put(sessionId, state);
        return state.toDto();
    }

    public SessionMessagesResponse getMessages(String sessionId) {
        SessionState state = requireOwnedSession(sessionId);
        synchronized (state) {
            return new SessionMessagesResponse(
                    state.sessionId, state.status, state.intent, List.copyOf(state.messages),
                    state.status == SessionStatus.GENERATING ? state.taskId : null
            );
        }
    }

    public ChatReplyDTO sendMessage(String sessionId, SendMessageRequest req) {
        SessionState state = requireOwnedSession(sessionId);
        if (req == null || req.content() == null || req.content().isBlank()) {
            throw new BusinessException(ErrorCode.EMPTY_MESSAGE);
        }
        String content = req.content().trim();
        InputType inputType = req.inputType() == null ? InputType.TEXT : req.inputType();

        synchronized (state) {
            state.messages.add(new ChatMessageDTO(
                    msgIdSeq.getAndIncrement(), sessionId, "USER", content, inputType, Instant.now()
            ));

            IntentSnapshotDTO merged = mergeIntent(state.intent, content, req.boundMaterialIds());
            List<String> missing = computeMissingFields(merged);
            IntentSnapshotDTO updated = new IntentSnapshotDTO(
                    merged.topic(), merged.targetAudience(), merged.durationMinutes(),
                    merged.keyPoints(), merged.boundMaterialIds(), merged.needCodeDemo(), missing
            );
            state.intent = updated;
            boolean canGenerate = missing.isEmpty();
            state.status = canGenerate ? SessionStatus.READY_TO_GENERATE : SessionStatus.COLLECTING;
            state.updatedAt = Instant.now();

            String replyText = buildAssistantReply(updated, missing, canGenerate);
            state.messages.add(new ChatMessageDTO(
                    msgIdSeq.getAndIncrement(), sessionId, "ASSISTANT", replyText, InputType.TEXT, Instant.now()
            ));
            return new ChatReplyDTO(replyText, updated, missing, canGenerate, state.status);
        }
    }

    public IntentSnapshotDTO getIntent(String sessionId) {
        return requireOwnedSession(sessionId).intent;
    }

    public GenerateLessonResponse startGeneration(String sessionId, GenerateLessonRequest req) {
        SessionState state = requireOwnedSession(sessionId);
        IntentSnapshotDTO snapshot;
        synchronized (state) {
            if (state.status == SessionStatus.GENERATING) {
                throw new BusinessException(ErrorCode.GENERATION_IN_PROGRESS);
            }
            snapshot = (req != null && req.snapshotOverride() != null)
                    ? req.snapshotOverride() : state.intent;
            List<String> missing = computeMissingFields(snapshot);
            if (!missing.isEmpty()) {
                throw new BusinessException(ErrorCode.INTENT_INCOMPLETE,
                        "尚缺少必填教学意图字段: " + String.join(", ", missing));
            }
            state.status = SessionStatus.GENERATING;
            state.updatedAt = Instant.now();
        }

        String snapshotId = IdGenerator.prefixed("snap-", 10);
        String taskId = taskEventPublisher.createTask(state.projectId, TaskType.GENERATE, "意图已冻结，开始编排课时");
        state.taskId = taskId;
        orchestrator.submitGeneration(sessionId, state.projectId, snapshot, taskId, nextStatus -> {
            state.status = nextStatus;
            state.updatedAt = Instant.now();
        });
        return new GenerateLessonResponse(taskId, snapshotId);
    }

    private String buildAssistantReply(IntentSnapshotDTO updated, List<String> missing, boolean canGenerate) {
        if (canGenerate) {
            return "教学意图已齐备！课题《" + updated.topic() + "》，面向" + updated.targetAudience()
                    + "，时长 " + updated.durationMinutes() + " 分钟，核心知识点：" + String.join("、", updated.keyPoints())
                    + "。请点击右侧「确认生成课时」启动异步编排。";
        }
        return "已记录您的想法，还需补充以下关键教学要素：" + String.join("、", missing)
                + "（例如：请说明授课对象、课时长度如 45 分钟，以及 1~3 个核心知识点）。";
    }

    private IntentSnapshotDTO mergeIntent(IntentSnapshotDTO old, String text, List<String> boundMaterialIds) {
        String topic = old.topic();
        String explicitTopic = starterField(text, "课题");
        if (explicitTopic != null) {
            topic = explicitTopic;
        }
        if (topic == null || topic.isBlank()) {
            topic = text.length() > 36 ? text.substring(0, 36) : text;
        }

        String audience = old.targetAudience();
        String explicitAudience = starterField(text, "授课对象");
        if (explicitAudience != null) {
            audience = explicitAudience;
        }
        if (audience == null || audience.isBlank()) {
            if (text.contains("大一") || text.contains("大二") || text.contains("大三")
                    || text.contains("本科") || text.contains("高中") || text.contains("专业")) {
                audience = text.contains("高中") ? "高中信息技术学生" : "大二计算机专业本科生";
            }
        }

        Integer duration = old.durationMinutes();
        String explicitDuration = starterField(text, "课时时长");
        Matcher matcher = DURATION_PATTERN.matcher(explicitDuration == null ? text : explicitDuration);
        if (matcher.find()) {
            long minutes = Long.parseLong(matcher.group(1));
            if (minutes <= Integer.MAX_VALUE) {
                duration = (int) minutes;
            }
        }

        String experiment = starterField(text, "课堂实验");
        boolean needCode = experiment == null
                ? old.needCodeDemo() || text.toLowerCase().contains("python") || text.contains("代码")
                : !experiment.startsWith("采用纯讲义模式");

        List<String> keyPoints = new ArrayList<>(old.keyPoints() == null ? List.of() : old.keyPoints());
        if (keyPoints.isEmpty() && (text.contains("重点") || text.contains("知识") || text.contains("遍历")
                || text.contains("插入") || text.contains("删除") || text.contains("链表") || text.contains("定义"))) {
            keyPoints.add("核心概念与数据结构定义");
            keyPoints.add("核心操作与复杂度分析");
            if (needCode) {
                keyPoints.add("课堂代码示例与断点演示");
            }
        }

        List<String> materials = (boundMaterialIds != null && !boundMaterialIds.isEmpty())
                ? boundMaterialIds
                : (old.boundMaterialIds() == null ? List.of() : old.boundMaterialIds());
        return new IntentSnapshotDTO(topic, audience, duration, keyPoints, materials, needCode, List.of());
    }

    private String starterField(String text, String label) {
        String prefix = label + "：";
        return text.lines()
                .filter(line -> line.startsWith(prefix))
                .map(line -> line.substring(prefix.length()).trim())
                .filter(value -> !value.isBlank())
                .findFirst()
                .orElse(null);
    }

    private List<String> computeMissingFields(IntentSnapshotDTO intent) {
        List<String> missing = new ArrayList<>();
        if (intent.topic() == null || intent.topic().isBlank()) {
            missing.add("topic");
        }
        if (intent.targetAudience() == null || intent.targetAudience().isBlank()) {
            missing.add("targetAudience");
        }
        if (intent.durationMinutes() == null || intent.durationMinutes() <= 0) {
            missing.add("durationMinutes");
        }
        if (intent.keyPoints() == null || intent.keyPoints().isEmpty()) {
            missing.add("keyPoints");
        }
        return missing;
    }

    private SessionState requireOwnedSession(String sessionId) {
        SessionState state = sessions.get(sessionId);
        if (state == null) {
            throw new BusinessException(ErrorCode.SESSION_NOT_FOUND, "备课会话不存在: " + sessionId);
        }
        projectOwnershipChecker.requireOwnedProject(state.projectId);
        return state;
    }

    private static final class SessionState {
        final String sessionId;
        final String projectId;
        volatile SessionStatus status;
        volatile String taskId;
        volatile IntentSnapshotDTO intent;
        final Instant createdAt;
        volatile Instant updatedAt;
        final List<ChatMessageDTO> messages = new ArrayList<>();

        SessionState(String sessionId, String projectId, SessionStatus status, IntentSnapshotDTO intent, Instant createdAt) {
            this.sessionId = sessionId;
            this.projectId = projectId;
            this.status = status;
            this.intent = intent;
            this.createdAt = createdAt;
            this.updatedAt = createdAt;
        }

        SessionDTO toDto() {
            return new SessionDTO(sessionId, projectId, status, intent, createdAt, updatedAt);
        }
    }
}
