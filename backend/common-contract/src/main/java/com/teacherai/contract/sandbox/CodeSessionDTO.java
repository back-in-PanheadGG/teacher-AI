package com.teacherai.contract.sandbox;

import java.util.List;

public record CodeSessionDTO(
        String sessionId,
        String versionId,
        String codeBlockId,
        String language,
        String sourceCode,
        List<String> capabilities,
        String status
) {}
