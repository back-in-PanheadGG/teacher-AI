package com.teacherai.block3.controller;

import com.teacherai.block3.service.ChatSessionService;
import com.teacherai.contract.chat.ChatReplyDTO;
import com.teacherai.contract.chat.GenerateLessonResponse;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.chat.SendMessageRequest;
import com.teacherai.contract.chat.SessionDTO;
import com.teacherai.contract.chat.SessionMessagesResponse;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 区块 3 真实 REST 入口（{@code teacherai.mock.block3-chat=false} 时启用）。
 */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class ChatOrchestrationController {

    private final ChatSessionService chatSessionService;
    private final ObjectMapper objectMapper;

    public ChatOrchestrationController(ChatSessionService chatSessionService, ObjectMapper objectMapper) {
        this.chatSessionService = chatSessionService;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/projects/{projectId}/sessions")
    public ApiResponse<SessionDTO> createSession(@PathVariable String projectId) {
        return ApiResponse.ok(chatSessionService.createSession(projectId));
    }

    @GetMapping("/sessions/{sessionId}/messages")
    public ApiResponse<SessionMessagesResponse> getMessages(@PathVariable String sessionId) {
        return ApiResponse.ok(chatSessionService.getMessages(sessionId));
    }

    @PostMapping("/sessions/{sessionId}/messages")
    public ApiResponse<ChatReplyDTO> sendMessage(@PathVariable String sessionId,
                                                 @RequestBody SendMessageRequest request) {
        return ApiResponse.ok(chatSessionService.sendMessage(sessionId, request));
    }

    @GetMapping("/sessions/{sessionId}/intent")
    public ApiResponse<IntentSnapshotDTO> getIntent(@PathVariable String sessionId) {
        return ApiResponse.ok(chatSessionService.getIntent(sessionId));
    }

    @PostMapping("/sessions/{sessionId}/generate")
    public ApiResponse<GenerateLessonResponse> generateLesson(
            @PathVariable String sessionId,
            @RequestBody(required = false) JsonNode body) {
        if (body != null && !body.isNull() && !body.isObject()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请求体必须是 JSON 对象");
        }
        IntentSnapshotDTO snapshotOverride = null;
        boolean needCodeDemoSpecified = false;
        if (body != null && body.has("snapshotOverride") && !body.get("snapshotOverride").isNull()) {
            JsonNode overrideNode = body.get("snapshotOverride");
            if (!overrideNode.isObject()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "snapshotOverride 必须是 JSON 对象");
            }
            try {
                // 契约 DTO 的 needCodeDemo 是基本类型 boolean；全局 ObjectMapper 默认会把
                // “字段缺失/null”判为反序列化错误。这里仅对 snapshotOverride 放宽缺省值，
                // 真实“缺失”与“明确 false”的语义由下面的 needCodeDemoSpecified 区分。
                snapshotOverride = objectMapper.readerFor(IntentSnapshotDTO.class)
                        .without(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                        .readValue(overrideNode);
            } catch (RuntimeException invalidOverride) {
                throw new BusinessException(
                        ErrorCode.BAD_REQUEST, "snapshotOverride 字段格式非法: " + invalidOverride.getMessage()
                );
            }
            needCodeDemoSpecified = overrideNode.has("needCodeDemo")
                    && !overrideNode.get("needCodeDemo").isNull();
        }
        return ApiResponse.ok(chatSessionService.startGeneration(
                sessionId, snapshotOverride, needCodeDemoSpecified
        ));
    }
}
