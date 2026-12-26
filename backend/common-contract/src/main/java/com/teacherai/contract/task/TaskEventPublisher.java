package com.teacherai.contract.task;

import java.util.List;
import java.util.Optional;

/**
 * 跨模块统一异步任务创建、查询与 SSE 状态推送接口（由 block1-infra-ai 实现）。
 */
public interface TaskEventPublisher {

    /**
     * 创建统一异步任务并落库，返回全局唯一 taskId。
     */
    String createTask(String projectId, TaskType type, String initMessage);

    /**
     * 创建带初始关联载荷（如 {@code {"materialId": "..."}}）的异步任务，便于重启后恢复与终态收敛。
     */
    default String createTask(String projectId, TaskType type, String initMessage, Object initialPayload) {
        return createTask(projectId, type, initMessage);
    }

    /**
     * 更新任务状态并通过 SSE 实时广播给对应 projectId 的前端订阅者。
     */
    void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload);

    /**
     * 查询指定类型下所有未到达终态（PENDING / RUNNING）的任务列表，供各业务区块执行重启恢复与收敛。
     */
    default List<AsyncTaskDTO> findIncompleteTasks(TaskType type) {
        return List.of();
    }

    /**
     * 按 taskId 查询单个任务详情。
     */
    default Optional<AsyncTaskDTO> findTask(String taskId) {
        return Optional.empty();
    }
}
