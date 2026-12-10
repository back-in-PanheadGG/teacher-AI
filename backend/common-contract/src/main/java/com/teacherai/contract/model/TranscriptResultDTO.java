package com.teacherai.contract.model;

import java.util.List;

public record TranscriptResultDTO(
        String text,
        double durationSec,
        String language,
        List<TranscriptSegmentDTO> segments
) {}
