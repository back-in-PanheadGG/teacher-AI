package com.teacherai.block6.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "lecture_publication", indexes = {
        @Index(name = "idx_lecture_publication_project", columnList = "project_id, updated_at"),
        @Index(name = "idx_lecture_publication_status", columnList = "status, published_at"),
        @Index(name = "idx_lecture_publication_version", columnList = "version_id, status")
})
public class LecturePublicationEntity {

    @Id
    @Column(name = "publication_id", length = 64)
    private String publicationId;

    @Column(name = "project_id", length = 64, nullable = false)
    private String projectId;

    @Column(name = "version_id", length = 64, nullable = false)
    private String versionId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(name = "course_title", length = 200, nullable = false)
    private String courseTitle;

    @Column(name = "subject", length = 64, nullable = false)
    private String subject;

    @Column(name = "teacher_id", length = 64, nullable = false)
    private String teacherId;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "status", length = 32, nullable = false)
    private String status;

    @Column(name = "active_script_id", length = 64)
    private String activeScriptId;

    @Column(name = "allow_code_sandbox", nullable = false)
    private boolean allowCodeSandbox;

    @Column(name = "segment_count", nullable = false)
    private int segmentCount;

    @Column(name = "estimated_minutes", nullable = false)
    private int estimatedMinutes;

    @Column(name = "published_at")
    private Instant publishedAt;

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

    public String getPublicationId() {
        return publicationId;
    }

    public void setPublicationId(String publicationId) {
        this.publicationId = publicationId;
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

    public String getTeacherId() {
        return teacherId;
    }

    public void setTeacherId(String teacherId) {
        this.teacherId = teacherId;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getActiveScriptId() {
        return activeScriptId;
    }

    public void setActiveScriptId(String activeScriptId) {
        this.activeScriptId = activeScriptId;
    }

    public boolean isAllowCodeSandbox() {
        return allowCodeSandbox;
    }

    public void setAllowCodeSandbox(boolean allowCodeSandbox) {
        this.allowCodeSandbox = allowCodeSandbox;
    }

    public int getSegmentCount() {
        return segmentCount;
    }

    public void setSegmentCount(int segmentCount) {
        this.segmentCount = segmentCount;
    }

    public int getEstimatedMinutes() {
        return estimatedMinutes;
    }

    public void setEstimatedMinutes(int estimatedMinutes) {
        this.estimatedMinutes = estimatedMinutes;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public void setPublishedAt(Instant publishedAt) {
        this.publishedAt = publishedAt;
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
