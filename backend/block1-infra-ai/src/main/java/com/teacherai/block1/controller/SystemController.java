package com.teacherai.block1.controller;

import com.teacherai.block1.config.AiProperties;
import com.teacherai.block1.config.TeacherContext;
import com.teacherai.block1.config.TraceIdHolder;
import com.teacherai.block1.repository.entity.SysModelLogEntity;
import com.teacherai.block1.service.ModelLogService;
import com.teacherai.block1.service.SseHub;
import com.teacherai.contract.common.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Tag(name = "Block1 - 系统状态与模型审计", description = "查看当前 Mock 开关状态、SSE 连接数与模型调用日志")
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private final AiProperties aiProperties;
    private final SseHub sseHub;
    private final ModelLogService modelLogService;
    private final Environment environment;

    public SystemController(AiProperties aiProperties,
                            SseHub sseHub,
                            ModelLogService modelLogService,
                            Environment environment) {
        this.aiProperties = aiProperties;
        this.sseHub = sseHub;
        this.modelLogService = modelLogService;
        this.environment = environment;
    }

    @Operation(summary = "查询当前系统运行模式、Mock 开关与活跃 SSE 连接数")
    @GetMapping("/info")
    public ApiResponse<Map<String, Object>> systemInfo() {
        Map<String, Object> mockFlags = new LinkedHashMap<>();
        mockFlags.put("appAiMock", aiProperties.isMock());
        mockFlags.put("block2Rag", environment.getProperty("teacherai.mock.block2-rag", Boolean.class, true));
        mockFlags.put("block3Chat", environment.getProperty("teacherai.mock.block3-chat", Boolean.class, true));
        mockFlags.put("block4Lesson", environment.getProperty("teacherai.mock.block4-lesson", Boolean.class, true));
        mockFlags.put("block4Code", environment.getProperty("teacherai.mock.block4-code", Boolean.class, true));
        mockFlags.put("block5Runtime", environment.getProperty("teacherai.mock.block5-runtime", Boolean.class, true));

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("currentTeacherId", TeacherContext.getTeacherId());
        info.put("activeSseConnections", sseHub.getActiveConnectionCount());
        info.put("chatModel", aiProperties.isMock() ? "mock-llm-v1" : aiProperties.getChatModel());
        info.put("mockFlags", mockFlags);
        return ApiResponse.ok(info, TraceIdHolder.current());
    }

    @Operation(summary = "查询近期大模型与语音转写调用审计日志")
    @GetMapping("/model-logs")
    public ApiResponse<List<SysModelLogEntity>> listModelLogs(@RequestParam(required = false) String projectId) {
        return ApiResponse.ok(modelLogService.listRecentLogs(projectId), TraceIdHolder.current());
    }
}
