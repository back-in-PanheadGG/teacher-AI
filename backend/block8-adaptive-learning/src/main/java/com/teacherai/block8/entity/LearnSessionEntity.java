package com.teacherai.block8.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "learn_session", indexes = {
        @Index(name = "idx_learn_session_student_publication_updated_at",
                columnList = "student_id, publication_id, updated_at"),
        @Index(name = "idx_learn_session_student_updated_at",
                columnList = "student_id, updated_at")
})
public class LearnSessionEntity {

    @Id
    @Column(name = "session_id", length = 64)
    private String sessionId;

    @Column(name = "student_id", length = 64, nullable = false)
    private String studentId;

    @Column(name = "publication_id", length = 64, nullable = false)
    private String publicationId;

    @Column(name = "project_id", length = 64, nullable = false)
    private String projectId;

    @Column(name = "version_id", length = 64, nullable = false)
    private String versionId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(name = "script_id", length = 64, nullable = false)
    private String scriptId;

    @Column(name = "course_title", length = 200, nullable = false)
    private String courseTitle;

    @Column(name = "state", length = 32, nullable = false)
    private String state;

    // The learning service checks and advances this version when applying a transition.
    @Column(name = "state_version", nullable = false)
    private long stateVersion;

    @Lob
    @Column(name = "current_bookmark_json", nullable = false, columnDefinition = "LONGTEXT")
    private String currentBookmarkJson;

    @Lob
    @Column(name = "resume_anchor_json", columnDefinition = "LONGTEXT")
    private String resumeAnchorJson;

    @Column(name = "supplement_round", nullable = false)
    private int supplementRound;

    @Column(name = "max_supplement_rounds", nullable = false)
    private int maxSupplementRounds;

    @Column(name = "last_assessment_level", length = 32)
    private String lastAssessmentLevel;

    @Column(name = "last_assessment_reason", length = 500)
    private String lastAssessmentReason;

    @Column(name = "resume_bridge_text", length = 1000)
    private String resumeBridgeText;

    @Lob
    @Column(name = "active_supplement_json", columnDefinition = "LONGTEXT")
    private String activeSupplementJson;

    @Lob
    @Column(name = "completed_segment_ids_json", nullable = false, columnDefinition = "LONGTEXT")
    private String completedSegmentIdsJson;

    @Column(name = "total_segments", nullable = false)
    private int totalSegments;

    @Column(name = "progress_percent", nullable = false)
    private int progressPercent;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getStudentId() {
        return studentId;
    }

    public void setStudentId(String studentId) {
        this.studentId = studentId;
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

    public String getScriptId() {
        return scriptId;
    }

    public void setScriptId(String scriptId) {
        this.scriptId = scriptId;
    }

    public String getCourseTitle() {
        return courseTitle;
    }

    public void setCourseTitle(String courseTitle) {
        this.courseTitle = courseTitle;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public long getStateVersion() {
        return stateVersion;
    }

    public void setStateVersion(long stateVersion) {
        this.stateVersion = stateVersion;
    }

    public String getCurrentBookmarkJson() {
        return currentBookmarkJson;
    }

    public void setCurrentBookmarkJson(String currentBookmarkJson) {
        this.currentBookmarkJson = currentBookmarkJson;
    }

    public String getResumeAnchorJson() {
        return resumeAnchorJson;
    }

    public void setResumeAnchorJson(String resumeAnchorJson) {
        this.resumeAnchorJson = resumeAnchorJson;
    }

    public int getSupplementRound() {
        return supplementRound;
    }

    public void setSupplementRound(int supplementRound) {
        this.supplementRound = supplementRound;
    }

    public int getMaxSupplementRounds() {
        return maxSupplementRounds;
    }

    public void setMaxSupplementRounds(int maxSupplementRounds) {
        this.maxSupplementRounds = maxSupplementRounds;
    }

    public String getLastAssessmentLevel() {
        return lastAssessmentLevel;
    }

    public void setLastAssessmentLevel(String lastAssessmentLevel) {
        this.lastAssessmentLevel = lastAssessmentLevel;
    }

    public String getLastAssessmentReason() {
        return lastAssessmentReason;
    }

    public void setLastAssessmentReason(String lastAssessmentReason) {
        this.lastAssessmentReason = lastAssessmentReason;
    }

    public String getResumeBridgeText() {
        return resumeBridgeText;
    }

    public void setResumeBridgeText(String resumeBridgeText) {
        this.resumeBridgeText = resumeBridgeText;
    }

    public String getActiveSupplementJson() {
        return activeSupplementJson;
    }

    public void setActiveSupplementJson(String activeSupplementJson) {
        this.activeSupplementJson = activeSupplementJson;
    }

    public String getCompletedSegmentIdsJson() {
        return completedSegmentIdsJson;
    }

    public void setCompletedSegmentIdsJson(String completedSegmentIdsJson) {
        this.completedSegmentIdsJson = completedSegmentIdsJson;
    }

    public int getTotalSegments() {
        return totalSegments;
    }

    public void setTotalSegments(int totalSegments) {
        this.totalSegments = totalSegments;
    }

    public int getProgressPercent() {
        return progressPercent;
    }

    public void setProgressPercent(int progressPercent) {
        this.progressPercent = progressPercent;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
