package com.teacherai.contract.task;

import java.time.Instant;

public record TaskUpdateEventDTO(
        String taskId,
        String projectId,
        TaskType taskType,
        TaskStatus status,
        int progress,
        String message,
        Object payload,
        Instant timestamp
) {}
