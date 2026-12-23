package com.teacherai.block6.controller;

import com.teacherai.block6.service.CourseLectureService;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.tts.TtsCapabilityDTO;
import com.teacherai.contract.tts.TtsService;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/fanya")
@Tag(name = "06-泛雅平台标准化集成")
public class FanyaIntegrationController {
    private final CourseLectureService service;
    private final ActorContextProvider actors;
    private final ObjectProvider<TtsService> tts;

    public FanyaIntegrationController(CourseLectureService service, ActorContextProvider actors,
                                      ObjectProvider<TtsService> tts) {
        this.service = service;
        this.actors = actors;
        this.tts = tts;
    }

    public record EmbedConfig(String embedUrl, CoursePublicationDTO course, ActorContext actor,
                              TtsCapabilityDTO ttsCapability, boolean allowCodeSandbox,
                              boolean allowSpeech, boolean hasScript) {}
    public record RefreshTask(String taskId, String publicationId, TaskStatus status) {}

    @GetMapping("/courses")
    public ApiResponse<List<CoursePublicationDTO>> courses() {
        return ApiResponse.ok(service.listPublishedCourses());
    }

    @GetMapping("/courses/{publicationId}/embed-config")
    public ApiResponse<EmbedConfig> config(@PathVariable String publicationId) {
        var course = service.findPublishedCourse(publicationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.COURSE_NOT_PUBLISHED));
        var capability = CourseLectureService.capability(tts);
        return ApiResponse.ok(new EmbedConfig(course.fanyaEmbedPath(), course, actors.currentActor(),
                capability, course.allowCodeSandbox(), capability.configured() || capability.browserFallbackSupported(),
                course.activeScriptId() != null));
    }

    @PostMapping("/courses/{publicationId}/script-async")
    public ApiResponse<RefreshTask> refresh(@PathVariable String publicationId) {
        return ApiResponse.ok(new RefreshTask(service.triggerAsyncScriptRefresh(publicationId),
                publicationId, TaskStatus.PENDING));
    }

    @GetMapping("/capabilities")
    public ApiResponse<Map<String, Object>> capabilities() {
        return ApiResponse.ok(Map.of("standard", "A12", "endpoints", List.of(
                "GET /api/fanya/courses",
                "GET /api/fanya/courses/{publicationId}/embed-config",
                "POST /api/fanya/courses/{publicationId}/script-async",
                "GET /api/fanya/capabilities",
                "GET /api/student/courses",
                "GET /api/student/courses/{publicationId}",
                "GET /api/student/courses/{publicationId}/script",
                "POST /api/teacher/projects/{projectId}/versions/{versionId}/scripts/generate",
                "GET /api/teacher/projects/{projectId}/versions/{versionId}/scripts",
                "GET /api/teacher/scripts/{scriptId}",
                "PUT /api/teacher/scripts/{scriptId}",
                "POST /api/teacher/publications",
                "GET /api/teacher/projects/{projectId}/publications",
                "POST /api/teacher/publications/{publicationId}/archive",
                "GET /api/tasks/{taskId}",
                "GET /api/projects/{projectId}/events"),
                "async", "项目所有者调用 script-async 后，使用返回的 taskId 查询任务或订阅项目 SSE 事件。"
                        + "状态为 SUCCEEDED 时重新获取课程脚本，FAILED 时查看任务消息。"));
    }
}
