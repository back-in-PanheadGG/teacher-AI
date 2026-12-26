package com.teacherai.contract.lecture;

import java.time.Instant;
import java.util.List;

public record LectureScriptDTO(
        String scriptId,
        String projectId,
        String versionId,
        int versionNo,
        String courseTitle,
        String subject,
        String status,
        int totalEstimatedSeconds,
        List<LectureSegmentDTO> segments,
        Instant createdAt,
        Instant updatedAt,
        Integer targetDurationMinutes,
        TimeAllocationDTO timeAllocation,
        String sourceScriptId) {

    public LectureScriptDTO {
        segments = segments == null ? List.of() : List.copyOf(segments);
    }

    public LectureScriptDTO(String scriptId,
                            String projectId,
                            String versionId,
                            int versionNo,
                            String courseTitle,
                            String subject,
                            String status,
                            int totalEstimatedSeconds,
                            List<LectureSegmentDTO> segments,
                            Instant createdAt,
                            Instant updatedAt) {
        this(scriptId, projectId, versionId, versionNo, courseTitle, subject, status,
                totalEstimatedSeconds, segments, createdAt, updatedAt, null, null, null);
    }

    public LectureScriptDTO(String scriptId,
                            String projectId,
                            String versionId,
                            int versionNo,
                            String courseTitle,
                            String subject,
                            String status,
                            int totalEstimatedSeconds,
                            List<LectureSegmentDTO> segments,
                            Instant createdAt,
                            Instant updatedAt,
                            Integer targetDurationMinutes,
                            TimeAllocationDTO timeAllocation) {
        this(scriptId, projectId, versionId, versionNo, courseTitle, subject, status,
                totalEstimatedSeconds, segments, createdAt, updatedAt, targetDurationMinutes, timeAllocation, null);
    }

    public record TimeAllocationDTO(
            int totalMinutes,
            int narrationMinutes,
            int interactionMinutes,
            int practiceMinutes,
            int selfStudyMinutes,
            String summary,
            int actualNarrationSeconds,
            int actualNarrationMinutes,
            boolean overtime,
            int overtimeMinutes,
            String adjustmentAdvice) {

        public TimeAllocationDTO(int totalMinutes,
                                 int narrationMinutes,
                                 int interactionMinutes,
                                 int practiceMinutes,
                                 int selfStudyMinutes,
                                 String summary) {
            this(totalMinutes, narrationMinutes, interactionMinutes, practiceMinutes, selfStudyMinutes, summary,
                    narrationMinutes * 60, narrationMinutes, false, 0, null);
        }
    }

    public enum SegmentRole {
        OPENING,
        EXPLANATION,
        EXAMPLE,
        TRANSITION,
        INTERACTIVE_QUESTION,
        SUMMARY
    }

    public record LectureSegmentDTO(
            String segmentId,
            int orderIndex,
            String blockId,
            String blockType,
            String knowledgePoint,
            SegmentRole role,
            String title,
            String spokenText,
            List<LectureSentenceDTO> sentences,
            List<String> citedChunkIds,
            String interactivePrompt,
            List<Integer> focusCodeLines,
            int estimatedDurationMs,
            String speechText,
            int activityDurationSeconds) {

        public LectureSegmentDTO {
            sentences = sentences == null ? List.of() : List.copyOf(sentences);
            citedChunkIds = citedChunkIds == null ? List.of() : List.copyOf(citedChunkIds);
            focusCodeLines = focusCodeLines == null ? List.of() : List.copyOf(focusCodeLines);
        }

        public LectureSegmentDTO(String segmentId,
                                 int orderIndex,
                                 String blockId,
                                 String blockType,
                                 String knowledgePoint,
                                 SegmentRole role,
                                 String title,
                                 String spokenText,
                                 List<LectureSentenceDTO> sentences,
                                 List<String> citedChunkIds,
                                 String interactivePrompt,
                                 List<Integer> focusCodeLines,
                                 int estimatedDurationMs) {
            this(segmentId, orderIndex, blockId, blockType, knowledgePoint, role, title, spokenText,
                    sentences, citedChunkIds, interactivePrompt, focusCodeLines, estimatedDurationMs, null, 0);
        }
    }

    public record LectureSentenceDTO(
            String sentenceId,
            int sentenceIndex,
            String text,
            int estimatedDurationMs,
            String speechText) {

        public LectureSentenceDTO(String sentenceId, int sentenceIndex, String text, int estimatedDurationMs) {
            this(sentenceId, sentenceIndex, text, estimatedDurationMs, null);
        }
    }
}
