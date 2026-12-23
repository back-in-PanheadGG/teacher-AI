package com.teacherai.contract.tts;

import java.util.List;

public record TtsCapabilityDTO(
        boolean configured,
        String provider,
        String defaultVoice,
        List<String> availableVoices,
        boolean browserFallbackSupported,
        String statusMessage
) {}
