package com.teacherai.contract.model;

public record FrameSummaryDTO(
        String timestampLabel,
        String summary,
        String ocrText
) {}
