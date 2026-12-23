package com.teacherai.block8.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;

@Entity
@Table(name = "learn_mastery", uniqueConstraints = {
        @UniqueConstraint(name = "uk_learn_mastery_session_block", columnNames = {"session_id", "block_id"})
}, check = {
        @CheckConstraint(name = "ck_learn_mastery_score", constraint = "mastery_score between 0 and 100"),
        @CheckConstraint(name = "ck_learn_mastery_status",
                constraint = "status in ('NOT_STARTED', 'IN_PROGRESS', 'NEEDS_REVIEW', 'MASTERED')")
}, indexes = {
        @Index(name = "idx_learn_mastery_student_publication_version",
                columnList = "student_id, publication_id, version_id")
})
public class LearnMasteryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id", length = 64, nullable = false)
    private String sessionId;

    @Column(name = "student_id", length = 64, nullable = false)
    private String studentId;

    @Column(name = "publication_id", length = 64, nullable = false)
    private String publicationId;

    @Column(name = "version_id", length = 64, nullable = false)
    private String versionId;

    @Column(name = "block_id", length = 64, nullable = false)
    private String blockId;

    @Column(name = "knowledge_point", length = 200, nullable = false)
    private String knowledgePoint;

    @Column(name = "status", length = 32, nullable = false)
    private String status;

    @Column(name = "mastery_score", nullable = false)
    private int masteryScore;

    @Column(name = "interrupt_count", nullable = false)
    private int interruptCount;

    @Column(name = "supplement_count", nullable = false)
    private int supplementCount;

    @Column(name = "quiz_attempts", nullable = false)
    private int quizAttempts;

    @Column(name = "quiz_correct", nullable = false)
    private int quizCorrect;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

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

    public String getVersionId() {
        return versionId;
    }

    public void setVersionId(String versionId) {
        this.versionId = versionId;
    }

    public String getBlockId() {
        return blockId;
    }

    public void setBlockId(String blockId) {
        this.blockId = blockId;
    }

    public String getKnowledgePoint() {
        return knowledgePoint;
    }

    public void setKnowledgePoint(String knowledgePoint) {
        this.knowledgePoint = knowledgePoint;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public int getMasteryScore() {
        return masteryScore;
    }

    public void setMasteryScore(int masteryScore) {
        this.masteryScore = masteryScore;
    }

    public int getInterruptCount() {
        return interruptCount;
    }

    public void setInterruptCount(int interruptCount) {
        this.interruptCount = interruptCount;
    }

    public int getSupplementCount() {
        return supplementCount;
    }

    public void setSupplementCount(int supplementCount) {
        this.supplementCount = supplementCount;
    }

    public int getQuizAttempts() {
        return quizAttempts;
    }

    public void setQuizAttempts(int quizAttempts) {
        this.quizAttempts = quizAttempts;
    }

    public int getQuizCorrect() {
        return quizCorrect;
    }

    public void setQuizCorrect(int quizCorrect) {
        this.quizCorrect = quizCorrect;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
