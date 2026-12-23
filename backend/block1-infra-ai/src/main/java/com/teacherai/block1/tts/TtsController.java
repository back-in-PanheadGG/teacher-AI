package com.teacherai.block1.tts;

import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.tts.TtsCapabilityDTO;
import com.teacherai.contract.tts.TtsRequest;
import com.teacherai.contract.tts.TtsService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/tts")
@Tag(name = "01-TTS 语音合成")
public class TtsController {
    private final TtsService service;

    public TtsController(TtsService service) {
        this.service = service;
    }

    @GetMapping("/status")
    public ApiResponse<TtsCapabilityDTO> status() {
        return ApiResponse.ok(service.getCapability());
    }

    @PostMapping("/synthesize")
    public ResponseEntity<byte[]> synthesize(@RequestBody TtsRequest request) {
        var result = service.synthesize(request);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(result.contentType()))
                .header("X-TTS-Provider", result.provider())
                .header("X-TTS-Cache", result.cached() ? "HIT" : "MISS")
                .header("X-TTS-Duration-Ms", Integer.toString(result.durationEstimateMs()))
                .body(result.audioBytes());
    }

    @PostMapping("/preload")
    public ApiResponse<Map<String, Object>> preload(@RequestBody List<TtsRequest> requests) {
        var keys = service.preloadSegments(requests);
        return ApiResponse.ok(Map.of("configured", service.getCapability().configured(),
                "preloadedKeys", keys, "count", keys.size()));
    }
}
