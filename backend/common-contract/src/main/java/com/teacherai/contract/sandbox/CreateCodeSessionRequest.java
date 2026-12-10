package com.teacherai.contract.sandbox;

public record CreateCodeSessionRequest(
        String versionId,
        String codeBlockId,
        String customCode,
        String language
) {}
