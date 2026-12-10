package com.teacherai.block1.service;

import com.teacherai.block1.repository.SysModelLogRepository;
import com.teacherai.block1.repository.entity.SysModelLogEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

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

    public List<SysModelLogEntity> listRecentLogs(String projectId) {
        if (projectId != null && !projectId.isBlank()) {
            return repository.findTop50ByProjectIdOrderByCreatedAtDesc(projectId);
        }
        return repository.findTop50ByOrderByCreatedAtDesc();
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
