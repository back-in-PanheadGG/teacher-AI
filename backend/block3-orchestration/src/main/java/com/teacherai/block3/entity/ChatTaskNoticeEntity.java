package com.teacherai.block3.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/** 与会话收尾同事务写入，任务终态提交后删除。 */
@Entity
@Table(name = "chat_task_notice", indexes =
        @Index(name = "idx_chat_notice_session", columnList = "session_id"))
public class ChatTaskNoticeEntity {

    @Id
    @Column(name = "task_id", length = 36)
    private String taskId;

    @Column(name = "session_id", length = 36, nullable = false)
    private String sessionId;

    @Column(name = "notice_json", nullable = false, columnDefinition = "LONGTEXT")
    private String noticeJson;

    protected ChatTaskNoticeEntity() {}

    public ChatTaskNoticeEntity(String taskId, String sessionId, String noticeJson) {
        this.taskId = taskId;
        this.sessionId = sessionId;
        this.noticeJson = noticeJson;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getTaskId() {
        return taskId;
    }

    public String getNoticeJson() {
        return noticeJson;
    }
}
