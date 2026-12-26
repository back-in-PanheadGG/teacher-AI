package com.teacherai.block7.controller;

import com.teacherai.block7.service.StudentQaService;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.qa.StudentQaContracts.QaAskRequest;
import com.teacherai.contract.qa.StudentQaContracts.QaTurnDTO;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/student/qa")
@Tag(name = "07-学生实时打断与多轮答疑")
public class StudentQaController {
    private final StudentQaService service;

    public StudentQaController(StudentQaService service) {
        this.service = service;
    }

    @PostMapping("/ask")
    public ApiResponse<QaTurnDTO> ask(@RequestBody QaAskRequest request) {
        return ApiResponse.ok(service.ask(request));
    }

    @PostMapping(value = "/ask/stream",
            produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public SseEmitter askStream(@RequestBody QaAskRequest request) {
        return service.askStream(request);
    }

    @GetMapping("/sessions/{learningSessionId}/turns")
    public ApiResponse<List<QaTurnDTO>> listTurns(@PathVariable String learningSessionId,
                                                  @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.listMySessionTurns(learningSessionId, limit));
    }

    @GetMapping("/turns/{turnId}")
    public ApiResponse<QaTurnDTO> getTurn(@PathVariable String turnId) {
        return ApiResponse.ok(service.getMyTurn(turnId));
    }
}
