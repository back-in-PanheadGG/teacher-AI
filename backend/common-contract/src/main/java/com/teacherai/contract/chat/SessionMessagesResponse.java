package com.teacherai.contract.chat;

import java.util.List;

/** 备课会话历史消息与状态查询响应。 */
public record SessionMessagesResponse(
        String sessionId,
        SessionStatus status,
        IntentSnapshotDTO intent,
        List<ChatMessageDTO> messages,
        String activeTaskId
) {
    public SessionMessagesResponse(String sessionId, SessionStatus status, IntentSnapshotDTO intent,
                                   List<ChatMessageDTO> messages) {
        this(sessionId, status, intent, messages, null);
    }
}
