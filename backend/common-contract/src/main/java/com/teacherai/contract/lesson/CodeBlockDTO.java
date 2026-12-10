package com.teacherai.contract.lesson;

public record CodeBlockDTO(
        String versionId,
        String blockId,
        String title,
        String language,
        String sourceCode
) {}
