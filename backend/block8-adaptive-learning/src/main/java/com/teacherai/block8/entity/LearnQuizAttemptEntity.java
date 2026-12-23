package com.teacherai.block8.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "learn_quiz_attempt", indexes = {
        @Index(name = "idx_learn_quiz_attempt_session_block_created_at",
                columnList = "session_id, block_id, created_at"),
        @Index(name = "idx_learn_quiz_attempt_student_publication_created_at",
                columnList = "student_id, publication_id, created_at")
})
public class LearnQuizAttemptEntity {

    @Id
    @Column(name = "attempt_id", length = 64)
    private String attemptId;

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

    @Column(name = "quiz_id", length = 64, nullable = false)
    private String quizId;

    @Column(name = "selected_key", length = 32, nullable = false)
    private String selectedKey;

    @Column(name = "correct_key", length = 32, nullable = false)
    private String correctKey;

    @Column(name = "correct", nullable = false)
    private boolean correct;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public String getAttemptId() {
        return attemptId;
    }

    public void setAttemptId(String attemptId) {
        this.attemptId = attemptId;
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

    public String getQuizId() {
        return quizId;
    }

    public void setQuizId(String quizId) {
        this.quizId = quizId;
    }

    public String getSelectedKey() {
        return selectedKey;
    }

    public void setSelectedKey(String selectedKey) {
        this.selectedKey = selectedKey;
    }

    public String getCorrectKey() {
        return correctKey;
    }

    public void setCorrectKey(String correctKey) {
        this.correctKey = correctKey;
    }

    public boolean isCorrect() {
        return correct;
    }

    public void setCorrect(boolean correct) {
        this.correct = correct;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
