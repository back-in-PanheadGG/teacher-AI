package com.teacherai.block8.controller;

import com.teacherai.block8.service.AdaptiveLearningService;
import com.teacherai.block8.service.AdaptiveLearningService.*;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.learning.LearningContracts.KnowledgeMasteryDTO;
import com.teacherai.contract.learning.LearningContracts.LearningSessionDTO;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/learning/sessions")
@Tag(name = "08-自适应学习状态机与进度续接")
public class AdaptiveLearningController {
    private final AdaptiveLearningService service;

    public AdaptiveLearningController(AdaptiveLearningService service) {
        this.service = service;
    }

    @PostMapping({"", "/"})
    public ApiResponse<LearningSessionDTO> startOrResume(@RequestBody StartSessionRequest request) {
        return ApiResponse.ok(service.startOrResume(request));
    }

    @GetMapping({"", "/"})
    public ApiResponse<List<LearningSessionDTO>> list(@RequestParam(value = "publicationId", required = false) String publicationId) {
        return ApiResponse.ok(service.list(publicationId));
    }

    @GetMapping("/{sessionId}")
    public ApiResponse<LearningSessionDTO> get(@PathVariable("sessionId") String id) {
        return ApiResponse.ok(service.get(id));
    }

    @PostMapping("/{sessionId}/playback")
    public ApiResponse<LearningSessionDTO> playback(@PathVariable("sessionId") String id,
            @RequestBody PlaybackActionRequest request) {
        return ApiResponse.ok(service.playback(id, request));
    }

    @PostMapping("/{sessionId}/interrupt")
    public ApiResponse<LearningSessionDTO> interrupt(@PathVariable("sessionId") String id,
            @RequestBody InterruptRequest request) {
        return ApiResponse.ok(service.interrupt(id, request));
    }

    @PostMapping("/{sessionId}/assess")
    public ApiResponse<LearningSessionDTO> assess(@PathVariable("sessionId") String id,
            @RequestBody AssessRequest request) {
        return ApiResponse.ok(service.assess(id, request));
    }

    @PostMapping("/{sessionId}/quiz-submit")
    public ApiResponse<QuizSubmitResponse> submitQuiz(@PathVariable("sessionId") String id,
            @RequestBody QuizSubmitRequest request) {
        return ApiResponse.ok(service.submitQuiz(id, request));
    }

    @PostMapping("/{sessionId}/resume")
    public ApiResponse<LearningSessionDTO> resume(@PathVariable("sessionId") String id,
            @RequestBody ResumeRequest request) {
        return ApiResponse.ok(service.resume(id, request));
    }

    @GetMapping("/{sessionId}/mastery")
    public ApiResponse<List<KnowledgeMasteryDTO>> mastery(@PathVariable("sessionId") String id) {
        return ApiResponse.ok(service.mastery(id));
    }
}
