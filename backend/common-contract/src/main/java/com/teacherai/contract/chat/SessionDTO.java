package com.teacherai.contract.chat;

import java.time.Instant;

public record SessionDTO(
        String sessionId,
        String projectId,
        SessionStatus status,
        IntentSnapshotDTO activeIntent,
        Instant createdAt,
        Instant updatedAt
) {}
