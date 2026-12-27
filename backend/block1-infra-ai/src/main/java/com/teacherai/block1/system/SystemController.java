package com.teacherai.block1.system;

import com.teacherai.block1.ai.AiProperties;
import com.teacherai.block1.ai.AiRuntimeConfigService;
import com.teacherai.block1.ai.AudioTranscribeService;
import com.teacherai.block1.ai.ModelLogDTO;
import com.teacherai.block1.ai.ModelLogService;
import com.teacherai.block1.project.ProjectService;
import com.teacherai.block1.task.SseHub;
import com.teacherai.block1.web.ActorContextHolder;
import com.teacherai.block1.web.TeacherContext;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.tts.TtsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 区块 1 系统观测 REST 控制器：暴露运行模式、健康探活、Mock 开关状态与模型调用审计日志。 */
@Tag(name = "Block1 - 系统状态与模型审计", description = "查看当前 Mock 开关状态、服务健康检查、SSE 连接数与模型调用日志")
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private final AiProperties aiProperties;
    private final InfraProperties infraProperties;
    private final MockFlagsProperties mockFlagsProperties;
    private final SseHub sseHub;
    private final ModelLogService modelLogService;
    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final ProjectService projectService;
    private final ObjectProvider<TtsService> ttsServices;
    private final ObjectProvider<AudioTranscribeService> asrServices;
    private final ObjectProvider<DataSource> dataSources;
    private final ObjectProvider<AiRuntimeConfigService> aiRuntimeConfigServices;

    public SystemController(AiProperties aiProperties,
                            InfraProperties infraProperties,
                            MockFlagsProperties mockFlagsProperties,
                            SseHub sseHub,
                            ModelLogService modelLogService,
                            ProjectOwnershipChecker projectOwnershipChecker,
                            ProjectService projectService,
                            ObjectProvider<TtsService> ttsServices,
                            ObjectProvider<AudioTranscribeService> asrServices,
                            ObjectProvider<DataSource> dataSources,
                            ObjectProvider<AiRuntimeConfigService> aiRuntimeConfigServices) {
        this.aiProperties = aiProperties;
        this.infraProperties = infraProperties;
        this.mockFlagsProperties = mockFlagsProperties;
        this.sseHub = sseHub;
        this.modelLogService = modelLogService;
        this.projectOwnershipChecker = projectOwnershipChecker;
        this.projectService = projectService;
        this.ttsServices = ttsServices;
        this.asrServices = asrServices;
        this.dataSources = dataSources;
        this.aiRuntimeConfigServices = aiRuntimeConfigServices;
    }

    @Operation(summary = "服务健康与可用性探活（检查数据库、存储目录及 AI/TTS/ASR 配置）")
    @GetMapping("/health")
    public ResponseEntity<ApiResponse<Map<String, Object>>> health() {
        boolean dbUp = false;
        String dbDetail = "unavailable";
        DataSource ds = dataSources.getIfAvailable();
        if (ds != null) {
            try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
                stmt.execute("SELECT 1");
                dbUp = true;
                String product = conn.getMetaData().getDatabaseProductName();
                String url = conn.getMetaData().getURL();
                boolean inMemory = url != null && url.toLowerCase().contains(":mem:");
                dbDetail = product + (inMemory ? " (in-memory)" : " (persistent)");
            } catch (Exception ex) {
                dbDetail = "error: " + ex.getClass().getSimpleName();
            }
        }
        boolean storageWritable = false;
        try {
            Path root = Path.of(infraProperties.getStorageRoot()).toAbsolutePath().normalize();
            Files.createDirectories(root);
            storageWritable = Files.isWritable(root);
        } catch (Exception ignored) {
        }
        boolean aiConfigured = aiProperties.isMock()
                || (aiProperties.getApiKey() != null && !aiProperties.getApiKey().isBlank());
        TtsService tts = ttsServices.getIfAvailable();
        AudioTranscribeService asr = asrServices.getIfAvailable();
        boolean healthy = dbUp && storageWritable;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", healthy ? "UP" : "DEGRADED");
        body.put("timestamp", Instant.now().toString());
        body.put("database", Map.of("up", dbUp, "detail", dbDetail));
        body.put("storage", Map.of("writable", storageWritable));
        body.put("ai", Map.of("mock", aiProperties.isMock(), "configured", aiConfigured,
                "chatModel", aiProperties.isMock() ? "mock-llm-v1" : aiProperties.getChatModel()));
        body.put("tts", tts == null ? Map.of("configured", false) : tts.getCapability());
        body.put("asr", asr == null ? Map.of("configured", false) : asr.getCapability());
        body.put("requireAuthHeader", infraProperties.isRequireAuthHeader());
        body.put("authMode", infraProperties.getAuthMode());
        body.put("allowDemoFallback", infraProperties.isAllowDemoFallback() && !infraProperties.isStrictAuthEnforced());
        body.put("mockFlags", new SystemInfoDTO.MockFlagsDTO(
                aiProperties.isMock(),
                mockFlagsProperties.isBlock2Rag(),
                mockFlagsProperties.isBlock3Chat(),
                mockFlagsProperties.isBlock4Lesson(),
                mockFlagsProperties.isBlock4Code(),
                mockFlagsProperties.isBlock5Runtime()
        ));
        return ResponseEntity.status(healthy ? 200 : 503).body(ApiResponse.ok(body));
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
        ActorContext current = ActorContextHolder.get();
        String currentIdentity = current != null ? current.actorId() : TeacherContext.getTeacherId();
        SystemInfoDTO info = new SystemInfoDTO(
                currentIdentity,
                sseHub.getActiveConnectionCount(),
                aiProperties.isMock() ? "mock-llm-v1" : aiProperties.getChatModel(),
                mockFlags,
                tts == null ? null : tts.getCapability()
        );
        return ApiResponse.ok(info);
    }

    @Operation(summary = "查询近期大模型与语音转写调用审计日志（按当前教师项目归属严格隔离）")
    @GetMapping("/model-logs")
    public ApiResponse<List<ModelLogDTO>> listModelLogs(@RequestParam(required = false) String projectId) {
        if (projectId != null && !projectId.isBlank()) {
            projectOwnershipChecker.requireOwnedProject(projectId);
            return ApiResponse.ok(modelLogService.listRecentLogs(projectId));
        }
        return ApiResponse.ok(modelLogService.listRecentLogsForProjects(projectService.listOwnedProjectIds()));
    }

    @Operation(summary = "获取教师端大模型 API 配置（仅支持 DeepSeek 官方与 OpenAI 接口，密钥严格脱敏）")
    @GetMapping("/ai-config")
    public ApiResponse<AiRuntimeConfigService.AiConfigView> getAiConfig() {
        String actorId = currentTeacherActorId();
        return ApiResponse.ok(requireAiConfigService().getConfig(actorId));
    }

    @Operation(summary = "更新教师端大模型 API 配置并持久化热生效（仅支持 DeepSeek 官方与 OpenAI 接口）")
    @PutMapping("/ai-config")
    public ApiResponse<AiRuntimeConfigService.AiConfigView> updateAiConfig(
            @RequestBody AiRuntimeConfigService.UpdateAiConfigRequest request) {
        String actorId = currentTeacherActorId();
        return ApiResponse.ok(requireAiConfigService().updateConfig(request, actorId));
    }

    @Operation(summary = "测试 DeepSeek 官方或 OpenAI 接口连通性与凭据有效性")
    @PostMapping("/ai-config/test")
    public ApiResponse<AiRuntimeConfigService.AiConnectionTestResult> testAiConfig(
            @RequestBody(required = false) AiRuntimeConfigService.TestAiConfigRequest request) {
        String actorId = currentTeacherActorId();
        return ApiResponse.ok(requireAiConfigService().testConnection(request, actorId));
    }

    private String currentTeacherActorId() {
        ActorContext current = ActorContextHolder.get();
        if (current != null && current.isStudent()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "学生角色无权访问教师端大模型 API 配置");
        }
        return current != null ? current.actorId() : TeacherContext.getTeacherId();
    }

    private AiRuntimeConfigService requireAiConfigService() {
        AiRuntimeConfigService service = aiRuntimeConfigServices == null ? null : aiRuntimeConfigServices.getIfAvailable();
        if (service == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "AI 配置服务未初始化");
        }
        return service;
    }
}
