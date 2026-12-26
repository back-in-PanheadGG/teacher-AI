package com.teacherai.contract.tts;

import java.util.List;

public record TtsCapabilityDTO(
        boolean configured,
        String provider,
        String defaultVoice,
        List<String> availableVoices,
        boolean browserFallbackSupported,
        String statusMessage,
        boolean available,
        boolean degraded,
        String degradedReason
) {
    public TtsCapabilityDTO(boolean configured,
                            String provider,
                            String defaultVoice,
                            List<String> availableVoices,
                            boolean browserFallbackSupported,
                            String statusMessage) {
        this(configured, provider, defaultVoice, availableVoices, browserFallbackSupported, statusMessage,
                configured, !configured, configured ? null : statusMessage);
    }
}
