package com.teacherai.contract.task;

import java.time.Instant;

public record AsyncTaskDTO(
        String taskId,
        String projectId,
        TaskType taskType,
        TaskStatus status,
        int progress,
        String message,
        Object payload,
        Instant createdAt,
        Instant updatedAt
) {}
