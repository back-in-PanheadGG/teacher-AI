package com.teacherai.contract.chat;

import java.util.List;

public record SessionMessagesResponse(
        String sessionId,
        SessionStatus status,
        IntentSnapshotDTO intent,
        List<ChatMessageDTO> messages
) {}
