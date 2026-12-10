package com.teacherai.contract.task;

/**
 * 跨模块统一异步任务创建与 SSE 状态推送接口（由 block1-infra-ai 实现）。
 */
public interface TaskEventPublisher {

    /**
     * 创建统一异步任务并落库，返回全局唯一 taskId。
     */
    String createTask(String projectId, TaskType type, String initMessage);

    /**
     * 更新任务状态并通过 SSE 实时广播给对应 projectId 的前端订阅者。
     */
    void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload);
}
