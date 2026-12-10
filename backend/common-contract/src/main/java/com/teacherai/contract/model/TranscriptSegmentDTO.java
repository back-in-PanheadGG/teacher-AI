package com.teacherai.contract.model;

public record TranscriptSegmentDTO(
        double startSec,
        double endSec,
        String text
) {}
