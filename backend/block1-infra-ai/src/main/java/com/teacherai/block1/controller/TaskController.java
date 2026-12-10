package com.teacherai.block1.controller;

import com.teacherai.block1.config.TraceIdHolder;
import com.teacherai.block1.service.ProjectService;
import com.teacherai.block1.service.SseHub;
import com.teacherai.block1.service.TaskEventService;
import com.teacherai.contract.common.ApiResponse;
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

@Tag(name = "Block1 - 异步任务与 SSE 推送总线", description = "项目级 SSE 实时事件流与异步任务断线轮询兜底")
@RestController
@RequestMapping("/api")
public class TaskController {

    private final ProjectService projectService;
    private final SseHub sseHub;
    private final TaskEventService taskEventService;

    public TaskController(ProjectService projectService, SseHub sseHub, TaskEventService taskEventService) {
        this.projectService = projectService;
        this.sseHub = sseHub;
        this.taskEventService = taskEventService;
    }

    @Operation(summary = "建立项目级 SSE 事件订阅流（推送 task_update 与 25s ping 心跳）")
    @GetMapping(value = "/projects/{projectId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter subscribeProjectEvents(@PathVariable String projectId) {
        projectService.requireOwnedProject(projectId);
        return sseHub.subscribe(projectId);
    }

    @Operation(summary = "查询单个异步任务最新状态（断线重连兜底）")
    @GetMapping("/tasks/{taskId}")
    public ApiResponse<AsyncTaskDTO> getTask(@PathVariable String taskId) {
        return ApiResponse.ok(taskEventService.getTask(taskId), TraceIdHolder.current());
    }

    @Operation(summary = "查询项目近期异步任务列表")
    @GetMapping("/projects/{projectId}/tasks")
    public ApiResponse<List<AsyncTaskDTO>> listProjectTasks(@PathVariable String projectId) {
        projectService.requireOwnedProject(projectId);
        return ApiResponse.ok(taskEventService.listProjectTasks(projectId), TraceIdHolder.current());
    }
}
