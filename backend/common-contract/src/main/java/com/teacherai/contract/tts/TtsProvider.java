package com.teacherai.contract.tts;

public interface TtsProvider {

    String providerId();

    boolean isConfigured();

    TtsCapabilityDTO capability();

    TtsSynthesisResult synthesize(TtsRequest request);
}
