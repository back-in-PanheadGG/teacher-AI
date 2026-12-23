package com.teacherai.block6.controller;

import com.teacherai.block6.service.CourseLectureService;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.LectureScriptDTO;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/teacher")
@Tag(name = "06-教师脚本与课程发布")
public class TeacherLectureController {
    private final CourseLectureService service;

    public TeacherLectureController(CourseLectureService service) {
        this.service = service;
    }

    @PostMapping("/projects/{projectId}/versions/{versionId}/scripts/generate")
    public ApiResponse<LectureScriptDTO> generate(@PathVariable String projectId, @PathVariable String versionId) {
        return ApiResponse.ok(service.generateScript(projectId, versionId));
    }

    @GetMapping("/projects/{projectId}/versions/{versionId}/scripts")
    public ApiResponse<List<LectureScriptDTO>> scripts(@PathVariable String projectId, @PathVariable String versionId) {
        return ApiResponse.ok(service.listScripts(projectId, versionId));
    }

    @GetMapping("/scripts/{scriptId}")
    public ApiResponse<LectureScriptDTO> script(@PathVariable String scriptId) {
        return ApiResponse.ok(service.getScriptForTeacher(scriptId));
    }

    @PutMapping("/scripts/{scriptId}")
    public ApiResponse<LectureScriptDTO> update(@PathVariable String scriptId,
                                                @RequestBody CourseLectureService.UpdateScriptRequest request) {
        return ApiResponse.ok(service.updateScript(scriptId, request));
    }

    @PostMapping("/publications")
    public ApiResponse<CoursePublicationDTO> publish(@RequestBody CourseLectureService.PublishCourseRequest request) {
        return ApiResponse.ok(service.publishCourse(request));
    }

    @GetMapping("/projects/{projectId}/publications")
    public ApiResponse<List<CoursePublicationDTO>> publications(@PathVariable String projectId) {
        return ApiResponse.ok(service.listTeacherPublications(projectId));
    }

    @PostMapping("/publications/{publicationId}/archive")
    public ApiResponse<CoursePublicationDTO> archive(@PathVariable String publicationId) {
        return ApiResponse.ok(service.archivePublication(publicationId));
    }
}
