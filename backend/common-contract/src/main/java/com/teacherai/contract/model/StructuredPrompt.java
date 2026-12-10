package com.teacherai.contract.model;

public record StructuredPrompt(
        String projectId,
        String scene,
        String systemPrompt,
        String userPrompt,
        String jsonSchemaHint,
        Double temperature,
        String model
) {
    public static StructuredPrompt of(String projectId, String scene, String systemPrompt, String userPrompt, String jsonSchemaHint) {
        return new StructuredPrompt(projectId, scene, systemPrompt, userPrompt, jsonSchemaHint, 0.2, null);
    }
}
