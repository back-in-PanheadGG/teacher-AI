package com.teacherai.block7.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "qa_turn", indexes = {
        @Index(name = "idx_qa_turn_student_session_time", columnList = "student_id, learning_session_id, created_at"),
        @Index(name = "idx_qa_turn_conversation_time", columnList = "conversation_id, created_at")
})
public class QaTurnEntity {

    @Id
    @Column(name = "turn_id", length = 64)
    private String turnId;

    @Column(name = "conversation_id", length = 64, nullable = false)
    private String conversationId;

    @Column(name = "learning_session_id", length = 64, nullable = false)
    private String learningSessionId;

    @Column(name = "student_id", length = 64, nullable = false)
    private String studentId;

    @Column(name = "publication_id", length = 64, nullable = false)
    private String publicationId;

    @Column(name = "version_id", length = 64, nullable = false)
    private String versionId;

    @Column(name = "block_id", length = 64)
    private String blockId;

    @Column(name = "knowledge_point", length = 200)
    private String knowledgePoint;

    @Column(name = "mode", length = 32, nullable = false)
    private String mode;

    @Column(name = "question", nullable = false, columnDefinition = "TEXT")
    private String question;

    @Column(name = "input_type", length = 32, nullable = false)
    private String inputType;

    @Lob
    @Column(name = "answer", nullable = false, columnDefinition = "LONGTEXT")
    private String answer;

    @Lob
    @Column(name = "citations_json", nullable = false, columnDefinition = "LONGTEXT")
    private String citationsJson;

    @Column(name = "evidence_insufficient", nullable = false)
    private boolean evidenceInsufficient;

    @Column(name = "evidence_notice", length = 500)
    private String evidenceNotice;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public String getTurnId() {
        return turnId;
    }

    public void setTurnId(String turnId) {
        this.turnId = turnId;
    }

    public String getConversationId() {
        return conversationId;
    }

    public void setConversationId(String conversationId) {
        this.conversationId = conversationId;
    }

    public String getLearningSessionId() {
        return learningSessionId;
    }

    public void setLearningSessionId(String learningSessionId) {
        this.learningSessionId = learningSessionId;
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

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getInputType() {
        return inputType;
    }

    public void setInputType(String inputType) {
        this.inputType = inputType;
    }

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public String getCitationsJson() {
        return citationsJson;
    }

    public void setCitationsJson(String citationsJson) {
        this.citationsJson = citationsJson;
    }

    public boolean isEvidenceInsufficient() {
        return evidenceInsufficient;
    }

    public void setEvidenceInsufficient(boolean evidenceInsufficient) {
        this.evidenceInsufficient = evidenceInsufficient;
    }

    public String getEvidenceNotice() {
        return evidenceNotice;
    }

    public void setEvidenceNotice(String evidenceNotice) {
        this.evidenceNotice = evidenceNotice;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
