package com.teacherai.contract.knowledge;

import java.time.Instant;

public record MaterialSummaryDTO(
        String materialId,
        String projectId,
        String fileName,
        String fileType,
        String usageTag,
        MaterialStatus status,
        int chunkCount,
        String errorMsg,
        Instant createdAt
) {}
