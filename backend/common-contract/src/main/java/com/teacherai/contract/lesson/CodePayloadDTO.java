package com.teacherai.contract.lesson;

import java.util.List;

public record CodePayloadDTO(
        String language,
        String sourceCode,
        List<Integer> suggestedBreakpoints,
        List<CodeVariantDTO> variants,
        String runCommandHint
) {
    public CodePayloadDTO(String language, String sourceCode) {
        this(language, sourceCode, null, null, null);
    }
}
