package com.teacherai.contract.tts;

import java.util.Locale;

public record TtsRequest(String text, String voice, Double speed, String format) {

    public double normalizedSpeed() {
        if (speed == null || speed.isNaN()) {
            return 1.0;
        }
        return Math.max(0.5, Math.min(2.0, speed));
    }

    public String normalizedFormat() {
        return format == null || format.isBlank() ? "mp3" : format.strip().toLowerCase(Locale.ROOT);
    }

    public String normalizedVoice(String fallback) {
        return voice == null || voice.isBlank() ? fallback : voice.strip();
    }
}
