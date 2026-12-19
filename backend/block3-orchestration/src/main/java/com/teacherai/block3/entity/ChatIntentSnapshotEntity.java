package com.teacherai.block3.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * chat_intent_snapshot：触发一次生成时冻结的不可变意图。
 *
 * <p>intent_json 等审计字段均为 {@code updatable = false}；生成成功后仅通过仓储层的
 * 条件更新语句回填一次 {@code result_version_id}，不提供修改意图内容的入口。</p>
 */
@Entity
@Table(name = "chat_intent_snapshot", indexes = {
        @Index(name = "idx_chat_snapshot_session", columnList = "session_id, created_at"),
        @Index(name = "idx_chat_snapshot_project", columnList = "project_id, created_at"),
        @Index(name = "idx_chat_snapshot_task", columnList = "task_id")
})
public class ChatIntentSnapshotEntity {

    @Id
    @Column(name = "snapshot_id", length = 36, nullable = false)
    private String snapshotId;

    @Column(name = "session_id", length = 36, nullable = false, updatable = false)
    private String sessionId;

    @Column(name = "project_id", length = 36, nullable = false, updatable = false)
    private String projectId;

    @Column(name = "intent_json", columnDefinition = "LONGTEXT", nullable = false, updatable = false)
    private String intentJson;

    @Column(name = "task_id", length = 36, nullable = false, updatable = false)
    private String taskId;

    @Column(name = "result_version_id", length = 36)
    private String resultVersionId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public ChatIntentSnapshotEntity() {
    }

    public ChatIntentSnapshotEntity(String snapshotId, String sessionId, String projectId,
                                    String intentJson, String taskId, Instant createdAt) {
        this.snapshotId = snapshotId;
        this.sessionId = sessionId;
        this.projectId = projectId;
        this.intentJson = intentJson;
        this.taskId = taskId;
        this.createdAt = createdAt;
        this.resultVersionId = null;
    }

    public String getSnapshotId() {
        return snapshotId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getProjectId() {
        return projectId;
    }

    public String getIntentJson() {
        return intentJson;
    }

    public String getTaskId() {
        return taskId;
    }

    public String getResultVersionId() {
        return resultVersionId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
