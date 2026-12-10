package com.teacherai.contract.lesson;

import java.util.List;

public record CodeVariantDTO(
        String variantId,
        String label,
        String changedSummary,
        String sourceCode,
        List<Integer> modifiedLines,
        String expectedDiffNote
) {
    public CodeVariantDTO {
        modifiedLines = modifiedLines == null ? null : List.copyOf(modifiedLines);
    }
}
