package com.teacherai.block4.controller;

import com.teacherai.block4.service.LessonService;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.lesson.LessonExportRequest;
import com.teacherai.contract.lesson.LessonExportResponse;
import com.teacherai.contract.lesson.LessonPatchRequest;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonVersionSummaryDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import jakarta.validation.Valid;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import java.nio.charset.StandardCharsets;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;

/**
 * 区块 4 REST 控制器（薄入口层）：负责路由分发与项目归属校验，
 * 具体快照版本控制、校验与 HTML 渲染由 {@link LessonService} 协同完成。
 */
@RestController
@RequestMapping("/api")
public class LessonController {

    private final ThreadPoolExecutor exports = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), Thread.ofPlatform().daemon().name("lesson-export-", 0).factory());

    @PreDestroy
    void stopExports() {
        exports.shutdown();
    }

    private final LessonService lessonService;
    private final ProjectOwnershipChecker projectOwnershipChecker;

    public LessonController(LessonService lessonService,
                            ProjectOwnershipChecker projectOwnershipChecker) {
        this.lessonService = lessonService;
        this.projectOwnershipChecker = projectOwnershipChecker;
    }

    @GetMapping("/projects/{projectId}/versions")
    public ApiResponse<List<LessonVersionSummaryDTO>> listVersions(@PathVariable String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        return ApiResponse.ok(lessonService.listProjectVersions(projectId));
    }

    @GetMapping("/versions/{versionId}")
    public ApiResponse<LessonSnapshotDTO> getVersion(@PathVariable String versionId) {
        LessonSnapshotDTO snapshot = lessonService.getVersion(versionId);
        projectOwnershipChecker.requireOwnedProject(snapshot.projectId());
        return ApiResponse.ok(snapshot);
    }

    @GetMapping(value = "/versions/{versionId}/preview", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> previewHtml(@PathVariable String versionId) {
        projectOwnershipChecker.requireOwnedProject(lessonService.getVersion(versionId).projectId());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/html; charset=UTF-8"))
                .body(lessonService.renderPreviewHtml(versionId));
    }

    @PostMapping("/versions/{versionId}/patches")
    public ApiResponse<VersionCommitResultDTO> patchVersion(
            @PathVariable String versionId,
            @Valid @RequestBody LessonPatchRequest req) {
        LessonSnapshotDTO base = lessonService.getVersion(versionId);
        projectOwnershipChecker.requireOwnedProject(base.projectId());
        return ApiResponse.ok(lessonService.applyPatch(versionId, req));
    }

    @PostMapping("/versions/{versionId}/restore")
    public ApiResponse<VersionCommitResultDTO> restoreVersion(@PathVariable String versionId) {
        LessonSnapshotDTO target = lessonService.getVersion(versionId);
        projectOwnershipChecker.requireOwnedProject(target.projectId());
        return ApiResponse.ok(lessonService.restoreVersion(versionId));
    }

    @PostMapping("/versions/{versionId}/exports")
    public CompletableFuture<ApiResponse<LessonExportResponse>> exportVersion(
            @PathVariable String versionId,
            @Valid @RequestBody LessonExportRequest req) {
        LessonSnapshotDTO snapshot = lessonService.getVersion(versionId);
        projectOwnershipChecker.requireOwnedProject(snapshot.projectId());
        try {
            return CompletableFuture.supplyAsync(
                    () -> ApiResponse.ok(lessonService.createExport(versionId, req.format())), exports);
        } catch (RejectedExecutionException busy) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "导出队列已满，请稍后重试");
        }
    }

    @GetMapping("/exports/{exportId}/download")
    public ResponseEntity<byte[]> downloadExport(@PathVariable String exportId) {
        LessonService.ExportArtifact artifact = lessonService.getExportArtifact(exportId);
        projectOwnershipChecker.requireOwnedProject(artifact.projectId());
        boolean ascii = StandardCharsets.US_ASCII.newEncoder().canEncode(artifact.fileName());
        String contentDisposition = (ascii
                ? ContentDisposition.attachment().filename(artifact.fileName())
                : ContentDisposition.attachment().filename(artifact.fileName(), StandardCharsets.UTF_8))
                .build()
                .toString();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition)
                .contentType(MediaType.parseMediaType(artifact.contentType()))
                .body(artifact.bytes());
    }
}
