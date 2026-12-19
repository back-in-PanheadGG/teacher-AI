package com.teacherai.block3;

import com.teacherai.block3.entity.ChatIntentSnapshotEntity;
import com.teacherai.block3.entity.ChatSessionEntity;
import com.teacherai.block3.repository.ChatIntentSnapshotRepository;
import com.teacherai.block3.repository.ChatMessageRepository;
import com.teacherai.block3.repository.ChatSessionRepository;
import com.teacherai.block3.service.GenerationRecoveryRunner;
import com.teacherai.block3.service.IntentRules;
import com.teacherai.block3.support.FakeKnowledgeRetrievalService;
import com.teacherai.block3.support.FakeLessonVersionService;
import com.teacherai.block3.support.FakeProjectOwnershipChecker;
import com.teacherai.block3.support.RecordingTaskEventPublisher;
import com.teacherai.block3.support.ScriptedModelAdapterClient;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.task.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Block 3 真实实现独立集成测试（M1 多轮意图 + M2 异步编排/校验修复/幂等与摘要压缩）。
 *
 * <p>通过 common-contract 的测试桩隔离区块 1/2/4，不需要网络或真实模型即可跑通。</p>
 */
@SpringBootTest(classes = Block3TestApplication.class)
@AutoConfigureMockMvc
class Block3IntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FakeProjectOwnershipChecker ownershipChecker;

    @Autowired
    private RecordingTaskEventPublisher taskPublisher;

    @Autowired
    private FakeKnowledgeRetrievalService knowledgeRetrievalService;

    @Autowired
    private FakeLessonVersionService lessonVersionService;

    @Autowired
    private ScriptedModelAdapterClient modelAdapterClient;

    @Autowired
    private ChatSessionRepository sessionRepository;

    @Autowired
    private ChatMessageRepository messageRepository;

    @Autowired
    private ChatIntentSnapshotRepository snapshotRepository;

    @Autowired
    private GenerationRecoveryRunner generationRecoveryRunner;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetState() {
        snapshotRepository.deleteAll();
        messageRepository.deleteAll();
        sessionRepository.deleteAll();
        ownershipChecker.reset();
        taskPublisher.reset();
        knowledgeRetrievalService.reset();
        lessonVersionService.reset();
        modelAdapterClient.reset();
    }

    @Test
    @DisplayName("M1：第 1 轮只说讲二叉树 → 缺项追问；第 2 轮补齐大二/45分钟/遍历 → canGenerate=true")
    void threeTurnConversationClarifiesThenEnablesGeneration() throws Exception {
        String sessionId = createSession();

        JsonNode firstReply = sendMessage(sessionId, "讲二叉树", "TEXT", List.of()).path("data");
        assertThat(firstReply.path("canGenerate").asBoolean()).isFalse();
        assertThat(textList(firstReply.path("missingFields")))
                .containsExactly("targetAudience", "durationMinutes", "keyPoints");
        assertThat(firstReply.path("intent").path("topic").asString()).isEqualTo("二叉树");
        assertThat(firstReply.path("sessionStatus").asString()).isEqualTo("COLLECTING");
        String clarification = firstReply.path("replyText").asString();
        assertThat(clarification).contains("还需要确认", "授课对象", "多少分钟", "核心知识点");
        assertThat(questionMarkCount(clarification)).isBetween(1, 2);

        JsonNode messagesAfterFirst = getMessages(sessionId).path("data");
        assertThat(messagesAfterFirst.path("status").asString()).isEqualTo("COLLECTING");
        assertThat(messagesAfterFirst.path("messages").size()).isEqualTo(2);
        assertThat(messagesAfterFirst.path("messages").get(0).path("role").asString()).isEqualTo("USER");
        assertThat(messagesAfterFirst.path("messages").get(0).path("content").asString()).isEqualTo("讲二叉树");
        assertThat(messagesAfterFirst.path("messages").get(1).path("role").asString()).isEqualTo("ASSISTANT");

        JsonNode secondReply = sendMessage(sessionId,
                "补充一下：授课对象大二，课时45分钟，重点讲二叉树遍历（先序与中序）。", "TEXT", List.of())
                .path("data");
        assertThat(secondReply.path("canGenerate").asBoolean()).isTrue();
        assertThat(secondReply.path("missingFields").size()).isZero();
        assertThat(secondReply.path("sessionStatus").asString()).isEqualTo("READY_TO_GENERATE");
        assertThat(secondReply.path("intent").path("targetAudience").asString()).isEqualTo("大二计算机专业");
        assertThat(secondReply.path("intent").path("durationMinutes").asInt()).isEqualTo(45);
        assertThat(textList(secondReply.path("intent").path("keyPoints")))
                .contains("二叉树遍历", "先序遍历");
        assertThat(secondReply.path("replyText").asString()).contains("教学意图已齐备", "确认生成课时");

        JsonNode messages = getMessages(sessionId).path("data");
        assertThat(messages.path("status").asString()).isEqualTo("READY_TO_GENERATE");
        assertThat(messages.path("messages").size()).isEqualTo(4);
        assertThat(textList(messages.path("intent").path("missingFields"))).isEmpty();
        assertThat(messageRepository.count()).isEqualTo(4);
        assertThat(modelAdapterClient.intentCalls()).isEqualTo(2);
    }

    @Test
    @DisplayName("输入契约：空白消息 40003、未知会话 40404、未知项目 40401、缺项生成 40004")
    void requestErrorsUseContractCodes() throws Exception {
        mockMvc.perform(post("/api/projects/missing-project/sessions"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));

        String sessionId = createSession();
        mockMvc.perform(post("/api/sessions/{sessionId}/messages", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", "   ", "inputType", "TEXT", "boundMaterialIds", List.of()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));

        mockMvc.perform(get("/api/sessions/no-such-session/messages"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40404));

        mockMvc.perform(post("/api/sessions/{sessionId}/generate", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40004))
                .andExpect(jsonPath("$.data[0]").value("topic"));

        assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.COLLECTING);
    }

    @Test
    @DisplayName("语音转写输入与绑定资料：inputType/boundMaterialIds 持久化，代码互动标记可增量更新")
    void voiceTranscriptAndBoundMaterialsArePersisted() throws Exception {
        String sessionId = createSession();
        JsonNode reply = sendMessage(sessionId,
                "讲二叉树，大二，45分钟，重点讲遍历，请安排Python代码示例。",
                "VOICE_TRANSCRIPT", List.of("mat-test-1")).path("data");

        assertThat(reply.path("canGenerate").asBoolean()).isTrue();
        assertThat(reply.path("intent").path("needCodeDemo").asBoolean()).isTrue();
        assertThat(textList(reply.path("intent").path("boundMaterialIds"))).containsExactly("mat-test-1");

        JsonNode messages = getMessages(sessionId).path("data").path("messages");
        assertThat(messages.size()).isEqualTo(2);
        assertThat(messages.get(0).path("inputType").asString()).isEqualTo("VOICE_TRANSCRIPT");
        assertThat(messages.get(1).path("inputType").asString()).isEqualTo("TEXT");
    }

    @Test
    @DisplayName("快照冻结：snapshotOverride 可一次补齐意图并按冻结内容生成，后续草稿修改不改变快照")
    void completeSnapshotOverrideIsFrozenForGeneration() throws Exception {
        String sessionId = createSession();
        sendMessage(sessionId, "讲二叉树", "TEXT", List.of());

        Map<String, Object> override = new LinkedHashMap<>();
        override.put("topic", "二叉树");
        override.put("targetAudience", "大二计算机专业");
        override.put("durationMinutes", 45);
        override.put("keyPoints", List.of("先序遍历"));
        override.put("boundMaterialIds", List.of("mat-test-1"));
        override.put("needCodeDemo", false);
        override.put("missingFields", List.of());

        JsonNode generated = postGeneration(sessionId, Map.of("snapshotOverride", override)).path("data");
        String taskId = generated.path("taskId").asString();
        String snapshotId = generated.path("snapshotId").asString();
        RecordingTaskEventPublisher.PublishedEvent terminal = awaitTerminal(taskId);
        assertThat(terminal.status()).isEqualTo(TaskStatus.SUCCEEDED);

        ChatIntentSnapshotEntity frozen = snapshotRepository.findById(snapshotId).orElseThrow();
        JsonNode frozenIntent = objectMapper.readTree(frozen.getIntentJson());
        assertThat(frozenIntent.path("topic").asString()).isEqualTo("二叉树");
        assertThat(frozenIntent.path("targetAudience").asString()).isEqualTo("大二计算机专业");
        assertThat(frozenIntent.path("durationMinutes").asInt()).isEqualTo(45);
        assertThat(textList(frozenIntent.path("keyPoints"))).containsExactly("先序遍历");
        assertThat(textList(frozenIntent.path("boundMaterialIds"))).containsExactly("mat-test-1");
        assertThat(frozen.getTaskId()).isEqualTo(taskId);
        assertThat(frozen.getResultVersionId()).isNotNull();

        sendMessage(sessionId, "后续改口：不生成代码，重点改为遍历的栈实现。", "TEXT", List.of());
        ChatIntentSnapshotEntity stillFrozen = snapshotRepository.findById(snapshotId).orElseThrow();
        assertThat(stillFrozen.getIntentJson()).isEqualTo(frozen.getIntentJson());
    }

    @Test
    @DisplayName("微调快照：只传 snapshotOverride.topic 时，其余字段与 needCodeDemo=true 必须保留")
    void partialSnapshotOverridePreservesExistingNeedCodeDemoAndOtherFields() throws Exception {
        String sessionId = createSession();
        JsonNode reply = sendMessage(sessionId,
                "讲二叉树，大二，45分钟，重点讲遍历，请安排Python代码示例。",
                "VOICE_TRANSCRIPT", List.of("mat-test-1")).path("data");
        assertThat(reply.path("intent").path("needCodeDemo").asBoolean()).isTrue();

        JsonNode generated = postGeneration(sessionId, Map.of(
                "snapshotOverride", Map.of("topic", "二叉树遍历")
        )).path("data");
        String taskId = generated.path("taskId").asString();
        String snapshotId = generated.path("snapshotId").asString();
        assertThat(awaitTerminal(taskId).status()).isEqualTo(TaskStatus.SUCCEEDED);

        JsonNode frozenIntent = objectMapper.readTree(
                snapshotRepository.findById(snapshotId).orElseThrow().getIntentJson()
        );
        assertThat(frozenIntent.path("topic").asString()).isEqualTo("二叉树遍历");
        assertThat(frozenIntent.path("targetAudience").asString()).isEqualTo("大二计算机专业");
        assertThat(frozenIntent.path("durationMinutes").asInt()).isEqualTo(45);
        assertThat(textList(frozenIntent.path("keyPoints"))).contains("二叉树遍历");
        assertThat(textList(frozenIntent.path("boundMaterialIds"))).containsExactly("mat-test-1");
        assertThat(frozenIntent.path("needCodeDemo").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("启动恢复：遗留 GENERATING 按快照结果/草稿完整性收敛，不永久卡死")
    void startupRecoveryHealsOrphanedGeneratingSessions() throws Exception {
        Instant now = Instant.now();
        IntentSnapshotDTO completeIntent = IntentRules.withMissingFields(new IntentSnapshotDTO(
                "二叉树", "大二计算机专业", 45, List.of("先序遍历"), List.of("mat-test-1"),
                false, List.of(), null, null, null
        ));
        String completeJson = objectMapper.writeValueAsString(completeIntent);
        String incompleteJson = objectMapper.writeValueAsString(IntentRules.emptyIntent());

        String completeOrphan = "sess-orphan-complete";
        sessionRepository.save(new ChatSessionEntity(
                completeOrphan, "proj-test", SessionStatus.GENERATING, null, completeJson, now, now
        ));
        snapshotRepository.save(new ChatIntentSnapshotEntity(
                "snap-orphan-complete", completeOrphan, "proj-test", completeJson,
                "task-orphan-complete", now
        ));

        String incompleteOrphan = "sess-orphan-incomplete";
        sessionRepository.save(new ChatSessionEntity(
                incompleteOrphan, "proj-test", SessionStatus.GENERATING, null, incompleteJson, now, now
        ));
        snapshotRepository.save(new ChatIntentSnapshotEntity(
                "snap-orphan-incomplete", incompleteOrphan, "proj-test", incompleteJson,
                "task-orphan-incomplete", now.plusSeconds(1)
        ));

        String completedOrphan = "sess-orphan-completed";
        sessionRepository.save(new ChatSessionEntity(
                completedOrphan, "proj-test", SessionStatus.GENERATING, null, completeJson, now, now
        ));
        snapshotRepository.save(new ChatIntentSnapshotEntity(
                "snap-orphan-completed", completedOrphan, "proj-test", completeJson,
                "task-orphan-completed", now.plusSeconds(2)
        ));
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                snapshotRepository.attachResultVersion("snap-orphan-completed", "ver-orphan-completed")
        );

        assertThat(generationRecoveryRunner.recoverOrphanedSessions()).isEqualTo(3);
        assertThat(sessionRepository.findById(completeOrphan).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.READY_TO_GENERATE);
        assertThat(sessionRepository.findById(incompleteOrphan).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.COLLECTING);
        assertThat(sessionRepository.findById(completedOrphan).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.COMPLETED);

        assertThat(taskPublisher.events("task-orphan-complete"))
                .anyMatch(event -> event.status() == TaskStatus.FAILED
                        && payloadMap(event).get("reason").equals("RECOVERED_AFTER_RESTART"));
        assertThat(taskPublisher.events("task-orphan-incomplete"))
                .anyMatch(event -> event.status() == TaskStatus.FAILED);
        assertThat(taskPublisher.events("task-orphan-completed"))
                .noneMatch(event -> event.status() == TaskStatus.FAILED);
    }

    @Test
    @DisplayName("M2：区块 4 首次校验失败 → 编排携带错误清单定向修复 → 第二次通过并提交，SSE 20/50/75/100")
    void validationFailureIsRepairedWithErrorsAndCompletes() throws Exception {
        lessonVersionService.failNextValidations(1);
        String sessionId = createReadySession();
        JsonNode generated = postGeneration(sessionId, Map.of()).path("data");
        String taskId = generated.path("taskId").asString();
        String snapshotId = generated.path("snapshotId").asString();

        RecordingTaskEventPublisher.PublishedEvent terminal = awaitTerminal(taskId);
        assertThat(terminal.status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(terminal.progress()).isEqualTo(100);
        assertThat(taskPublisher.events(taskId).stream().map(RecordingTaskEventPublisher.PublishedEvent::progress).toList())
                .containsSubsequence(20, 50, 75, 100);

        assertThat(lessonVersionService.validateCalls()).isEqualTo(2);
        assertThat(lessonVersionService.commitCalls()).isEqualTo(1);
        assertThat(modelAdapterClient.repairCalls()).isEqualTo(1);
        List<StructuredPrompt> repairPrompts = modelAdapterClient.promptsForScene("LESSON_REPAIR");
        assertThat(repairPrompts).hasSize(1);
        JsonNode repairInput = objectMapper.readTree(repairPrompts.getFirst().userPrompt());
        assertThat(textList(repairInput.path("validationErrors")))
                .anyMatch(error -> error.contains("TEST_GATE"));
        assertThat(repairInput.path("repairAttempt").asInt()).isEqualTo(1);
        assertThat(repairInput.path("candidate").isObject()).isTrue();

        Map<String, Object> payload = payloadMap(terminal);
        String versionId = String.valueOf(payload.get("versionId"));
        assertThat(versionId).startsWith("ver-test-");
        assertThat(payload.get("previewUrl")).isEqualTo("/api/versions/" + versionId + "/preview");
        assertThat(payload.get("repairAttempts")).isEqualTo(1);
        assertThat(payload.get("validationAttempts")).isEqualTo(2);

        ChatIntentSnapshotEntity snapshot = snapshotRepository.findById(snapshotId).orElseThrow();
        assertThat(snapshot.getResultVersionId()).isEqualTo(versionId);
        assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus()).isEqualTo(SessionStatus.COMPLETED);
        assertThat(textList(objectMapper.readTree(snapshot.getIntentJson()).path("missingFields"))).isEmpty();
    }

    @Test
    @DisplayName("M2：初始+2 次修复连续 3 次校验失败 → 任务 FAILED、会话回滚可重试，不会卡死 GENERATING")
    void threeConsecutiveValidationFailuresFailTaskAndRollbackSession() throws Exception {
        lessonVersionService.failNextValidations(3);
        String sessionId = createReadySession();
        JsonNode generated = postGeneration(sessionId, Map.of()).path("data");
        String taskId = generated.path("taskId").asString();
        String failedSnapshotId = generated.path("snapshotId").asString();

        RecordingTaskEventPublisher.PublishedEvent terminal = awaitTerminal(taskId);
        assertThat(terminal.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(terminal.progress()).isEqualTo(75);
        assertThat(terminal.message()).contains("校验未通过", "连续校验 3 次");
        assertThat(lessonVersionService.validateCalls()).isEqualTo(3);
        assertThat(lessonVersionService.commitCalls()).isZero();
        assertThat(modelAdapterClient.repairCalls()).isEqualTo(2);
        assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.READY_TO_GENERATE);
        assertThat(snapshotRepository.findById(failedSnapshotId).orElseThrow().getResultVersionId()).isNull();

        // 失败已回滚到可重试状态；再次确认应产生新任务、新快照并成功。
        JsonNode retry = postGeneration(sessionId, Map.of()).path("data");
        String retryTaskId = retry.path("taskId").asString();
        assertThat(retryTaskId).isNotEqualTo(taskId);
        assertThat(awaitTerminal(retryTaskId).status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus()).isEqualTo(SessionStatus.COMPLETED);
        assertThat(snapshotRepository.findById(failedSnapshotId).orElseThrow().getResultVersionId()).isNull();
        assertThat(lessonVersionService.commitCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("幂等防重：GENERATING 期间重复 POST generate → 40903；首个任务完成后正常收口")
    void duplicateGenerateWhileRunningReturns40903() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        knowledgeRetrievalService.setGate(entered, release);
        String sessionId = createReadySession();

        JsonNode generated = postGeneration(sessionId, Map.of()).path("data");
        String taskId = generated.path("taskId").asString();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            mockMvc.perform(post("/api/sessions/{sessionId}/generate", sessionId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value(40903));
            assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus())
                    .isEqualTo(SessionStatus.GENERATING);
        } finally {
            release.countDown();
        }

        assertThat(awaitTerminal(taskId).status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(lessonVersionService.commitCalls()).isEqualTo(1);
        assertThat(lessonVersionService.validateCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("GENERATING 期间发言：状态保持 GENERATING、冻结快照不变，且不会被慢 LLM 阻塞收尾")
    void messageDuringGeneratingKeepsStateAndFrozenSnapshot() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        knowledgeRetrievalService.setGate(entered, release);
        String sessionId = createReadySession();

        JsonNode generated = postGeneration(sessionId, Map.of()).path("data");
        String taskId = generated.path("taskId").asString();
        String snapshotId = generated.path("snapshotId").asString();
        String frozenJson = snapshotRepository.findById(snapshotId).orElseThrow().getIntentJson();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            JsonNode reply = sendMessage(sessionId,
                    "生成期间补充：授课对象大二，45分钟，重点讲二叉树遍历。", "TEXT", List.of()).path("data");
            assertThat(reply.path("sessionStatus").asString()).isEqualTo("GENERATING");
            assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus())
                    .isEqualTo(SessionStatus.GENERATING);
            ChatIntentSnapshotEntity frozen = snapshotRepository.findById(snapshotId).orElseThrow();
            assertThat(frozen.getIntentJson()).isEqualTo(frozenJson);
            assertThat(frozen.getResultVersionId()).isNull();
        } finally {
            release.countDown();
        }

        assertThat(awaitTerminal(taskId).status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.COMPLETED);
    }

    @Test
    @DisplayName("修复调用异常：保留原始校验错误清单，第二次修复仍能看到真实错误并成功")
    void repairCallFailureKeepsOriginalValidationErrors() throws Exception {
        lessonVersionService.failNextValidations(1);
        modelAdapterClient.failNextRepairCalls(1);
        String sessionId = createReadySession();
        JsonNode generated = postGeneration(sessionId, Map.of()).path("data");
        String taskId = generated.path("taskId").asString();
        RecordingTaskEventPublisher.PublishedEvent terminal = awaitTerminal(taskId);

        assertThat(terminal.status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(modelAdapterClient.repairCalls()).isEqualTo(2);
        assertThat(lessonVersionService.validateCalls()).isEqualTo(2);
        assertThat(lessonVersionService.commitCalls()).isEqualTo(1);

        List<StructuredPrompt> repairPrompts = modelAdapterClient.promptsForScene("LESSON_REPAIR");
        assertThat(repairPrompts).hasSize(2);
        JsonNode firstInput = objectMapper.readTree(repairPrompts.get(0).userPrompt());
        JsonNode secondInput = objectMapper.readTree(repairPrompts.get(1).userPrompt());
        assertThat(textList(firstInput.path("validationErrors")))
                .anyMatch(error -> error.contains("TEST_GATE"));
        assertThat(textList(secondInput.path("validationErrors")))
                .anyMatch(error -> error.contains("TEST_GATE"))
                .anyMatch(error -> error.contains("模拟定向修复调用失败"));
    }

    @Test
    @DisplayName("显式 needCodeDemo=false 微调：可关闭当前的代码互动要求并保留其余意图字段")
    void explicitNeedCodeDemoFalseOverrideIsApplied() throws Exception {
        String sessionId = createSession();
        JsonNode reply = sendMessage(sessionId,
                "讲二叉树，大二，45分钟，重点讲遍历，请安排Python代码示例。", "TEXT", List.of()).path("data");
        assertThat(reply.path("intent").path("needCodeDemo").asBoolean()).isTrue();

        JsonNode generated = postGeneration(sessionId, Map.of(
                "snapshotOverride", Map.of("needCodeDemo", false)
        )).path("data");
        String taskId = generated.path("taskId").asString();
        String snapshotId = generated.path("snapshotId").asString();
        assertThat(awaitTerminal(taskId).status()).isEqualTo(TaskStatus.SUCCEEDED);

        JsonNode frozenIntent = objectMapper.readTree(
                snapshotRepository.findById(snapshotId).orElseThrow().getIntentJson()
        );
        assertThat(frozenIntent.path("needCodeDemo").asBoolean()).isFalse();
        assertThat(frozenIntent.path("topic").asString()).isEqualTo("二叉树");
        assertThat(frozenIntent.path("targetAudience").asString()).isEqualTo("大二计算机专业");
        assertThat(frozenIntent.path("durationMinutes").asInt()).isEqualTo(45);
    }

    @Test
    @DisplayName("snapshotOverride 非法字段与非对象请求体返回 40001/40004，而不是静默回退旧值")
    void invalidSnapshotOverrideAndNonObjectBodyAreRejected() throws Exception {
        String sessionId = createReadySession();

        mockMvc.perform(post("/api/sessions/{sessionId}/generate", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "snapshotOverride", Map.of("durationMinutes", 0)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(post("/api/sessions/{sessionId}/generate", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "snapshotOverride", Map.of("topic", "   ")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40004))
                .andExpect(jsonPath("$.data[0]").value("topic"));

        mockMvc.perform(post("/api/sessions/{sessionId}/generate", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "snapshotOverride", Map.of("keyPoints", List.of())))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40004))
                .andExpect(jsonPath("$.data[0]").value("keyPoints"));

        mockMvc.perform(post("/api/sessions/{sessionId}/generate", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.READY_TO_GENERATE);
    }

    @Test
    @DisplayName("收尾补偿：快照已有 resultVersionId 但会话仍 GENERATING 时，下次确认先对账再继续")
    void startGenerationReconcilesSessionWithCommittedSnapshot() throws Exception {
        String sessionId = createReadySession();
        JsonNode first = postGeneration(sessionId, Map.of()).path("data");
        assertThat(awaitTerminal(first.path("taskId").asString()).status()).isEqualTo(TaskStatus.SUCCEEDED);

        ChatSessionEntity session = sessionRepository.findById(sessionId).orElseThrow();
        session.setStatus(SessionStatus.GENERATING);
        session.setUpdatedAt(Instant.now());
        sessionRepository.save(session);

        JsonNode second = postGeneration(sessionId, Map.of()).path("data");
        assertThat(awaitTerminal(second.path("taskId").asString()).status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(sessionRepository.findById(sessionId).orElseThrow().getStatus())
                .isEqualTo(SessionStatus.COMPLETED);
        assertThat(lessonVersionService.commitCalls()).isEqualTo(2);
    }

    @Test
    @DisplayName("无证据告警：检索为空时 SSE payload 明确记录 NO_EVIDENCE_MATCHED，且候选不得编造引用")
    void noEvidenceProducesExplicitWarningAndNoCitations() throws Exception {
        knowledgeRetrievalService.setEvidence(List.of());
        String sessionId = createReadySession();
        JsonNode generated = postGeneration(sessionId, Map.of()).path("data");
        String taskId = generated.path("taskId").asString();
        RecordingTaskEventPublisher.PublishedEvent terminal = awaitTerminal(taskId);
        assertThat(terminal.status()).isEqualTo(TaskStatus.SUCCEEDED);

        RecordingTaskEventPublisher.PublishedEvent evidenceEvent = taskPublisher.events(taskId).stream()
                .filter(event -> event.status() == TaskStatus.RUNNING && event.progress() == 20)
                .findFirst().orElseThrow();
        assertThat(evidenceEvent.message()).contains("无资料命中告警");
        assertThat(textList(objectMapper.valueToTree(payloadMap(evidenceEvent).get("warnings"))))
                .contains("NO_EVIDENCE_MATCHED");
        assertThat(textList(objectMapper.valueToTree(payloadMap(terminal).get("warnings"))))
                .contains("NO_EVIDENCE_MATCHED");

        LessonCandidateDTO committed = lessonVersionService.committedCandidates().getFirst();
        assertThat(committed.blocks()).allSatisfy(block ->
                assertThat(block.citedChunkIds() == null ? List.of() : block.citedChunkIds()).isEmpty());
    }

    @Test
    @DisplayName("引用白名单：模型编造 chunkId 时区块 3 自主校验失败，携带错误清单修复后才提交")
    void hallucinatedChunkIdTriggersSelfHealingRepair() throws Exception {
        modelAdapterClient.injectUnknownCitationOnce();
        String sessionId = createReadySession();
        JsonNode generated = postGeneration(sessionId, Map.of()).path("data");
        String taskId = generated.path("taskId").asString();
        RecordingTaskEventPublisher.PublishedEvent terminal = awaitTerminal(taskId);

        assertThat(terminal.status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(modelAdapterClient.generateCalls()).isEqualTo(1);
        assertThat(modelAdapterClient.repairCalls()).isEqualTo(1);
        assertThat(lessonVersionService.validateCalls()).isEqualTo(2);
        assertThat(lessonVersionService.commitCalls()).isEqualTo(1);

        StructuredPrompt repairPrompt = modelAdapterClient.promptsForScene("LESSON_REPAIR").getFirst();
        JsonNode repairInput = objectMapper.readTree(repairPrompt.userPrompt());
        assertThat(textList(repairInput.path("validationErrors")))
                .anyMatch(error -> error.contains("chunk-ghost-999"));
        LessonCandidateDTO committed = lessonVersionService.committedCandidates().getFirst();
        assertThat(committed.blocks()).allSatisfy(block ->
                assertThat(block.citedChunkIds() == null ? List.of() : block.citedChunkIds())
                        .doesNotContain("chunk-ghost-999"));
    }

    @Test
    @DisplayName("长对话压缩：超过 10 轮后保留最近 4 轮原文，摘要增量合并并作为意图提取上下文")
    void longConversationCompressesHistoryAndKeepsRecentTurns() throws Exception {
        String sessionId = createSession();
        for (int i = 1; i <= 12; i++) {
            String message = "第 " + i + " 轮：授课对象大二，45 分钟，重点讲二叉树遍历。";
            JsonNode reply = sendMessage(sessionId, message, "TEXT", List.of()).path("data");
            assertThat(reply.path("sessionStatus").asString()).isEqualTo("READY_TO_GENERATE");
            if (i == 10) {
                assertThat(modelAdapterClient.summaryCalls()).isZero();
            }
            if (i == 11) {
                assertThat(modelAdapterClient.summaryCalls()).isEqualTo(1);
                assertThat(sessionRepository.findById(sessionId).orElseThrow().getSummaryText()).isNotBlank();
            }
        }

        assertThat(modelAdapterClient.summaryCalls()).isEqualTo(2);
        assertThat(modelAdapterClient.summaryInputs().get(0).path("messages").size()).isEqualTo(12);
        assertThat(modelAdapterClient.summaryInputs().get(1).path("messages").size()).isEqualTo(2);
        assertThat(modelAdapterClient.summaryInputs().get(1).path("previousSummary").asString()).isNotBlank();

        StructuredPrompt lastIntentPrompt = modelAdapterClient.promptsForScene("INTENT_EXTRACT").getLast();
        JsonNode intentInput = objectMapper.readTree(lastIntentPrompt.userPrompt());
        assertThat(intentInput.path("historySummary").asString()).contains("历史摘要");
        assertThat(intentInput.path("recentConversation").size()).isEqualTo(8);
        assertThat(intentInput.path("latestUserMessage").asString()).contains("第 12 轮");
        assertThat(messageRepository.count()).isEqualTo(24);
        ChatSessionEntity session = sessionRepository.findById(sessionId).orElseThrow();
        assertThat(session.getSummarizedUntilMsgId()).isNotNull();
        List<com.teacherai.block3.entity.ChatMessageEntity> storedMessages =
                messageRepository.findBySessionIdOrderByMsgIdAsc(sessionId);
        assertThat(session.getSummarizedUntilMsgId()).isEqualTo(storedMessages.get(13).getMsgId());
    }

    private String createSession() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/projects/proj-test/sessions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode root = json(result);
        assertThat(root.path("data").path("status").asString()).isEqualTo("COLLECTING");
        assertThat(textList(root.path("data").path("activeIntent").path("missingFields")))
                .containsExactly("topic", "targetAudience", "durationMinutes", "keyPoints");
        return root.path("data").path("sessionId").asString();
    }

    private String createReadySession() throws Exception {
        String sessionId = createSession();
        sendMessage(sessionId, "讲二叉树", "TEXT", List.of());
        JsonNode reply = sendMessage(sessionId,
                "补充一下：授课对象大二，课时45分钟，重点讲二叉树遍历（先序与中序）。",
                "TEXT", List.of()).path("data");
        assertThat(reply.path("canGenerate").asBoolean()).isTrue();
        return sessionId;
    }

    private JsonNode sendMessage(String sessionId, String content, String inputType,
                                 List<String> boundMaterialIds) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", content);
        body.put("inputType", inputType);
        body.put("boundMaterialIds", boundMaterialIds);
        MvcResult result = mockMvc.perform(post("/api/sessions/{sessionId}/messages", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return json(result);
    }

    private JsonNode getMessages(String sessionId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/sessions/{sessionId}/messages", sessionId))
                .andExpect(status().isOk())
                .andReturn();
        return json(result);
    }

    private JsonNode postGeneration(String sessionId, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/sessions/{sessionId}/generate", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return json(result);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private RecordingTaskEventPublisher.PublishedEvent awaitTerminal(String taskId) {
        return taskPublisher.awaitTerminal(taskId, Duration.ofSeconds(10));
    }

    private List<String> textList(JsonNode array) {
        List<String> values = new ArrayList<>();
        if (array != null && array.isArray()) {
            array.forEach(node -> values.add(node.asString()));
        }
        return values;
    }

    private int questionMarkCount(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '？') {
                count++;
            }
        }
        return count;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> payloadMap(RecordingTaskEventPublisher.PublishedEvent event) {
        assertThat(event.payload()).isInstanceOf(Map.class);
        return (Map<String, Object>) event.payload();
    }
}
