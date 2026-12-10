package com.teacherai.contract.lesson;

import java.time.Instant;
import java.util.List;

public record LessonSnapshotDTO(
        String versionId,
        String projectId,
        String lessonId,
        int versionNo,
        String parentVersionId,
        String title,
        List<String> learningObjectives,
        List<LessonBlockDTO> blocks,
        String previewUrl,
        String commitNote,
        Instant createdAt,
        List<TermGlossDTO> glossary,
        List<QualityGateItemDTO> qualityGate
) {
    public LessonSnapshotDTO(String versionId, String projectId, String lessonId, int versionNo,
                             String parentVersionId, String title, List<String> learningObjectives,
                             List<LessonBlockDTO> blocks, String previewUrl, String commitNote, Instant createdAt) {
        this(versionId, projectId, lessonId, versionNo, parentVersionId, title, learningObjectives,
                blocks, previewUrl, commitNote, createdAt, null, null);
    }
}
