package com.teacherai.block3.service;

import com.teacherai.block3.entity.ChatIntentSnapshotEntity;
import com.teacherai.block3.entity.ChatSessionEntity;
import com.teacherai.block3.repository.ChatIntentSnapshotRepository;
import com.teacherai.block3.repository.ChatSessionRepository;
import com.teacherai.block3.state.SessionStateMachine;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动时修复上次进程异常退出遗留的 GENERATING 会话。
 *
 * <p>编排线程池是内存态的，JVM 退出后不可能继续执行。启动恢复逻辑据此认为所有存量
 * GENERATING 会话都已失去执行线程：若最近一次冻结快照已有 resultVersionId，则说明版本
 * 已提交、直接收敛为 COMPLETED；否则按当前意图草稿是否完整恢复为 READY_TO_GENERATE 或
 * COLLECTING，并尽力把遗留异步任务标记为 FAILED，绝不让会话永久卡在 GENERATING。</p>
 *
 * <p><strong>部署约束：</strong>启动恢复假定同一时刻只有一个应用实例在运行（开发/演示默认
 * 单实例）；多实例部署需要引入任务租约/心跳后再启用该扫描，否则实例 B 重启可能误回滚
 * 实例 A 正在执行的任务。</p>
 */
@Component
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class GenerationRecoveryRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GenerationRecoveryRunner.class);

    private final ChatSessionRepository sessionRepository;
    private final ChatIntentSnapshotRepository snapshotRepository;
    private final TaskEventPublisher taskEventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public GenerationRecoveryRunner(ChatSessionRepository sessionRepository,
                                    ChatIntentSnapshotRepository snapshotRepository,
                                    TaskEventPublisher taskEventPublisher,
                                    ObjectMapper objectMapper,
                                    PlatformTransactionManager transactionManager) {
        this.sessionRepository = sessionRepository;
        this.snapshotRepository = snapshotRepository;
        this.taskEventPublisher = taskEventPublisher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        recoverOrphanedSessions();
    }

    /**
     * 可由启动 Runner 自动调用，也可在运维测试中显式调用。
     *
     * @return 本次修复的 GENERATING 会话数量
     */
    public int recoverOrphanedSessions() {
        List<String> sessionIds = transactionTemplate.execute(status ->
                sessionRepository.findByStatus(SessionStatus.GENERATING).stream()
                        .map(ChatSessionEntity::getSessionId)
                        .toList()
        );
        if (sessionIds == null || sessionIds.isEmpty()) {
            return 0;
        }

        int recovered = 0;
        for (String sessionId : sessionIds) {
            if (recoverOne(sessionId)) {
                recovered++;
            }
        }
        if (recovered > 0) {
            log.warn("Block3 启动恢复：已修复 {} 个遗留 GENERATING 会话", recovered);
        }
        return recovered;
    }

    private boolean recoverOne(String sessionId) {
        try {
            RecoveryPlan plan = transactionTemplate.execute(status -> {
                ChatSessionEntity session = sessionRepository.findByIdForUpdate(sessionId).orElse(null);
                if (session == null || session.getStatus() != SessionStatus.GENERATING) {
                    return null;
                }
                ChatIntentSnapshotEntity latest = snapshotRepository
                        .findFirstBySessionIdOrderByCreatedAtDescSnapshotIdDesc(sessionId)
                        .orElse(null);
                boolean hasResult = latest != null
                        && latest.getResultVersionId() != null
                        && !latest.getResultVersionId().isBlank();

                SessionStatus target;
                if (hasResult) {
                    target = SessionStateMachine.transition(session.getStatus(), SessionStatus.COMPLETED);
                } else {
                    target = SessionStateMachine.afterGenerationFailed(
                            session.getStatus(), isIntentComplete(session.getActiveIntentJson())
                    );
                }
                session.setStatus(target);
                session.setUpdatedAt(Instant.now());
                sessionRepository.save(session);
                return new RecoveryPlan(
                        latest == null ? null : latest.getSnapshotId(),
                        latest == null ? null : latest.getTaskId(),
                        hasResult,
                        target
                );
            });
            if (plan == null) {
                return false;
            }

            // 阶段提交后再通知任务发布器：即使任务已是终态/不存在，也不影响会话已恢复。
            if (!plan.hasResult() && plan.taskId() != null && !plan.taskId().isBlank()) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("reason", "RECOVERED_AFTER_RESTART");
                payload.put("snapshotId", plan.snapshotId());
                payload.put("sessionStatus", plan.sessionStatus().name());
                try {
                    taskEventPublisher.updateProgress(
                            plan.taskId(), TaskStatus.FAILED, 100,
                            "服务重启，未完成的课时编排已恢复为可重试状态", payload
                    );
                } catch (RuntimeException publishFailure) {
                    log.warn("Block3 恢复会话 {} 时未能标记旧任务 {}: {}",
                            sessionId, plan.taskId(), publishFailure.getMessage());
                }
            }
            return true;
        } catch (RuntimeException recoveryFailure) {
            log.error("Block3 启动恢复会话 {} 失败", sessionId, recoveryFailure);
            return false;
        }
    }

    private boolean isIntentComplete(String activeIntentJson) {
        if (activeIntentJson == null || activeIntentJson.isBlank()) {
            return false;
        }
        try {
            IntentSnapshotDTO intent = objectMapper.readValue(activeIntentJson, IntentSnapshotDTO.class);
            return IntentRules.withMissingFields(intent).missingFields().isEmpty();
        } catch (RuntimeException malformedJson) {
            return false;
        }
    }

    private record RecoveryPlan(String snapshotId,
                                String taskId,
                                boolean hasResult,
                                SessionStatus sessionStatus) {
    }
}
