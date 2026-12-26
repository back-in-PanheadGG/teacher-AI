package com.teacherai.block1.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * 模型与语音调用审计日志服务：记录耗时、估算 Token 与成败状态，失败写日志不阻断主业务。
 */
@Service
public class ModelLogService {

    private static final Logger log = LoggerFactory.getLogger(ModelLogService.class);

    private final SysModelLogRepository repository;

    public ModelLogService(SysModelLogRepository repository) {
        this.repository = repository;
    }

    public void recordSuccess(String projectId, String scene, String modelName, long latencyMs, int promptTokens) {
        saveLog(projectId, scene, modelName, latencyMs, promptTokens, "SUCCESS", null);
    }

    public void recordFailure(String projectId, String scene, String modelName, long latencyMs, int promptTokens, String errorMsg) {
        saveLog(projectId, scene, modelName, latencyMs, promptTokens, "FAILED", errorMsg);
    }

    public List<ModelLogDTO> listRecentLogs(String projectId) {
        List<SysModelLogEntity> entities = (projectId != null && !projectId.isBlank())
                ? repository.findTop50ByProjectIdOrderByCreatedAtDesc(projectId)
                : repository.findTop50ByOrderByCreatedAtDesc();
        return entities.stream().map(ModelLogDTO::from).toList();
    }

    public List<ModelLogDTO> listRecentLogsForProjects(List<String> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return List.of();
        }
        return repository.findTop50ByProjectIdInOrderByCreatedAtDesc(projectIds)
                .stream()
                .map(ModelLogDTO::from)
                .toList();
    }

    private void saveLog(String projectId, String scene, String modelName, long latencyMs, int promptTokens, String status, String errorMsg) {
        try {
            SysModelLogEntity entity = new SysModelLogEntity();
            entity.setProjectId(projectId);
            entity.setScene(scene == null || scene.isBlank() ? "GENERAL" : scene);
            entity.setModelName(modelName == null || modelName.isBlank() ? "unknown" : modelName);
            entity.setLatencyMs(Math.max(0, latencyMs));
            entity.setPromptTokens(Math.max(0, promptTokens));
            entity.setStatus(status);
            entity.setErrorMsg(errorMsg);
            entity.setCreatedAt(Instant.now());
            repository.save(entity);
        } catch (Exception ex) {
            log.warn("Failed to persist sys_model_log: {}", ex.getMessage());
        }
    }
}
