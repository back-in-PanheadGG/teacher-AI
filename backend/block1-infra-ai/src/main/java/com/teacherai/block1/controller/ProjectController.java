package com.teacherai.block1.controller;

import com.teacherai.block1.config.TraceIdHolder;
import com.teacherai.block1.service.ProjectService;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.CreateProjectRequest;
import com.teacherai.contract.common.ProjectDTO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Block1 - 备课项目管理", description = "备课项目创建、列表查询与归属权限管理")
@RestController
@RequestMapping("/api/projects")
public class ProjectController {

    private final ProjectService projectService;

    public ProjectController(ProjectService projectService) {
        this.projectService = projectService;
    }

    @Operation(summary = "创建备课项目")
    @PostMapping
    public ApiResponse<ProjectDTO> createProject(@Valid @RequestBody CreateProjectRequest req) {
        return ApiResponse.ok(projectService.createProject(req), TraceIdHolder.current());
    }

    @Operation(summary = "获取当前教师的备课项目列表")
    @GetMapping
    public ApiResponse<List<ProjectDTO>> listProjects() {
        return ApiResponse.ok(projectService.listCurrentTeacherProjects(), TraceIdHolder.current());
    }

    @Operation(summary = "获取单个备课项目详情（校验归属权限）")
    @GetMapping("/{projectId}")
    public ApiResponse<ProjectDTO> getProject(@PathVariable String projectId) {
        return ApiResponse.ok(projectService.requireOwnedProject(projectId), TraceIdHolder.current());
    }

    @Operation(summary = "删除备课项目（校验归属权限）")
    @DeleteMapping("/{projectId}")
    public ApiResponse<Boolean> deleteProject(@PathVariable String projectId) {
        projectService.deleteProject(projectId);
        return ApiResponse.ok(true, TraceIdHolder.current());
    }
}
