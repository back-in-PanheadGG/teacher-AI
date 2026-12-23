package com.teacherai.block1.system;

import com.teacherai.block1.ai.AiProperties;
import com.teacherai.block1.ai.ModelLogDTO;
import com.teacherai.block1.ai.ModelLogService;
import com.teacherai.block1.task.SseHub;
import com.teacherai.block1.web.TeacherContext;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.tts.TtsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 区块 1 系统观测 REST 控制器：暴露运行模式、Mock 开关状态与模型调用审计日志。 */
@Tag(name = "Block1 - 系统状态与模型审计", description = "查看当前 Mock 开关状态、SSE 连接数与模型调用日志")
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private final AiProperties aiProperties;
    private final MockFlagsProperties mockFlagsProperties;
    private final SseHub sseHub;
    private final ModelLogService modelLogService;
    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final ObjectProvider<TtsService> ttsServices;

    public SystemController(AiProperties aiProperties,
                            MockFlagsProperties mockFlagsProperties,
                            SseHub sseHub,
                            ModelLogService modelLogService,
                            ProjectOwnershipChecker projectOwnershipChecker,
                            ObjectProvider<TtsService> ttsServices) {
        this.ttsServices = ttsServices;
        this.aiProperties = aiProperties;
        this.mockFlagsProperties = mockFlagsProperties;
        this.sseHub = sseHub;
        this.modelLogService = modelLogService;
        this.projectOwnershipChecker = projectOwnershipChecker;
    }

    @Operation(summary = "查询当前系统运行模式、Mock 开关与活跃 SSE 连接数")
    @GetMapping("/info")
    public ApiResponse<SystemInfoDTO> systemInfo() {
        SystemInfoDTO.MockFlagsDTO mockFlags = new SystemInfoDTO.MockFlagsDTO(
                aiProperties.isMock(),
                mockFlagsProperties.isBlock2Rag(),
                mockFlagsProperties.isBlock3Chat(),
                mockFlagsProperties.isBlock4Lesson(),
                mockFlagsProperties.isBlock4Code(),
                mockFlagsProperties.isBlock5Runtime()
        );
        TtsService tts = ttsServices.getIfAvailable();
        SystemInfoDTO info = new SystemInfoDTO(
                TeacherContext.getTeacherId(),
                sseHub.getActiveConnectionCount(),
                aiProperties.isMock() ? "mock-llm-v1" : aiProperties.getChatModel(),
                mockFlags,
                tts == null ? null : tts.getCapability()
        );
        return ApiResponse.ok(info);
    }

    @Operation(summary = "查询近期大模型与语音转写调用审计日志")
    @GetMapping("/model-logs")
    public ApiResponse<List<ModelLogDTO>> listModelLogs(@RequestParam(required = false) String projectId) {
        if (projectId != null && !projectId.isBlank()) {
            projectOwnershipChecker.requireOwnedProject(projectId);
        }
        return ApiResponse.ok(modelLogService.listRecentLogs(projectId));
    }
}
