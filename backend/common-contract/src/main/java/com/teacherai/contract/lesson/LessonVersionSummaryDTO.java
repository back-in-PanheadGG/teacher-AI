package com.teacherai.contract.lesson;

import java.time.Instant;

public record LessonVersionSummaryDTO(
        String versionId,
        String projectId,
        String lessonId,
        int versionNo,
        String parentVersionId,
        String title,
        String commitNote,
        String previewUrl,
        Instant createdAt
) {}
