package com.teacherai.contract.tts;

public record TtsSynthesisResult(
        byte[] audioBytes,
        String contentType,
        String provider,
        String voice,
        double speed,
        int durationEstimateMs,
        String cacheKey,
        boolean cached
) {}
