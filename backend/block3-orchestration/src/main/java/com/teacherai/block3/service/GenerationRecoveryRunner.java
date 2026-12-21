package com.teacherai.block3.service;

import com.teacherai.block3.entity.ChatIntentSnapshotEntity;
import com.teacherai.block3.entity.ChatSessionEntity;
import com.teacherai.block3.repository.ChatIntentSnapshotRepository;
import com.teacherai.block3.repository.ChatSessionRepository;
import com.teacherai.block3.state.SessionStateMachine;
import com.teacherai.contract.chat.SessionStatus;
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
import java.util.Objects;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 启动时修复上次进程异常退出遗留的 GENERATING 会话。
 *
 * <p>编排线程池是内存态的，JVM 退出后不可能继续执行。启动恢复逻辑据此认为所有存量
 * GENERATING 会话都已失去执行线程：若当前冻结快照已有 resultVersionId，则说明版本
 * 已提交、直接收敛为 COMPLETED；否则按当前意图草稿是否完整恢复为 READY_TO_GENERATE 或
 * COLLECTING，并按结果补发任务终态，通知失败时保留在线重试记录。</p>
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
    private final GenerationOutbox outbox;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ConcurrentHashMap<String, Orphan> retries = new ConcurrentHashMap<>();

    private record Orphan(String sessionId, String activeSnapshotId) {}

    public GenerationRecoveryRunner(ChatSessionRepository sessionRepository,
                                    ChatIntentSnapshotRepository snapshotRepository,
                                    GenerationOutbox outbox,
                                    ObjectMapper objectMapper,
                                    PlatformTransactionManager transactionManager) {
        this.sessionRepository = sessionRepository;
        this.snapshotRepository = snapshotRepository;
        this.outbox = outbox;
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
        List<Orphan> orphans = transactionTemplate.execute(status ->
                sessionRepository.findByStatus(SessionStatus.GENERATING).stream()
                        .map(row -> new Orphan(row.getSessionId(), row.getActiveSnapshotId()))
                        .toList()
        );
        int recovered = 0;
        for (Orphan orphan : orphans) {
            if (recoverOne(orphan)) {
                recovered++;
            }
        }
        // 也要处理上次已完成但未通知的会话，即使本轮扫描没有 GENERATING。
        outbox.replay();
        if (recovered > 0) {
            log.warn("Block3 启动恢复：已修复 {} 个遗留 GENERATING 会话", recovered);
        }
        return recovered;
    }

    void retryFailed() {
        retries.values().forEach(this::recoverOne);
    }

    void retryFailed(String sessionId) {
        Orphan orphan = retries.get(sessionId);
        if (orphan != null) {
            recoverOne(orphan);
        }
    }

    private boolean recoverOne(Orphan orphan) {
        String sessionId = orphan.sessionId();
        try {
            Boolean recovered = transactionTemplate.execute(status -> {
                ChatSessionEntity session = sessionRepository.findByIdForUpdate(sessionId).orElse(null);
                if (session == null || session.getStatus() != SessionStatus.GENERATING
                        || !Objects.equals(session.getActiveSnapshotId(), orphan.activeSnapshotId())) {
                    return false;
                }
                ChatIntentSnapshotEntity latest = snapshotRepository.findCurrent(session).orElse(null);
                boolean hasResult = latest != null
                        && latest.getResultVersionId() != null
                        && !latest.getResultVersionId().isBlank();

                SessionStatus target;
                if (hasResult) {
                    target = SessionStateMachine.transition(session.getStatus(), SessionStatus.COMPLETED);
                } else {
                    target = SessionStateMachine.afterGenerationFailed(
                            session.getStatus(), IntentRules.isIntentComplete(objectMapper, session.getActiveIntentJson())
                    );
                }
                session.setStatus(target);
                session.setActiveSnapshotId(null);
                session.setUpdatedAt(Instant.now());
                sessionRepository.save(session);
                if (latest != null) {
                    outbox.enqueueRecovered(latest, target.name());
                }
                return true;
            });
            retries.remove(sessionId, orphan);
            return Boolean.TRUE.equals(recovered);
        } catch (RuntimeException recoveryFailure) {
            retries.put(sessionId, orphan);
            log.error("Block3 启动恢复会话 {} 失败", sessionId, recoveryFailure);
            return false;
        }
    }

}
