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
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.ValidationResultDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 区块 3 Mock REST 控制器：串联契约接口（ModelAdapterClient / KnowledgeRetrievalService / LessonVersionService / TaskEventPublisher）
 * 支撑 Swagger 聚合展示及前端 Tab 2 完整对话澄清与一键异步生成演示。
 */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "true", matchIfMissing = true)
public class MockChatOrchestrationController {

    private static final Pattern DURATION_PATTERN = Pattern.compile("(\\d{1,10})\\s*(?:分钟|min)");

    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final ModelAdapterClient modelAdapterClient;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final LessonVersionService lessonVersionService;
    private final TaskEventPublisher taskEventPublisher;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final AtomicLong msgIdSeq = new AtomicLong(1);

    public MockChatOrchestrationController(ProjectOwnershipChecker projectOwnershipChecker,
                                           ModelAdapterClient modelAdapterClient,
                                           KnowledgeRetrievalService knowledgeRetrievalService,
                                           LessonVersionService lessonVersionService,
                                           TaskEventPublisher taskEventPublisher,
                                           ObjectMapper objectMapper) {
        this.projectOwnershipChecker = projectOwnershipChecker;
        this.modelAdapterClient = modelAdapterClient;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.lessonVersionService = lessonVersionService;
        this.taskEventPublisher = taskEventPublisher;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/projects/{projectId}/sessions")
    public ApiResponse<SessionDTO> createSession(@PathVariable String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        String sessionId = "sess-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Instant now = Instant.now();
        IntentSnapshotDTO emptyIntent = new IntentSnapshotDTO(
                null, null, null, List.of(), List.of(), true,
                List.of("topic", "targetAudience", "durationMinutes", "keyPoints")
        );
        SessionState state = new SessionState(sessionId, projectId, SessionStatus.COLLECTING, emptyIntent, now);
        sessions.put(sessionId, state);
        return ApiResponse.ok(state.toDto());
    }

    @GetMapping("/sessions/{sessionId}/messages")
    public ApiResponse<SessionMessagesResponse> getMessages(@PathVariable String sessionId) {
        SessionState state = requireSession(sessionId);
        return ApiResponse.ok(new SessionMessagesResponse(
                state.sessionId, state.status, state.intent, List.copyOf(state.messages)
        ));
    }

    @PostMapping("/sessions/{sessionId}/messages")
    public ApiResponse<ChatReplyDTO> sendMessage(@PathVariable String sessionId,
                                                 @RequestBody SendMessageRequest req) {
        SessionState state = requireSession(sessionId);
        if (req == null || req.content() == null || req.content().isBlank()) {
            throw new BusinessException(ErrorCode.EMPTY_MESSAGE);
        }
        String content = req.content().trim();
        InputType inputType = req.inputType() == null ? InputType.TEXT : req.inputType();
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

        String replyText;
        if (canGenerate) {
            replyText = "教学意图已齐备！课题《" + updated.topic() + "》，面向" + updated.targetAudience()
                    + "，时长 " + updated.durationMinutes() + " 分钟，核心知识点：" + String.join("、", updated.keyPoints())
                    + "。请点击右侧「确认生成课时」启动异步编排。";
        } else {
            replyText = "已记录您的想法，还需补充以下关键教学要素：" + String.join("、", missing)
                    + "（例如：请说明授课对象、课时长度如 45 分钟，以及 1~3 个核心知识点）。";
        }

        state.messages.add(new ChatMessageDTO(
                msgIdSeq.getAndIncrement(), sessionId, "ASSISTANT", replyText, InputType.TEXT, Instant.now()
        ));

        return ApiResponse.ok(new ChatReplyDTO(replyText, updated, missing, canGenerate, state.status));
    }

    @GetMapping("/sessions/{sessionId}/intent")
    public ApiResponse<IntentSnapshotDTO> getIntent(@PathVariable String sessionId) {
        return ApiResponse.ok(requireSession(sessionId).intent);
    }

    @PostMapping("/sessions/{sessionId}/generate")
    public ApiResponse<GenerateLessonResponse> generateLesson(
            @PathVariable String sessionId,
            @RequestBody(required = false) GenerateLessonRequest req) {
        SessionState state = requireSession(sessionId);
        if (state.status == SessionStatus.GENERATING) {
            throw new BusinessException(ErrorCode.GENERATION_IN_PROGRESS);
        }
        IntentSnapshotDTO snapshot = (req != null && req.snapshotOverride() != null)
                ? req.snapshotOverride() : state.intent;
        List<String> missing = computeMissingFields(snapshot);
        if (!missing.isEmpty()) {
            throw new BusinessException(ErrorCode.INTENT_INCOMPLETE,
                    "尚缺少必填教学意图字段: " + String.join(", ", missing));
        }

        state.status = SessionStatus.GENERATING;
        String snapshotId = "snap-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String taskId = taskEventPublisher.createTask(state.projectId, TaskType.GENERATE, "意图已冻结，开始编排课时");

        CompletableFuture.runAsync(() -> runMockOrchestration(state, snapshot, taskId));
        return ApiResponse.ok(new GenerateLessonResponse(taskId, snapshotId));
    }

    private void runMockOrchestration(SessionState state, IntentSnapshotDTO snapshot, String taskId) {
        try {
            Thread.sleep(350);
            List<EvidenceChunkDTO> chunks = knowledgeRetrievalService.searchEvidence(
                    state.projectId, snapshot.topic(), snapshot.boundMaterialIds(), 6);
            taskEventPublisher.updateProgress(taskId, TaskStatus.RUNNING, 20,
                    "已完成课件证据检索，命中 " + chunks.size() + " 条带页码证据片段",
                    Map.of("evidenceCount", chunks.size()));

            Thread.sleep(450);
            LessonCandidateDTO candidate = modelAdapterClient.generateStructured(
                    StructuredPrompt.of(state.projectId, "LESSON_GENERATE",
                            "根据教学意图生成课时。证据引用仅使用提供的切片 ID，没有证据时留空。"
                                    + "按 needCodeDemo 决定是否生成代码实验及附属练习。",
                            objectMapper.writeValueAsString(Map.of("intent", snapshot, "evidence", chunks)),
                            "LessonCandidateDTO"),
                    LessonCandidateDTO.class);
            taskEventPublisher.updateProgress(taskId, TaskStatus.RUNNING, 50,
                    "大模型已完成结构化候选课时草稿生成", null);

            Thread.sleep(400);
            ValidationResultDTO validation = lessonVersionService.validateCandidate(candidate);
            if (!validation.valid()) {
                throw new IllegalStateException("候选课时校验失败: " + String.join("; ", validation.errors()));
            }
            Set<String> retrievedIds = chunks.stream().map(EvidenceChunkDTO::chunkId).collect(Collectors.toSet());
            boolean hasUnknownCitation = candidate.blocks().stream().anyMatch(block ->
                    block.citedChunkIds() != null && !retrievedIds.containsAll(block.citedChunkIds()));
            if (hasUnknownCitation) {
                throw new IllegalStateException("候选课时包含本次检索未返回的引用");
            }
            taskEventPublisher.updateProgress(taskId, TaskStatus.RUNNING, 75,
                    "课时结构检查通过，正在提交课时快照并渲染 HTML 预览", null);

            Thread.sleep(350);
            VersionCommitResultDTO commit = lessonVersionService.commitAndRenderHtml(
                    state.projectId, candidate, "由会话 " + state.sessionId + " 自动编排生成");
            state.status = SessionStatus.COMPLETED;
            taskEventPublisher.updateProgress(taskId, TaskStatus.SUCCEEDED, 100,
                    "课时 v" + commit.versionNo() + " 已生成完毕，可前往预览区查看",
                    Map.of("versionId", commit.versionId(), "versionNo", commit.versionNo(), "previewUrl", commit.previewUrl()));
        } catch (Exception ex) {
            state.status = SessionStatus.READY_TO_GENERATE;
            taskEventPublisher.updateProgress(taskId, TaskStatus.FAILED, 100,
                    "课时编排失败: " + ex.getMessage(), null);
        }
    }

    private IntentSnapshotDTO mergeIntent(IntentSnapshotDTO old, String text, List<String> boundMaterialIds) {
        String topic = old.topic();
        String explicitTopic = starterField(text, "课题");
        if (explicitTopic != null) topic = explicitTopic;
        if (topic == null || topic.isBlank()) {
            topic = text.length() > 36 ? text.substring(0, 36) : text;
        }
        String audience = old.targetAudience();
        String explicitAudience = starterField(text, "授课对象");
        if (explicitAudience != null) audience = explicitAudience;
        if (audience == null || audience.isBlank()) {
            if (text.contains("大一") || text.contains("大二") || text.contains("大三")
                    || text.contains("本科") || text.contains("高中") || text.contains("专业")) {
                audience = text.contains("高中") ? "高中信息技术学生" : "大二计算机专业本科生";
            }
        }
        Integer duration = old.durationMinutes();
        String explicitDuration = starterField(text, "课时时长");
        Matcher m = DURATION_PATTERN.matcher(explicitDuration == null ? text : explicitDuration);
        if (m.find()) {
            long minutes = Long.parseLong(m.group(1));
            if (minutes <= Integer.MAX_VALUE) duration = (int) minutes;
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
        return text.lines().filter(line -> line.startsWith(prefix))
                .map(line -> line.substring(prefix.length()).trim())
                .filter(value -> !value.isBlank()).findFirst().orElse(null);
    }

    private List<String> computeMissingFields(IntentSnapshotDTO intent) {
        List<String> missing = new ArrayList<>();
        if (intent.topic() == null || intent.topic().isBlank()) missing.add("topic");
        if (intent.targetAudience() == null || intent.targetAudience().isBlank()) missing.add("targetAudience");
        if (intent.durationMinutes() == null || intent.durationMinutes() <= 0) missing.add("durationMinutes");
        if (intent.keyPoints() == null || intent.keyPoints().isEmpty()) missing.add("keyPoints");
        return missing;
    }

    private SessionState requireSession(String sessionId) {
        SessionState s = sessions.get(sessionId);
        if (s == null) {
            throw new BusinessException(ErrorCode.SESSION_NOT_FOUND, "备课会话不存在: " + sessionId);
        }
        return s;
    }

    private static final class SessionState {
        final String sessionId;
        final String projectId;
        volatile SessionStatus status;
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
