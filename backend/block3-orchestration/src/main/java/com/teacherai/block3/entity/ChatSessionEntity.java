package com.teacherai.block3.entity;

import com.teacherai.contract.chat.SessionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/** chat_session：备课会话状态机、当前意图草稿与早期对话摘要。 */
@Entity
@Table(name = "chat_session", indexes = {
        @Index(name = "idx_chat_session_project", columnList = "project_id, created_at"),
        @Index(name = "idx_chat_session_status", columnList = "project_id, status")
})
public class ChatSessionEntity {

    @Id
    @Column(name = "session_id", length = 36, nullable = false)
    private String sessionId;

    @Column(name = "project_id", length = 36, nullable = false)
    private String projectId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 32, nullable = false)
    private SessionStatus status;

    @Column(name = "active_snapshot_id", length = 36)
    private String activeSnapshotId;

    @Column(name = "summary_text", columnDefinition = "TEXT")
    private String summaryText;

    @Column(name = "summarized_until_msg_id")
    private Long summarizedUntilMsgId;

    @Column(name = "active_intent_json", columnDefinition = "LONGTEXT", nullable = false)
    private String activeIntentJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public ChatSessionEntity() {
    }

    public ChatSessionEntity(String sessionId, String projectId, SessionStatus status,
                             String summaryText, String activeIntentJson,
                             Instant createdAt, Instant updatedAt) {
        this.sessionId = sessionId;
        this.projectId = projectId;
        this.status = status;
        this.summaryText = summaryText;
        this.activeIntentJson = activeIntentJson;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getProjectId() {
        return projectId;
    }

    public void setProjectId(String projectId) {
        this.projectId = projectId;
    }

    public SessionStatus getStatus() {
        return status;
    }

    public void setStatus(SessionStatus status) {
        this.status = status;
    }

    public String getActiveSnapshotId() {
        return activeSnapshotId;
    }

    public void setActiveSnapshotId(String activeSnapshotId) {
        this.activeSnapshotId = activeSnapshotId;
    }

    public String getSummaryText() {
        return summaryText;
    }

    public void setSummaryText(String summaryText) {
        this.summaryText = summaryText;
    }

    public Long getSummarizedUntilMsgId() {
        return summarizedUntilMsgId;
    }

    public void setSummarizedUntilMsgId(Long summarizedUntilMsgId) {
        this.summarizedUntilMsgId = summarizedUntilMsgId;
    }

    public String getActiveIntentJson() {
        return activeIntentJson;
    }

    public void setActiveIntentJson(String activeIntentJson) {
        this.activeIntentJson = activeIntentJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
