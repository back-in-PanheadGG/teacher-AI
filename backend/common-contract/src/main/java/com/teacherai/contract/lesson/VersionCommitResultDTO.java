package com.teacherai.contract.lesson;

import java.time.Instant;

public record VersionCommitResultDTO(
        String versionId,
        String lessonId,
        int versionNo,
        String parentVersionId,
        String previewUrl,
        String commitNote,
        Instant createdAt
) {}
