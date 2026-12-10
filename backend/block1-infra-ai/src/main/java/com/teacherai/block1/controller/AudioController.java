package com.teacherai.block1.controller;

import com.teacherai.block1.config.TraceIdHolder;
import com.teacherai.block1.service.AudioTranscribeService;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.model.TranscriptResultDTO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Block1 - 语音转写与 AI 网关", description = "上传语音片段并转写为纯文本")
@RestController
@RequestMapping("/api/audio")
public class AudioController {

    private final AudioTranscribeService audioTranscribeService;

    public AudioController(AudioTranscribeService audioTranscribeService) {
        this.audioTranscribeService = audioTranscribeService;
    }

    @Operation(summary = "上传音频片段（mp3/wav/webm）转写为纯文本")
    @PostMapping(value = "/transcribe", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<TranscriptResultDTO> transcribe(@RequestParam("audio") MultipartFile audio) {
        return ApiResponse.ok(audioTranscribeService.transcribeUploadedAudio(audio), TraceIdHolder.current());
    }
}
