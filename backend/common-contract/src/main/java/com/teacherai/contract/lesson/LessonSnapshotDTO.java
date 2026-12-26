package com.teacherai.contract.lesson;

import java.time.Instant;
import java.util.List;

/** 不可变课时版本完整快照 DTO（含内容块、术语表、质检结果与课时元数据）。 */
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
        List<QualityGateItemDTO> qualityGate,
        Integer durationMinutes,
        String targetAudience
) {
    public LessonSnapshotDTO(String versionId, String projectId, String lessonId, int versionNo,
                             String parentVersionId, String title, List<String> learningObjectives,
                             List<LessonBlockDTO> blocks, String previewUrl, String commitNote, Instant createdAt) {
        this(versionId, projectId, lessonId, versionNo, parentVersionId, title, learningObjectives,
                blocks, previewUrl, commitNote, createdAt, null, null, null, null);
    }

    public LessonSnapshotDTO(String versionId, String projectId, String lessonId, int versionNo,
                             String parentVersionId, String title, List<String> learningObjectives,
                             List<LessonBlockDTO> blocks, String previewUrl, String commitNote, Instant createdAt,
                             List<TermGlossDTO> glossary, List<QualityGateItemDTO> qualityGate) {
        this(versionId, projectId, lessonId, versionNo, parentVersionId, title, learningObjectives,
                blocks, previewUrl, commitNote, createdAt, glossary, qualityGate, null, null);
    }
}
