package com.teacherai.contract.knowledge;

public record MaterialUploadResponse(
        String materialId,
        String taskId,
        MaterialStatus status
) {}
