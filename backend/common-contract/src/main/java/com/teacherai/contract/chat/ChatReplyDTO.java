package com.teacherai.contract.chat;

import java.util.List;

public record ChatReplyDTO(
        String replyText,
        IntentSnapshotDTO intent,
        List<String> missingFields,
        boolean canGenerate,
        SessionStatus sessionStatus
) {}
