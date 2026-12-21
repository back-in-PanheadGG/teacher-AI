package com.teacherai.block3.service;

import com.teacherai.block3.entity.ChatSessionEntity;
import com.teacherai.block3.repository.ChatIntentSnapshotRepository;
import com.teacherai.block3.repository.ChatSessionRepository;
import com.teacherai.block3.service.GenerationOutbox.Notice;
import com.teacherai.block3.state.SessionStateMachine;
import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 生成收尾的归属校验与在线补偿。
 *
 * <p>每次生成启动时把当前快照 ID 写入 {@code chat_session.active_snapshot_id}。迟到的旧任务
 * 在持有会话行锁后必须核对这个 ID，确认自己仍是当前一代任务才能推进状态，防止把新任务 B
 * 误标成 COMPLETED。</p>
 *
 * <p>版本提交后若快照回填/会话收尾暂时失败，会把已提交版本保留在内存 pending 表中，
 * 定时调度、读取消息、读取意图或再次确认生成时都会重试原版本收尾，无需重启即可恢复，也不会重复
 * 提交课时版本。</p>
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class GenerationCompletionService {

    private static final Logger log = LoggerFactory.getLogger(GenerationCompletionService.class);

    private final ChatSessionRepository sessionRepository;
    private final ChatIntentSnapshotRepository snapshotRepository;
    private final SnapshotResultAttacher resultAttacher;
    private final TaskEventPublisher taskEventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    // 同一会话可能有多个迟到的通知，按 taskId 隔离，避免相互覆盖。
    private final GenerationOutbox outbox;
    private final GenerationRecoveryRunner recovery;
    private final ConcurrentHashMap<String, Notice> pending = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LessonOrchestrator.GenerationJob> rollbacks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FailureNotice> failures = new ConcurrentHashMap<>();

    public GenerationCompletionService(ChatSessionRepository sessionRepository,
                                       ChatIntentSnapshotRepository snapshotRepository,
                                       SnapshotResultAttacher resultAttacher,
                                       GenerationOutbox outbox,
                                       GenerationRecoveryRunner recovery,
                                       TaskEventPublisher taskEventPublisher,
                                       ObjectMapper objectMapper,
                                       PlatformTransactionManager transactionManager) {
        this.sessionRepository = sessionRepository;
        this.snapshotRepository = snapshotRepository;
        this.resultAttacher = resultAttacher;
        this.outbox = outbox;
        this.recovery = recovery;
        this.taskEventPublisher = taskEventPublisher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 先把快照结果版本幂等回填，再对会话行加锁核对“当前是否仍是这个任务”。
     * 迟到的旧任务若发现会话已属于新的快照，只作为旧任务成功结束，不修改新任务的状态。
     */
    public void completeSession(Notice notice) {
        String sessionId = notice.sessionId();
        String snapshotId = notice.snapshotId();
        String versionId = (String) notice.payload().get("versionId");
        // 快照结果和待发通知原子写入。重试同一版本时不能重新创建已成功投递的通知。
        transactionTemplate.executeWithoutResult(status -> {
            if (resultAttacher.attachIfAbsent(snapshotId, versionId)) {
                outbox.enqueue(notice);
            }
        });

        transactionTemplate.executeWithoutResult(status -> {
            ChatSessionEntity session = sessionRepository.findByIdForUpdate(sessionId)
                    .orElseThrow(() -> new IllegalStateException("备课会话不存在: " + sessionId));
            if (session.getStatus() != SessionStatus.GENERATING
                    || !isCurrentGeneration(session, snapshotId)) {
                return;
            }
            SessionStatus next = SessionStateMachine.afterGenerationSucceeded(session.getStatus());
            session.setStatus(next);
            session.setActiveSnapshotId(null);
            session.setUpdatedAt(Instant.now());
            sessionRepository.save(session);
        });
    }

    /**
     * 生成失败时只回滚仍属于当前任务的那一代会话；迟到的旧任务不能把新任务打回 READY。
     */
    public void rollbackSession(LessonOrchestrator.GenerationJob job) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                ChatSessionEntity session = sessionRepository.findByIdForUpdate(job.sessionId()).orElse(null);
                if (session == null || session.getStatus() != SessionStatus.GENERATING
                        || !isCurrentGeneration(session, job.snapshotId())) {
                    return;
                }
                boolean intentComplete = IntentRules.isIntentComplete(objectMapper, session.getActiveIntentJson());
                session.setStatus(SessionStateMachine.afterGenerationFailed(
                        session.getStatus(), intentComplete
                ));
                session.setActiveSnapshotId(null);
                session.setUpdatedAt(Instant.now());
                sessionRepository.save(session);
            });
            rollbacks.remove(job.taskId(), job);
        } catch (RuntimeException rollbackFailure) {
            rollbacks.put(job.taskId(), job);
            log.error("Block3 任务 {} 回滚会话 {} 失败", job.taskId(), job.sessionId(), rollbackFailure);
        }
    }

    /**
     * 记录已经成功提交到区块 4、但仍缺少快照回填/会话收尾的版本。
     */
    public void registerPending(Notice notice) {
        pending.put(notice.taskId(), notice);
    }

    public void publishSuccess(String taskId) {
        outbox.deliver(taskId);
    }

    public void publishFailure(String sessionId, String taskId, int progress, String message,
                               Map<String, Object> payload) {
        FailureNotice notice = new FailureNotice(sessionId, taskId, progress, message, payload);
        try {
            taskEventPublisher.updateProgress(taskId, TaskStatus.FAILED, progress, message, payload);
            failures.remove(taskId, notice);
        } catch (RuntimeException failure) {
            failures.put(taskId, notice);
            log.warn("Block3 任务 {} 失败通知待重试", taskId, failure);
        }
    }

    public Optional<Notice> pendingFor(String sessionId) {
        return pending.values().stream().filter(n -> sessionId.equals(n.sessionId())).findFirst()
                .or(() -> outbox.forSession(sessionId).stream().findFirst());
    }

    @Scheduled(initialDelay = 30000, fixedDelay = 30000)
    public void retryOutstanding() {
        recovery.retryFailed();
        rollbacks.values().forEach(this::rollbackSession);
        failures.values().forEach(this::retryFailure);
        pending.values().forEach(this::retryCompletion);
        outbox.replay();
    }

    private void retryFailure(FailureNotice notice) {
        publishFailure(notice.sessionId(), notice.taskId(), notice.progress(), notice.message(), notice.payload());
    }

    /** 先完成未落库的收尾，再补发已落库的终态。确认生成时返回原任务，避免重复提交。 */
    public RetryOutcome retryPending(String sessionId) {
        recovery.retryFailed(sessionId);
        rollbacks.values().stream().filter(job -> sessionId.equals(job.sessionId()))
                .forEach(this::rollbackSession);
        failures.values().stream().filter(n -> sessionId.equals(n.sessionId())).forEach(this::retryFailure);
        Notice last = null;
        boolean waiting = false;
        for (Notice notice : pending.values()) {
            if (sessionId.equals(notice.sessionId())) {
                waiting |= !retryCompletion(notice);
                last = notice;
            }
        }
        for (Notice notice : outbox.forSession(sessionId)) {
            boolean sent = outbox.deliver(notice.taskId());
            if (notice.status() == TaskStatus.SUCCEEDED) {
                waiting |= !sent;
                last = notice;
            }
        }
        return new RetryOutcome(last, last != null && !waiting, waiting);
    }

    private boolean retryCompletion(Notice notice) {
        synchronized (notice) {
            if (pending.get(notice.taskId()) != notice) {
                return true;
            }
            try {
                completeSession(notice);
                pending.remove(notice.taskId(), notice);
                return true;
            } catch (RuntimeException failure) {
                log.warn("Block3 会话 {} 的任务 {} 待收尾", notice.sessionId(), notice.taskId(), failure);
                return false;
            }
        }
    }

    private boolean isCurrentGeneration(ChatSessionEntity session, String snapshotId) {
        String active = session.getActiveSnapshotId();
        if (active != null) {
            return Objects.equals(active, snapshotId);
        }
        // 兼容升级前没有 active_snapshot_id 的旧 GENERATING 行：只有在“最新快照就是它”时才认定它仍是当前任务。
        return snapshotRepository.findCurrent(session)
                .map(latest -> Objects.equals(snapshotId, latest.getSnapshotId()))
                .orElse(false);
    }

    private record FailureNotice(String sessionId, String taskId, int progress, String message,
                                 Map<String, Object> payload) {}

    public record RetryOutcome(Notice pending,
                               boolean recovered,
                               boolean stillPending) {
    }
}
