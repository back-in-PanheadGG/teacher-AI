package com.teacherai.contract.tts;

import java.util.List;

public interface TtsService {

    TtsCapabilityDTO getCapability();

    TtsSynthesisResult synthesize(TtsRequest request);

    List<String> preloadSegments(List<TtsRequest> requests);
}
