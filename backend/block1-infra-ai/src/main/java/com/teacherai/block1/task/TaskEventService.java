package com.teacherai.block1.task;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.task.AsyncTaskDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import com.teacherai.contract.task.TaskUpdateEventDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 统一异步任务生命周期管理与 SSE 实时事件推送服务（{@link TaskEventPublisher} 唯一实现）。
 *
 * <p>核心工程保障：</p>
 * <ol>
 *   <li><b>单向状态机约束</b>：{@code PENDING -> RUNNING -> SUCCEEDED / FAILED}，终态不可变更、运行态不可回退；</li>
 *   <li><b>事务提交后广播（After-Commit Broadcast）</b>：若当前存在活跃数据库事务，SSE 推送自动延迟至
 *       {@code afterCommit} 触发，彻底避免前端收到 SSE 通知后立即反查数据库却读到未提交/已回滚数据的竞态。</li>
 * </ol>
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
        return createTask(projectId, type, initMessage, null);
    }

    @Transactional
    @Override
    public String createTask(String projectId, TaskType type, String initMessage, Object initialPayload) {
        if (projectId == null || projectId.isBlank() || type == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "创建异步任务时 projectId 与 taskType 不能为空");
        }
        String taskId = IdGenerator.prefixed("task-", 14);
        Instant now = Instant.now();

        SysAsyncTaskEntity entity = new SysAsyncTaskEntity();
        entity.setTaskId(taskId);
        entity.setProjectId(projectId);
        entity.setTaskType(type);
        entity.setStatus(TaskStatus.PENDING);
        entity.setProgress(0);
        entity.setMessage(initMessage == null ? "任务已创建，等待执行" : initMessage);
        entity.setPayloadJson(initialPayload == null ? null : serializePayload(initialPayload));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        taskRepository.save(entity);

        Object parsedPayload = initialPayload != null ? initialPayload : null;
        TaskUpdateEventDTO event = new TaskUpdateEventDTO(
                taskId, projectId, type, TaskStatus.PENDING, 0, entity.getMessage(), parsedPayload, now
        );
        broadcastAfterCommit(projectId, event);
        return taskId;
    }

    @Transactional
    @Override
    public void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload) {
        SysAsyncTaskEntity entity = taskRepository.findById(taskId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TASK_NOT_FOUND, "异步任务不存在: " + taskId));

        validateTransition(entity.getStatus(), status);
        int clampedProgress = status == TaskStatus.SUCCEEDED ? 100 : Math.clamp(progress, 0, 100);

        Instant now = Instant.now();
        entity.setStatus(status);
        entity.setProgress(clampedProgress);
        if (message != null) {
            entity.setMessage(message);
        }
        Object effectivePayload = payload;
        if (payload instanceof Map<?, ?> incomingMap) {
            Object existingObj = deserializePayload(entity.getPayloadJson());
            if (existingObj instanceof Map<?, ?> existingMap
                    && existingMap.get("materialId") != null
                    && (!incomingMap.containsKey("materialId") || incomingMap.get("materialId") == null)) {
                Map<Object, Object> merged = new LinkedHashMap<>();
                merged.put("materialId", existingMap.get("materialId"));
                merged.putAll(incomingMap);
                effectivePayload = merged;
            }
        }
        if (effectivePayload != null) {
            entity.setPayloadJson(serializePayload(effectivePayload));
        }
        entity.setUpdatedAt(now);
        taskRepository.save(entity);

        Object parsedPayload = effectivePayload != null ? effectivePayload : deserializePayload(entity.getPayloadJson());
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
        broadcastAfterCommit(entity.getProjectId(), event);
    }

    @Transactional(readOnly = true)
    @Override
    public List<AsyncTaskDTO> findIncompleteTasks(TaskType type) {
        if (type == null) {
            return List.of();
        }
        return taskRepository.findByTaskTypeAndStatusInOrderByCreatedAtAsc(
                        type, List.of(TaskStatus.PENDING, TaskStatus.RUNNING))
                .stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    @Override
    public Optional<AsyncTaskDTO> findTask(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return Optional.empty();
        }
        return taskRepository.findById(taskId).map(this::toDto);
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

    private void broadcastAfterCommit(String projectId, TaskUpdateEventDTO event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sseHub.broadcast(projectId, EVENT_TASK_UPDATE, event);
                }
            });
        } else {
            sseHub.broadcast(projectId, EVENT_TASK_UPDATE, event);
        }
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
