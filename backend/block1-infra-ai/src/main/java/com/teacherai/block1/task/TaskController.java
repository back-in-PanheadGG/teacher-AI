package com.teacherai.block1.task;

import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.task.AsyncTaskDTO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/** 区块 1 异步任务与 SSE 控制器：提供项目级实时事件流订阅与任务状态轮询兜底。 */
@Tag(name = "Block1 - 异步任务与 SSE 推送总线", description = "项目级 SSE 实时事件流与异步任务断线轮询兜底")
@RestController
@RequestMapping("/api")
public class TaskController {

    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final SseHub sseHub;
    private final TaskEventService taskEventService;

    public TaskController(ProjectOwnershipChecker projectOwnershipChecker,
                          SseHub sseHub,
                          TaskEventService taskEventService) {
        this.projectOwnershipChecker = projectOwnershipChecker;
        this.sseHub = sseHub;
        this.taskEventService = taskEventService;
    }

    @Operation(summary = "建立项目级 SSE 事件订阅流（推送 task_update 与 25s ping 心跳）")
    @GetMapping(value = "/projects/{projectId}/events",
            produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public SseEmitter subscribeProjectEvents(@PathVariable String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        return sseHub.subscribe(projectId);
    }

    @Operation(summary = "查询单个异步任务最新状态（校验项目归属权，断线重连兜底）")
    @GetMapping("/tasks/{taskId}")
    public ApiResponse<AsyncTaskDTO> getTask(@PathVariable String taskId) {
        AsyncTaskDTO task = taskEventService.getTask(taskId);
        projectOwnershipChecker.requireOwnedProject(task.projectId());
        return ApiResponse.ok(task);
    }

    @Operation(summary = "查询项目近期异步任务列表")
    @GetMapping("/projects/{projectId}/tasks")
    public ApiResponse<List<AsyncTaskDTO>> listProjectTasks(@PathVariable String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        return ApiResponse.ok(taskEventService.listProjectTasks(projectId));
    }
}
