package com.teacherai.block6.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "lecture_script", indexes = {
        @Index(name = "idx_lecture_script_project", columnList = "project_id, version_id, updated_at"),
        @Index(name = "idx_lecture_script_version", columnList = "version_id, updated_at")
})
public class LectureScriptEntity {

    @Id
    @Column(name = "script_id", length = 64)
    private String scriptId;

    @Column(name = "project_id", length = 64, nullable = false)
    private String projectId;

    @Column(name = "version_id", length = 64, nullable = false)
    private String versionId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(name = "teacher_id", length = 64, nullable = false)
    private String teacherId;

    @Column(name = "course_title", length = 200, nullable = false)
    private String courseTitle;

    @Column(name = "subject", length = 64, nullable = false)
    private String subject;

    @Column(name = "status", length = 32, nullable = false)
    private String status;

    @Column(name = "total_estimated_seconds", nullable = false)
    private int totalEstimatedSeconds;

    @Lob
    @Column(name = "script_json", nullable = false, columnDefinition = "LONGTEXT")
    private String scriptJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public String getScriptId() {
        return scriptId;
    }

    public void setScriptId(String scriptId) {
        this.scriptId = scriptId;
    }

    public String getProjectId() {
        return projectId;
    }

    public void setProjectId(String projectId) {
        this.projectId = projectId;
    }

    public String getVersionId() {
        return versionId;
    }

    public void setVersionId(String versionId) {
        this.versionId = versionId;
    }

    public int getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(int versionNo) {
        this.versionNo = versionNo;
    }

    public String getTeacherId() {
        return teacherId;
    }

    public void setTeacherId(String teacherId) {
        this.teacherId = teacherId;
    }

    public String getCourseTitle() {
        return courseTitle;
    }

    public void setCourseTitle(String courseTitle) {
        this.courseTitle = courseTitle;
    }

    public String getSubject() {
        return subject;
    }

    public void setSubject(String subject) {
        this.subject = subject;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public int getTotalEstimatedSeconds() {
        return totalEstimatedSeconds;
    }

    public void setTotalEstimatedSeconds(int totalEstimatedSeconds) {
        this.totalEstimatedSeconds = totalEstimatedSeconds;
    }

    public String getScriptJson() {
        return scriptJson;
    }

    public void setScriptJson(String scriptJson) {
        this.scriptJson = scriptJson;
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
