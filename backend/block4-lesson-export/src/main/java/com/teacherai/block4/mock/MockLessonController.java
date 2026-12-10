package com.teacherai.block4.mock;

import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.lesson.LessonExportRequest;
import com.teacherai.contract.lesson.LessonExportResponse;
import com.teacherai.contract.lesson.LessonPatchRequest;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonVersionSummaryDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 区块 4 Mock REST 控制器：供 Swagger 聚合展示与前端 Tab 3 联调（版本列表/预览/409 冲突/导出下载）。
 */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "teacherai.mock.block4-lesson", havingValue = "true", matchIfMissing = true)
public class MockLessonController {

    private final MockLessonVersionService lessonService;
    private final ProjectOwnershipChecker projectOwnershipChecker;

    public MockLessonController(MockLessonVersionService lessonService,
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
        return ApiResponse.ok(lessonService.getVersion(versionId));
    }

    @GetMapping(value = "/versions/{versionId}/preview", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> previewHtml(@PathVariable String versionId) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/html; charset=UTF-8"))
                .body(lessonService.renderPreviewHtml(versionId));
    }

    @PostMapping("/versions/{versionId}/patches")
    public ApiResponse<VersionCommitResultDTO> patchVersion(
            @PathVariable String versionId,
            @Valid @RequestBody LessonPatchRequest req) {
        return ApiResponse.ok(lessonService.applyPatch(versionId, req));
    }

    @PostMapping("/versions/{versionId}/exports")
    public ApiResponse<LessonExportResponse> exportVersion(
            @PathVariable String versionId,
            @Valid @RequestBody LessonExportRequest req) {
        return ApiResponse.ok(lessonService.createExport(versionId, req.format()));
    }

    @GetMapping("/exports/{exportId}/download")
    public ResponseEntity<byte[]> downloadExport(@PathVariable String exportId) {
        MockLessonVersionService.ExportArtifact artifact = lessonService.getExportArtifact(exportId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + artifact.fileName() + "\"")
                .contentType(MediaType.parseMediaType(artifact.contentType()))
                .body(artifact.bytes());
    }
}
