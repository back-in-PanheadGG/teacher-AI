package com.teacherai.contract.lecture;

import java.time.Instant;

public record CoursePublicationDTO(
        String publicationId,
        String projectId,
        String versionId,
        int versionNo,
        String courseTitle,
        String subject,
        String teacherId,
        String description,
        PublicationStatus status,
        String activeScriptId,
        boolean allowCodeSandbox,
        int segmentCount,
        int estimatedMinutes,
        String fanyaEmbedPath,
        Instant publishedAt,
        Instant updatedAt) {

    public enum PublicationStatus {
        DRAFT,
        PUBLISHED,
        ARCHIVED
    }
}
