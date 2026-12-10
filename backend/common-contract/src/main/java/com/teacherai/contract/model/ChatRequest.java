package com.teacherai.contract.model;

import java.util.List;

public record ChatRequest(
        String projectId,
        String scene,
        String systemPrompt,
        List<ChatMessageInput> messages,
        Double temperature,
        Integer maxTokens,
        String model
) {
    public static ChatRequest of(String projectId, String scene, String systemPrompt, List<ChatMessageInput> messages) {
        return new ChatRequest(projectId, scene, systemPrompt, messages, 0.3, 2048, null);
    }
}
