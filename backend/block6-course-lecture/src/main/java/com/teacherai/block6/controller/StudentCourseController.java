package com.teacherai.block6.controller;

import com.teacherai.block6.service.CourseLectureService;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.LectureScriptDTO;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/student/courses")
@Tag(name = "06-学生选课与智课内容")
public class StudentCourseController {
    private final CourseLectureService service;

    public StudentCourseController(CourseLectureService service) {
        this.service = service;
    }

    @GetMapping({"", "/"})
    public ApiResponse<List<CoursePublicationDTO>> courses(@RequestParam(required = false) String subject,
                                                           @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(service.listPublishedCourses(subject, keyword));
    }

    @GetMapping("/{publicationId}")
    public ApiResponse<CourseLectureService.StudentCoursePackageDTO> course(@PathVariable String publicationId) {
        return ApiResponse.ok(service.getPublishedCoursePackage(publicationId));
    }

    @GetMapping("/{publicationId}/script")
    public ApiResponse<LectureScriptDTO> script(@PathVariable String publicationId) {
        return ApiResponse.ok(service.getPublishedCoursePackage(publicationId).script());
    }
}
