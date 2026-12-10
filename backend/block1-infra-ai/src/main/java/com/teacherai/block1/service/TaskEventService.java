package com.teacherai.block1.service;

import com.teacherai.block1.repository.SysAsyncTaskRepository;
import com.teacherai.block1.repository.entity.SysAsyncTaskEntity;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.task.AsyncTaskDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import com.teacherai.contract.task.TaskUpdateEventDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 统一异步任务生命周期管理与 SSE 实时事件推送服务。
 * 状态机严格遵循：PENDING -> RUNNING -> SUCCEEDED / FAILED。
 */
@Service
public class TaskEventService implements TaskEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(TaskEventService.class);
    public static final String EVENT_TASK_UPDATE = "task_update";

    private final SysAsyncTaskRepository taskRepository;
    private final SseHub sseHub;
    private final ObjectMapper objectMapper;

    public TaskEventService(SysAsyncTaskRepository taskRepository, SseHub sseHub, ObjectMapper objectMapper) {
        this.taskRepository = taskRepository;
        this.sseHub = sseHub;
        this.objectMapper = objectMapper;
    }

    @Transactional
    @Override
    public String createTask(String projectId, TaskType type, String initMessage) {
        if (projectId == null || projectId.isBlank() || type == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "创建异步任务时 projectId 与 taskType 不能为空");
        }
        String taskId = "task-" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        Instant now = Instant.now();

        SysAsyncTaskEntity entity = new SysAsyncTaskEntity();
        entity.setTaskId(taskId);
        entity.setProjectId(projectId);
        entity.setTaskType(type);
        entity.setStatus(TaskStatus.PENDING);
        entity.setProgress(0);
        entity.setMessage(initMessage == null ? "任务已创建，等待执行" : initMessage);
        entity.setPayloadJson(null);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        taskRepository.save(entity);

        TaskUpdateEventDTO event = new TaskUpdateEventDTO(
                taskId, projectId, type, TaskStatus.PENDING, 0, entity.getMessage(), null, now
        );
        sseHub.broadcast(projectId, EVENT_TASK_UPDATE, event);
        return taskId;
    }

    @Transactional
    @Override
    public void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload) {
        SysAsyncTaskEntity entity = taskRepository.findById(taskId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TASK_NOT_FOUND, "异步任务不存在: " + taskId));

        validateTransition(entity.getStatus(), status);
        int clampedProgress = Math.max(0, Math.min(100, progress));
        if (status == TaskStatus.SUCCEEDED) {
            clampedProgress = 100;
        }

        Instant now = Instant.now();
        entity.setStatus(status);
        entity.setProgress(clampedProgress);
        if (message != null) {
            entity.setMessage(message);
        }
        if (payload != null) {
            entity.setPayloadJson(serializePayload(payload));
        }
        entity.setUpdatedAt(now);
        taskRepository.save(entity);

        Object parsedPayload = payload != null ? payload : deserializePayload(entity.getPayloadJson());
        TaskUpdateEventDTO event = new TaskUpdateEventDTO(
                entity.getTaskId(),
                entity.getProjectId(),
                entity.getTaskType(),
                entity.getStatus(),
                entity.getProgress(),
                entity.getMessage(),
                parsedPayload,
                now
        );
        sseHub.broadcast(entity.getProjectId(), EVENT_TASK_UPDATE, event);
    }

    @Transactional(readOnly = true)
    public AsyncTaskDTO getTask(String taskId) {
        SysAsyncTaskEntity entity = taskRepository.findById(taskId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TASK_NOT_FOUND, "异步任务不存在: " + taskId));
        return toDto(entity);
    }

    @Transactional(readOnly = true)
    public List<AsyncTaskDTO> listProjectTasks(String projectId) {
        return taskRepository.findTop50ByProjectIdOrderByCreatedAtDesc(projectId)
                .stream()
                .map(this::toDto)
                .toList();
    }

    private void validateTransition(TaskStatus current, TaskStatus target) {
        if (target == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "目标任务状态不能为空");
        }
        if (current == TaskStatus.SUCCEEDED || current == TaskStatus.FAILED) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "任务已终态(" + current + ")，不允许再流转到 " + target);
        }
        if (current == TaskStatus.RUNNING && target == TaskStatus.PENDING) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "任务状态不允许从 RUNNING 回退到 PENDING");
        }
    }

    private String serializePayload(Object payload) {
        if (payload instanceof String s) {
            return s;
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            log.warn("Failed to serialize task payload: {}", ex.getMessage());
            return String.valueOf(payload);
        }
    }

    private Object deserializePayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(payloadJson, Object.class);
        } catch (Exception ex) {
            return payloadJson;
        }
    }

    private AsyncTaskDTO toDto(SysAsyncTaskEntity e) {
        return new AsyncTaskDTO(
                e.getTaskId(),
                e.getProjectId(),
                e.getTaskType(),
                e.getStatus(),
                e.getProgress(),
                e.getMessage(),
                deserializePayload(e.getPayloadJson()),
                e.getCreatedAt(),
                e.getUpdatedAt()
        );
    }
}
