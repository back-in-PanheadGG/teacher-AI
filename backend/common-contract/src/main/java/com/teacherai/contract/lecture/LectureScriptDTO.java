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
        Instant updatedAt) {

    public LectureScriptDTO {
        segments = segments == null ? List.of() : List.copyOf(segments);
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
            int estimatedDurationMs) {

        public LectureSegmentDTO {
            sentences = sentences == null ? List.of() : List.copyOf(sentences);
            citedChunkIds = citedChunkIds == null ? List.of() : List.copyOf(citedChunkIds);
            focusCodeLines = focusCodeLines == null ? List.of() : List.copyOf(focusCodeLines);
        }
    }

    public record LectureSentenceDTO(
            String sentenceId,
            int sentenceIndex,
            String text,
            int estimatedDurationMs) {
    }
}
