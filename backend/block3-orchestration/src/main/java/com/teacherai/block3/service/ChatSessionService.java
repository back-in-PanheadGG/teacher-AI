package com.teacherai.block3.service;

import com.teacherai.block3.entity.ChatIntentSnapshotEntity;
import com.teacherai.block3.entity.ChatMessageEntity;
import com.teacherai.block3.entity.ChatSessionEntity;
import com.teacherai.block3.repository.ChatIntentSnapshotRepository;
import com.teacherai.block3.repository.ChatMessageRepository;
import com.teacherai.block3.repository.ChatSessionRepository;
import com.teacherai.block3.state.SessionStateMachine;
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
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 区块 3 真实会话服务：多轮上下文管理、结构化意图提取、缺项澄清与生成启动幂等控制。
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class ChatSessionService {

    private static final Logger log = LoggerFactory.getLogger(ChatSessionService.class);

    private final ChatSessionRepository sessionRepository;
    private final ChatMessageRepository messageRepository;
    private final ChatIntentSnapshotRepository snapshotRepository;
    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final TaskEventPublisher taskEventPublisher;
    private final IntentExtractionService intentExtractionService;
    private final HistoryCompressionService historyCompressionService;
    private final LessonOrchestrator lessonOrchestrator;
    private final SessionLockRegistry lockRegistry;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public ChatSessionService(ChatSessionRepository sessionRepository,
                              ChatMessageRepository messageRepository,
                              ChatIntentSnapshotRepository snapshotRepository,
                              ProjectOwnershipChecker projectOwnershipChecker,
                              TaskEventPublisher taskEventPublisher,
                              IntentExtractionService intentExtractionService,
                              HistoryCompressionService historyCompressionService,
                              LessonOrchestrator lessonOrchestrator,
                              SessionLockRegistry lockRegistry,
                              ObjectMapper objectMapper,
                              PlatformTransactionManager transactionManager) {
        this.sessionRepository = sessionRepository;
        this.messageRepository = messageRepository;
        this.snapshotRepository = snapshotRepository;
        this.projectOwnershipChecker = projectOwnershipChecker;
        this.taskEventPublisher = taskEventPublisher;
        this.intentExtractionService = intentExtractionService;
        this.historyCompressionService = historyCompressionService;
        this.lessonOrchestrator = lessonOrchestrator;
        this.lockRegistry = lockRegistry;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public SessionDTO createSession(String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        String sessionId = IdGenerator.prefixed("sess-", 16);
        Instant now = Instant.now();
        IntentSnapshotDTO emptyIntent = IntentRules.emptyIntent();
        ChatSessionEntity entity = new ChatSessionEntity(
                sessionId, projectId, SessionStatus.COLLECTING, null,
                writeIntent(emptyIntent), now, now
        );
        transactionTemplate.executeWithoutResult(status -> sessionRepository.save(entity));
        return new SessionDTO(sessionId, projectId, SessionStatus.COLLECTING, emptyIntent, now, now);
    }

    public SessionMessagesResponse getMessages(String sessionId) {
        reconcileBeforeRead(sessionId);
        SessionBundle bundle = loadBundle(sessionId);
        return new SessionMessagesResponse(sessionId, bundle.status(), bundle.intent(), bundle.messages());
    }

    public ChatReplyDTO sendMessage(String sessionId, SendMessageRequest request) {
        // 先验证会话存在与项目归属，避免任意随机 sessionId 参与加锁/哈希分片。
        loadBundle(sessionId);
        if (request == null || request.content() == null || request.content().isBlank()) {
            throw new BusinessException(ErrorCode.EMPTY_MESSAGE);
        }

        String content = request.content().trim();
        InputType inputType = request.inputType() == null ? InputType.TEXT : request.inputType();
        ReentrantLock lock = lockRegistry.forSession(sessionId);
        lock.lock();
        try {
            SessionBundle bundle = loadBundle(sessionId);
            List<String> boundMaterialIds = request.boundMaterialIds() != null
                    ? IntentRules.sanitizeList(request.boundMaterialIds())
                    : bundle.intent().boundMaterialIds();

            // 长对话：只把“历史摘要 + 最近 4 轮原文 + 最新发言”送去提取意图，避免上下文无限增长。
            HistoryCompressionService.PreparedHistory prepared = historyCompressionService.prepare(
                    bundle.projectId(), bundle.summaryText(), bundle.summarizedUntilMsgId(), bundle.messages()
            );
            IntentSnapshotDTO updated = intentExtractionService.extract(
                    bundle.projectId(), bundle.intent(), prepared.summaryText(),
                    prepared.contextMessages(), content, boundMaterialIds
            );
            List<String> missing = updated.missingFields();
            boolean canGenerate = missing.isEmpty();
            String intentJson = writeIntent(updated);

            // 慢 LLM 调用结束后，用行锁读取最新会话状态再落库：异步编排可能已在这期间 COMPLETED，
            // 不能把先前读到的 GENERATING 旧状态覆盖回去。
            ChatReplyDTO reply = transactionTemplate.execute(status -> {
                ChatSessionEntity session = requireOwnedSessionForUpdate(sessionId);
                SessionStatus nextStatus = SessionStateMachine.afterIntentUpdated(
                        session.getStatus(), canGenerate
                );
                String replyText = ClarificationPolicy.buildReply(updated, missing, nextStatus);
                Instant now = Instant.now();
                session.setActiveIntentJson(intentJson);
                session.setSummaryText(prepared.summaryText());
                session.setSummarizedUntilMsgId(prepared.summarizedUntilMsgId());
                session.setStatus(nextStatus);
                session.setUpdatedAt(now);
                sessionRepository.save(session);
                messageRepository.save(new ChatMessageEntity(sessionId, "USER", content, inputType, now));
                messageRepository.save(new ChatMessageEntity(
                        sessionId, "ASSISTANT", replyText, InputType.TEXT, now
                ));
                return new ChatReplyDTO(replyText, updated, missing, canGenerate, nextStatus);
            });
            return Objects.requireNonNull(reply, "发言落库事务不应返回空回复");
        } finally {
            lock.unlock();
        }
    }

    public IntentSnapshotDTO getIntent(String sessionId) {
        reconcileBeforeRead(sessionId);
        return loadBundle(sessionId).intent();
    }

    /**
     * 冻结快照并创建异步任务。状态校验、覆盖微调、taskId 创建和快照写入在同一把会话锁
     * 与同一个数据库事务内完成；事务提交后才投递到有界线程池。
     */
    public GenerateLessonResponse startGeneration(String sessionId, GenerateLessonRequest request) {
        IntentSnapshotDTO override = request == null ? null : request.snapshotOverride();
        // Java 调用方给出的 DTO 中 boolean 字段即其明确的最终值（false 也是显式关闭）。
        return startGeneration(sessionId, override, override != null);
    }

    public GenerateLessonResponse startGeneration(String sessionId,
                                                  IntentSnapshotDTO snapshotOverride,
                                                  boolean needCodeDemoSpecified) {
        verifySessionAccess(sessionId);
        ReentrantLock lock = lockRegistry.forSession(sessionId);
        lock.lock();
        try {
            // 独立事务先提交对账结果：即使本次确认随后因意图缺项失败回滚，也不会把已生成版本
            // 留成 GENERATING。
            reconcileBeforeRead(sessionId);
            String snapshotId = IdGenerator.prefixed("snap-", 16);
            StartPlan plan = transactionTemplate.execute(status -> {
                // 数据库行锁是本实例锁之外的第二道幂等保护：多实例同时确认时只有一个事务能先提交。
                ChatSessionEntity session = requireOwnedSessionForUpdate(sessionId);
                // GENERATING 中重复触发在这里直接返回 40903，且不会改动任何字段。
                SessionStatus generatingStatus = SessionStateMachine.afterGenerationStarted(session.getStatus());
                IntentSnapshotDTO current = readIntent(session.getActiveIntentJson());
                IntentSnapshotDTO frozen = IntentRules.applyOverride(
                        current, snapshotOverride, needCodeDemoSpecified
                );
                if (!frozen.missingFields().isEmpty()) {
                    throw new BusinessException(
                            ErrorCode.INTENT_INCOMPLETE,
                            "尚缺少必填教学意图字段: " + String.join(", ", frozen.missingFields()),
                            frozen.missingFields()
                    );
                }

                Instant now = Instant.now();
                String taskId = taskEventPublisher.createTask(
                        session.getProjectId(), TaskType.GENERATE, "意图已冻结，开始编排课时"
                );
                if (taskId == null || taskId.isBlank()) {
                    throw new IllegalStateException("异步任务发布器未返回 taskId");
                }
                String frozenJson = writeIntent(frozen);

                session.setStatus(generatingStatus);
                session.setActiveIntentJson(frozenJson);
                session.setUpdatedAt(now);
                sessionRepository.save(session);
                snapshotRepository.save(new ChatIntentSnapshotEntity(
                        snapshotId, sessionId, session.getProjectId(), frozenJson, taskId, now
                ));
                return new StartPlan(session.getProjectId(), taskId, snapshotId, frozen);
            });
            if (plan == null) {
                throw new IllegalStateException("生成启动事务未返回执行计划");
            }

            try {
                lessonOrchestrator.submitGeneration(new LessonOrchestrator.GenerationJob(
                        sessionId, plan.projectId(), plan.taskId(), plan.snapshotId(), plan.snapshot()
                ));
            } catch (RuntimeException submitFailure) {
                compensateSubmitFailure(sessionId, plan, submitFailure);
                throw new BusinessException(
                        ErrorCode.INTERNAL_ERROR, "编排任务提交失败，请稍后重试", submitFailure
                );
            }
            return new GenerateLessonResponse(plan.taskId(), plan.snapshotId());
        } finally {
            lock.unlock();
        }
    }

    private SessionBundle loadBundle(String sessionId) {
        SessionBundle bundle = transactionTemplate.execute(status -> {
            ChatSessionEntity session = requireOwnedSession(sessionId);
            List<ChatMessageDTO> messages = messageRepository.findBySessionIdOrderByMsgIdAsc(sessionId)
                    .stream()
                    .map(this::toMessageDto)
                    .toList();
            return new SessionBundle(
                    session.getProjectId(), session.getStatus(), session.getSummaryText(),
                    session.getSummarizedUntilMsgId(), readIntent(session.getActiveIntentJson()), messages
            );
        });
        return Objects.requireNonNull(bundle, "会话读取事务不应返回空");
    }

    private void verifySessionAccess(String sessionId) {
        transactionTemplate.executeWithoutResult(status -> requireOwnedSession(sessionId));
    }

    /**
     * 读取会话前只对“当前为 GENERATING”的记录做轻量检查；若最近快照已回填 resultVersionId，
     * 则先收敛为 COMPLETED，避免刷新后仍显示生成中或误返回 40903。
     */
    private void reconcileBeforeRead(String sessionId) {
        Boolean generating = transactionTemplate.execute(status ->
                requireOwnedSession(sessionId).getStatus() == SessionStatus.GENERATING
        );
        if (!Boolean.TRUE.equals(generating)) {
            return;
        }
        transactionTemplate.executeWithoutResult(status ->
                reconcileCompletedGeneration(requireOwnedSessionForUpdate(sessionId))
        );
    }

    /**
     * 对账最近一次快照：若版本已回填而会话仍停在 GENERATING（收尾事务失败后的遗留），
     * 则将会话推进到 COMPLETED。调用方必须已持有 chat_session 行锁。
     */
    private void reconcileCompletedGeneration(ChatSessionEntity session) {
        if (session.getStatus() != SessionStatus.GENERATING) {
            return;
        }
        ChatIntentSnapshotEntity latest = snapshotRepository
                .findFirstBySessionIdOrderByCreatedAtDescSnapshotIdDesc(session.getSessionId())
                .orElse(null);
        if (latest == null || latest.getResultVersionId() == null || latest.getResultVersionId().isBlank()) {
            return;
        }
        session.setStatus(SessionStateMachine.transition(session.getStatus(), SessionStatus.COMPLETED));
        session.setUpdatedAt(Instant.now());
        sessionRepository.save(session);
    }

    private ChatSessionEntity requireOwnedSession(String sessionId) {
        ChatSessionEntity session = requireSession(sessionId);
        projectOwnershipChecker.requireOwnedProject(session.getProjectId());
        return session;
    }

    private ChatSessionEntity requireOwnedSessionForUpdate(String sessionId) {
        ChatSessionEntity session = sessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.SESSION_NOT_FOUND, "备课会话不存在: " + sessionId
                ));
        projectOwnershipChecker.requireOwnedProject(session.getProjectId());
        return session;
    }

    private ChatSessionEntity requireSession(String sessionId) {
        return sessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.SESSION_NOT_FOUND, "备课会话不存在: " + sessionId
                ));
    }

    private ChatMessageDTO toMessageDto(ChatMessageEntity entity) {
        return new ChatMessageDTO(
                entity.getMsgId(), entity.getSessionId(), entity.getRole(), entity.getContent(),
                entity.getInputType(), entity.getCreatedAt()
        );
    }

    private IntentSnapshotDTO readIntent(String json) {
        if (json == null || json.isBlank()) {
            return IntentRules.emptyIntent();
        }
        return IntentRules.withMissingFields(objectMapper.readValue(json, IntentSnapshotDTO.class));
    }

    private String writeIntent(IntentSnapshotDTO intent) {
        return objectMapper.writeValueAsString(intent);
    }

    /**
     * 任务投递失败（典型为有界队列已满）时恢复会话并终结已创建的任务，避免永久 GENERATING。
     */
    private void compensateSubmitFailure(String sessionId, StartPlan plan, RuntimeException cause) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                ChatSessionEntity session = sessionRepository.findByIdForUpdate(sessionId).orElse(null);
                if (session != null && session.getStatus() == SessionStatus.GENERATING) {
                    boolean intentComplete = readIntent(session.getActiveIntentJson())
                            .missingFields().isEmpty();
                    session.setStatus(SessionStateMachine.afterGenerationFailed(
                            session.getStatus(), intentComplete
                    ));
                    session.setUpdatedAt(Instant.now());
                    sessionRepository.save(session);
                }
            });
        } catch (RuntimeException rollbackFailure) {
            log.error("Block3 投递失败后回滚会话 {} 失败", sessionId, rollbackFailure);
        }

        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reason", "TASK_REJECTED");
            payload.put("snapshotId", plan.snapshotId());
            taskEventPublisher.updateProgress(
                    plan.taskId(), TaskStatus.FAILED, 100,
                    "编排任务提交失败，未开始执行: " + readableMessage(cause), payload
            );
        } catch (RuntimeException publishFailure) {
            log.error("Block3 投递失败后标记任务 {} FAILED 失败", plan.taskId(), publishFailure);
        }
    }

    private String readableMessage(Throwable throwable) {
        if (throwable == null) {
            return "未知错误";
        }
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    private record SessionBundle(String projectId,
                                 SessionStatus status,
                                 String summaryText,
                                 Long summarizedUntilMsgId,
                                 IntentSnapshotDTO intent,
                                 List<ChatMessageDTO> messages) {
    }

    private record StartPlan(String projectId,
                             String taskId,
                             String snapshotId,
                             IntentSnapshotDTO snapshot) {
    }
}
