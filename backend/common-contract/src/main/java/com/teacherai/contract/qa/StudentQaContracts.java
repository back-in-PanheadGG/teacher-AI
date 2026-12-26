package com.teacherai.contract.qa;

import java.time.Instant;
import java.util.List;

public final class StudentQaContracts {

    private StudentQaContracts() {
    }

    public enum QaMode {
        QUESTION,
        FOLLOW_UP,
        EXAMPLE,
        REPHRASE
    }

    public record QaCitationDTO(
            String sourceType,
            String chunkId,
            String materialId,
            String materialName,
            String sourceLocator,
            String blockId,
            String blockTitle,
            String snippet,
            double score) {
    }

    public record QaContextAnchorDTO(
            String publicationId,
            String projectId,
            String versionId,
            String scriptId,
            String blockId,
            String blockTitle,
            String knowledgePoint,
            int segmentIndex,
            int sentenceIndex,
            String spokenSnippet,
            String codeSnippet) {
    }

    public record QaAskRequest(
            String learningSessionId,
            String publicationId,
            QaMode mode,
            String question,
            String inputType,
            QaContextAnchorDTO anchor,
            Long expectedStateVersion) {
    }

    public record QaTurnDTO(
            String turnId,
            String conversationId,
            String learningSessionId,
            String studentId,
            String publicationId,
            String versionId,
            String blockId,
            String knowledgePoint,
            QaMode mode,
            String question,
            String inputType,
            String answer,
            List<QaCitationDTO> citations,
            boolean evidenceInsufficient,
            String evidenceNotice,
            Instant createdAt,
            String speechText,
            Long firstTokenLatencyMs,
            Long totalLatencyMs) {

        public QaTurnDTO {
            citations = citations == null ? List.of() : List.copyOf(citations);
        }

        public QaTurnDTO(String turnId,
                         String conversationId,
                         String learningSessionId,
                         String studentId,
                         String publicationId,
                         String versionId,
                         String blockId,
                         String knowledgePoint,
                         QaMode mode,
                         String question,
                         String inputType,
                         String answer,
                         List<QaCitationDTO> citations,
                         boolean evidenceInsufficient,
                         String evidenceNotice,
                         Instant createdAt) {
            this(turnId, conversationId, learningSessionId, studentId, publicationId, versionId, blockId,
                    knowledgePoint, mode, question, inputType, answer, citations, evidenceInsufficient,
                    evidenceNotice, createdAt, null, null, null);
        }
    }

    public record QaStreamEventDTO(
            String eventType,
            String turnId,
            String delta,
            QaTurnDTO turn,
            String message,
            Long firstTokenLatencyMs,
            Long totalLatencyMs) {

        public QaStreamEventDTO(String eventType, String turnId, String delta, QaTurnDTO turn, String message) {
            this(eventType, turnId, delta, turn, message, null, null);
        }
    }
}
