package com.teacherai.contract.learning;

import java.time.Instant;
import java.util.List;

public final class LearningContracts {

    private LearningContracts() {
    }

    public enum LearningState {
        IDLE,
        PLAYING,
        PAUSED,
        ANSWERING,
        ASSESSING,
        SUPPLEMENTING,
        RESUMING,
        COMPLETED;

        public boolean canTransitionTo(LearningState target) {
            return switch (this) {
                case IDLE -> target == PLAYING || target == PAUSED;
                case PLAYING -> target == PAUSED || target == ANSWERING || target == COMPLETED || target == PLAYING;
                case PAUSED -> target == PLAYING || target == ANSWERING || target == RESUMING || target == PAUSED
                        || target == COMPLETED;
                case ANSWERING -> target == ASSESSING || target == PAUSED || target == RESUMING || target == ANSWERING;
                case ASSESSING -> target == RESUMING || target == SUPPLEMENTING || target == ANSWERING || target == PAUSED;
                case SUPPLEMENTING -> target == ASSESSING || target == ANSWERING || target == RESUMING
                        || target == SUPPLEMENTING || target == PAUSED;
                case RESUMING, COMPLETED -> target == PLAYING || target == PAUSED || target == ANSWERING;
            };
        }
    }

    public enum UnderstandingLevel {
        UNDERSTOOD,
        PARTIAL,
        NOT_UNDERSTOOD
    }

    public enum SupplementStrategy {
        NONE,
        EXAMPLE_AND_SIMPLIFY,
        PREREQUISITE_AND_QUIZ,
        RE_EXPLAIN_SEGMENT,
        FORCE_CONTINUE_GUARD
    }

    public enum MasteryStatus {
        NOT_STARTED,
        IN_PROGRESS,
        NEEDS_REVIEW,
        MASTERED
    }

    public record PlaybackBookmarkDTO(
            String versionId,
            String scriptId,
            String blockId,
            String knowledgePoint,
            int segmentIndex,
            int sentenceIndex,
            int offsetMs,
            double playbackRate) {
    }

    public record MiniQuizOptionDTO(
            String key,
            String text) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record MiniQuizDTO(
            String quizId,
            String knowledgePoint,
            String question,
            List<MiniQuizOptionDTO> options,
            String correctKey,
            String explanation) {

        public MiniQuizDTO {
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    public record SupplementPayloadDTO(
            String supplementId,
            int round,
            int maxRounds,
            SupplementStrategy strategy,
            String knowledgePoint,
            String title,
            String explanationMarkdown,
            String concreteExample,
            String prerequisiteNote,
            MiniQuizDTO miniQuiz,
            boolean guardReached) {
    }

    public record KnowledgeMasteryDTO(
            String blockId,
            String knowledgePoint,
            MasteryStatus status,
            int masteryScore,
            int interruptCount,
            int supplementCount,
            int quizAttempts,
            int quizCorrect,
            Instant updatedAt) {
    }

    public record LearningSessionDTO(
            String sessionId,
            String studentId,
            String publicationId,
            String projectId,
            String versionId,
            int versionNo,
            String scriptId,
            String courseTitle,
            LearningState state,
            long stateVersion,
            PlaybackBookmarkDTO currentBookmark,
            PlaybackBookmarkDTO resumeAnchor,
            int supplementRound,
            int maxSupplementRounds,
            String lastAssessmentLevel,
            String lastAssessmentReason,
            String resumeBridgeText,
            SupplementPayloadDTO activeSupplement,
            List<String> completedSegmentIds,
            int totalSegments,
            int progressPercent,
            List<KnowledgeMasteryDTO> masteryList,
            Instant startedAt,
            Instant updatedAt) {

        public LearningSessionDTO {
            completedSegmentIds = completedSegmentIds == null ? List.of() : List.copyOf(completedSegmentIds);
            masteryList = masteryList == null ? List.of() : List.copyOf(masteryList);
        }
    }
}
