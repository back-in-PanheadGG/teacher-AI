package com.teacherai.block3.service;

import com.teacherai.block3.entity.ChatIntentSnapshotEntity;
import com.teacherai.block3.entity.ChatTaskNoticeEntity;
import com.teacherai.block3.repository.ChatSessionRepository;
import com.teacherai.block3.repository.ChatTaskNoticeRepository;
import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false")
public class GenerationOutbox {
    private static final Logger log = LoggerFactory.getLogger(GenerationOutbox.class);

    private final ChatTaskNoticeRepository repository;
    private final ChatSessionRepository sessions;
    private final ObjectMapper mapper;
    private final TaskEventPublisher publisher;
    private final TransactionTemplate transactions;

    public GenerationOutbox(ChatTaskNoticeRepository repository, ChatSessionRepository sessions, ObjectMapper mapper,
                            TaskEventPublisher publisher, PlatformTransactionManager manager) {
        this.repository = repository;
        this.sessions = sessions;
        this.mapper = mapper;
        this.publisher = publisher;
        this.transactions = new TransactionTemplate(manager);
    }

    public record Notice(String sessionId, String taskId, String snapshotId, TaskStatus status,
                         String message, Map<String, Object> payload) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(Notice notice) {
        repository.save(new ChatTaskNoticeEntity(notice.taskId(), notice.sessionId(),
                mapper.writeValueAsString(notice)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueRecovered(ChatIntentSnapshotEntity snapshot, String sessionStatus) {
        // 新任务在回填时已保存完整 payload。仅为升级前没有通知记录的快照重建。
        if (repository.existsById(snapshot.getTaskId())) {
            return;
        }
        String version = snapshot.getResultVersionId();
        boolean success = version != null && !version.isBlank();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("snapshotId", snapshot.getSnapshotId());
        payload.put("sessionStatus", sessionStatus);
        if (success) {
            payload.put("versionId", version);
            payload.put("previewUrl", "/api/versions/" + version + "/preview");
            payload.put("sessionFinalized", true);
        } else {
            payload.put("reason", "RECOVERED_AFTER_RESTART");
        }
        enqueue(new Notice(snapshot.getSessionId(), snapshot.getTaskId(), snapshot.getSnapshotId(),
                success ? TaskStatus.SUCCEEDED : TaskStatus.FAILED,
                success ? "已恢复生成的课时，可前往预览区查看" : "服务重启，未完成的课时编排已恢复为可重试状态",
                payload));
    }

    public List<Notice> forSession(String sessionId) {
        return repository.findBySessionId(sessionId).stream()
                .map(row -> mapper.readValue(row.getNoticeJson(), Notice.class)).toList();
    }

    public void replay() {
        repository.findAll().forEach(row -> deliver(row.getTaskId()));
    }

    // 区块 1 的任务更新加入同一事务，SSE 在提交后广播。并发补发者拿锁后若已无记录则直接返回。
    public boolean deliver(String taskId) {
        try {
            return Boolean.TRUE.equals(transactions.execute(status -> {
                var row = repository.findByTaskId(taskId).orElse(null);
                if (row == null) {
                    return true;
                }
                Notice notice = mapper.readValue(row.getNoticeJson(), Notice.class);
                // 快照回填和会话收尾是两个事务，不能在二者之间提前宣布成功。
                if (notice.status() == TaskStatus.SUCCEEDED && sessions.findById(notice.sessionId())
                        .filter(s -> s.getStatus() == SessionStatus.GENERATING)
                        .filter(s -> s.getActiveSnapshotId() == null || notice.snapshotId().equals(s.getActiveSnapshotId()))
                        .isPresent()) {
                    return false;
                }
                publisher.updateProgress(taskId, notice.status(), 100, notice.message(), notice.payload());
                repository.delete(row);
                return true;
            }));
        } catch (RuntimeException failure) {
            log.warn("Block3 任务 {} 终态通知待重试", taskId, failure);
            return false;
        }
    }
}
