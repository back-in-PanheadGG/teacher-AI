package com.teacherai.contract.chat;

import java.time.Instant;

public record ChatMessageDTO(
        Long msgId,
        String sessionId,
        String role,
        String content,
        InputType inputType,
        Instant createdAt
) {}
