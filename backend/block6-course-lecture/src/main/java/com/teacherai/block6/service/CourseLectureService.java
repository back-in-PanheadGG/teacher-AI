package com.teacherai.block6.service;

import static com.teacherai.block6.service.LectureScriptGenerator.*;
import static com.teacherai.contract.common.ErrorCode.*;

import com.teacherai.block6.entity.LecturePublicationEntity;
import com.teacherai.block6.entity.LectureScriptEntity;
import com.teacherai.block6.repository.LecturePublicationRepository;
import com.teacherai.block6.repository.LectureScriptRepository;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.CoursePublicationDTO.PublicationStatus;
import com.teacherai.contract.lecture.LectureScriptDTO;
import com.teacherai.contract.lecture.LectureScriptDTO.LectureSegmentDTO;
import com.teacherai.contract.lecture.LectureScriptDTO.SegmentRole;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import com.teacherai.contract.tts.TtsCapabilityDTO;
import com.teacherai.contract.tts.TtsService;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class CourseLectureService implements PublishedCourseQueryService {
    private static final Logger log = LoggerFactory.getLogger(CourseLectureService.class);
    private static final String PUBLISHED = PublicationStatus.PUBLISHED.name();
    private final LecturePublicationRepository publications;
    private final LectureScriptRepository scripts;
    private final ProjectOwnershipChecker ownership;
    private final LessonSnapshotQueryService snapshots;
    private final LectureScriptGenerator generator;
    private final ObjectProvider<TtsService> tts;
    private final ObjectProvider<TaskEventPublisher> events;
    private final ObjectMapper mapper;
    private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

    public CourseLectureService(LecturePublicationRepository publications, LectureScriptRepository scripts,
                                ProjectOwnershipChecker ownership, LessonSnapshotQueryService snapshots,
                                LectureScriptGenerator generator, ObjectProvider<TtsService> tts,
                                ObjectProvider<TaskEventPublisher> events, ObjectMapper mapper) {
        this.publications = publications;
        this.scripts = scripts;
        this.ownership = ownership;
        this.snapshots = snapshots;
        this.generator = generator;
        this.tts = tts;
        this.events = events;
        this.mapper = mapper;
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("lecture-refresh-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }

    public record UpdateScriptRequest(String title, String status, List<SegmentEditDTO> segments) {}
    public record SegmentEditDTO(String segmentId, String blockId, String knowledgePoint, String role,
                                 String title, String spokenText, String interactivePrompt,
                                 List<Integer> focusCodeLines, List<String> citedChunkIds) {}
    public record PublishCourseRequest(String projectId, String versionId, String scriptId,
                                       String courseTitle, String subject, String description) {}
    public record StudentCoursePackageDTO(CoursePublicationDTO publication, LessonSnapshotDTO snapshot,
                                          LectureScriptDTO script, TtsCapabilityDTO ttsCapability) {}

    private LessonSnapshotDTO snapshot(String projectId, String versionId) {
        return (present(versionId) ? snapshots.findVersionSnapshot(versionId)
                : snapshots.findLatestVersionSnapshot(projectId))
                .filter(s -> projectId.equals(s.projectId()) && (!present(versionId) || versionId.equals(s.versionId())))
                .orElseThrow(() -> new BusinessException(VERSION_NOT_FOUND));
    }

    public LectureScriptDTO generateScript(String projectId, String versionId) {
        var project = ownership.requireOwnedProject(projectId);
        return save(generator.generate(snapshot(projectId, versionId), text(project.subject(), "综合")), project.ownerId());
    }

    private LectureScriptDTO save(LectureScriptDTO dto, String teacherId) {
        if (dto.segments().isEmpty()) throw new BusinessException(BAD_REQUEST, "脚本不能为空");
        var entity = new LectureScriptEntity();
        entity.setScriptId(dto.scriptId());
        entity.setProjectId(dto.projectId());
        entity.setVersionId(dto.versionId());
        entity.setVersionNo(dto.versionNo());
        entity.setTeacherId(teacherId);
        entity.setCourseTitle(dto.courseTitle());
        entity.setSubject(dto.subject());
        entity.setStatus(dto.status());
        entity.setTotalEstimatedSeconds(dto.totalEstimatedSeconds());
        entity.setScriptJson(mapper.writeValueAsString(dto));
        entity.setCreatedAt(dto.createdAt());
        scripts.save(entity);
        return dto;
    }

    private LectureScriptDTO read(LectureScriptEntity entity) {
        return mapper.readValue(entity.getScriptJson(), LectureScriptDTO.class);
    }

    public List<LectureScriptDTO> listScripts(String projectId, String versionId) {
        ownership.requireOwnedProject(projectId);
        return scripts.findByProjectIdAndVersionIdOrderByUpdatedAtDesc(projectId, versionId)
                .stream().map(this::read).toList();
    }

    public LectureScriptDTO getScriptForTeacher(String scriptId) {
        var entity = scripts.findById(scriptId).orElseThrow(() -> new BusinessException(SCRIPT_NOT_FOUND));
        ownership.requireOwnedProject(entity.getProjectId());
        return read(entity);
    }

    @Transactional
    public LectureScriptDTO updateScript(String scriptId, UpdateScriptRequest req) {
        var entity = scripts.findById(scriptId).orElseThrow(() -> new BusinessException(SCRIPT_NOT_FOUND));
        var project = ownership.requireOwnedProject(entity.getProjectId());
        var old = read(entity);
        var segments = req.segments() == null ? old.segments() : edit(old, req.segments());
        var updated = new LectureScriptDTO(scriptId, old.projectId(), old.versionId(), old.versionNo(),
                text(req.title(), old.courseTitle()), old.subject(), text(req.status(), old.status()),
                seconds(segments), segments, old.createdAt(), Instant.now());
        save(updated, project.ownerId());
        publications.findByVersionIdAndStatus(old.versionId(), PUBLISHED).stream()
                .filter(p -> scriptId.equals(p.getActiveScriptId()) && old.projectId().equals(p.getProjectId()))
                .forEach(p -> activate(p, updated));
        return updated;
    }

    private List<LectureSegmentDTO> edit(LectureScriptDTO old, List<SegmentEditDTO> edits) {
        var snapshot = snapshot(old.projectId(), old.versionId());
        Map<String, LessonBlockDTO> blocks = new HashMap<>();
        snapshot.blocks().forEach(b -> blocks.put(b.blockId(), b));
        var allowed = snapshotIds(snapshot);
        Map<String, LectureSegmentDTO> previous = new HashMap<>();
        for (var segment : old.segments()) {
            previous.put(segment.segmentId(), segment);
            allowed.addAll(segment.citedChunkIds());
        }
        var result = new ArrayList<LectureSegmentDTO>();
        var used = new HashSet<String>();
        for (var e : edits) {
            if (e == null) throw new BusinessException(BAD_REQUEST);
            var prior = previous.get(e.segmentId());
            var block = blocks.get(text(e.blockId(), prior == null ? null : prior.blockId()));
            if (block == null) throw new BusinessException(BLOCK_NOT_FOUND);
            String id = text(e.segmentId(), UUID.randomUUID().toString());
            String speech = e.spokenText() == null && prior != null ? prior.spokenText() : e.spokenText();
            if (!used.add(id) || !present(speech)) throw new BusinessException(BAD_REQUEST);
            SegmentRole role;
            try {
                role = SegmentRole.valueOf(text(e.role(), prior == null ? "" : prior.role().name()));
            } catch (IllegalArgumentException ex) {
                throw new BusinessException(BAD_REQUEST, "讲授角色无效");
            }
            var ids = e.citedChunkIds() != null ? e.citedChunkIds() : prior == null ? List.<String>of() : prior.citedChunkIds();
            result.add(segment(id, result.size(), block, text(e.knowledgePoint(), prior == null ? null : prior.knowledgePoint()),
                    role, text(e.title(), prior == null ? null : prior.title()), speech,
                    e.interactivePrompt() == null && prior != null ? prior.interactivePrompt() : e.interactivePrompt(),
                    e.focusCodeLines() == null && prior != null ? prior.focusCodeLines() : e.focusCodeLines(),
                    ids.stream().filter(allowed::contains).toList()));
        }
        return result;
    }

    @Transactional
    public CoursePublicationDTO publishCourse(PublishCourseRequest req) {
        var project = ownership.requireOwnedProject(req.projectId());
        var snapshot = snapshot(req.projectId(), req.versionId());
        var p = publications.findFirstByProjectIdAndVersionIdAndStatus(req.projectId(), snapshot.versionId(), PUBLISHED)
                .orElseGet(LecturePublicationEntity::new);
        String subject = text(req.subject(), text(p.getSubject(), text(project.subject(), "综合")));
        var script = present(req.scriptId()) ? matchingScript(req.scriptId(), req.projectId(), snapshot.versionId())
                : save(generator.generate(snapshot, subject), project.ownerId());
        if (p.getPublicationId() == null) {
            p.setPublicationId(UUID.randomUUID().toString());
            p.setProjectId(req.projectId());
            p.setVersionId(snapshot.versionId());
            p.setVersionNo(snapshot.versionNo());
            p.setTeacherId(project.ownerId());
            p.setStatus(PUBLISHED);
            p.setPublishedAt(Instant.now());
        }
        p.setCourseTitle(text(req.courseTitle(), text(p.getCourseTitle(), snapshot.title())));
        p.setSubject(subject);
        if (req.description() != null) p.setDescription(req.description());
        p.setAllowCodeSandbox(hasRunnableCode(snapshot));
        return activate(p, script);
    }

    private LectureScriptDTO matchingScript(String id, String projectId, String versionId) {
        return findScript(id).filter(s -> projectId.equals(s.projectId()) && versionId.equals(s.versionId()))
                .orElseThrow(() -> new BusinessException(SCRIPT_NOT_FOUND));
    }

    private CoursePublicationDTO activate(LecturePublicationEntity p, LectureScriptDTO script) {
        p.setActiveScriptId(script.scriptId());
        p.setSegmentCount(script.segments().size());
        p.setEstimatedMinutes(Math.ceilDiv(script.totalEstimatedSeconds(), 60));
        return publication(publications.saveAndFlush(p));
    }

    public List<CoursePublicationDTO> listTeacherPublications(String projectId) {
        ownership.requireOwnedProject(projectId);
        return publications.findByProjectIdOrderByUpdatedAtDesc(projectId).stream().map(this::publication).toList();
    }

    @Transactional
    public CoursePublicationDTO archivePublication(String publicationId) {
        var p = publications.findById(publicationId).orElseThrow(() -> new BusinessException(COURSE_NOT_PUBLISHED));
        ownership.requireOwnedProject(p.getProjectId());
        p.setStatus(PublicationStatus.ARCHIVED.name());
        return publication(publications.saveAndFlush(p));
    }

    private CoursePublicationDTO publication(LecturePublicationEntity p) {
        return new CoursePublicationDTO(p.getPublicationId(), p.getProjectId(), p.getVersionId(), p.getVersionNo(),
                p.getCourseTitle(), p.getSubject(), p.getTeacherId(), p.getDescription(),
                PublicationStatus.valueOf(p.getStatus()), p.getActiveScriptId(), p.isAllowCodeSandbox(),
                p.getSegmentCount(), p.getEstimatedMinutes(), "/#/embed/fanya/" + p.getPublicationId(),
                p.getPublishedAt(), p.getUpdatedAt());
    }

    @Override
    public Optional<CoursePublicationDTO> findPublication(String publicationId) {
        return publications.findById(publicationId).map(this::publication);
    }

    @Override
    public Optional<CoursePublicationDTO> findPublishedCourse(String publicationId) {
        return publications.findByPublicationIdAndStatus(publicationId, PUBLISHED).map(this::publication);
    }

    @Override
    public List<CoursePublicationDTO> listPublishedCourses() {
        return listPublishedCourses(null, null);
    }

    public List<CoursePublicationDTO> listPublishedCourses(String subject, String keyword) {
        String query = text(keyword, "").strip().toLowerCase(Locale.ROOT);
        return publications.findByStatusOrderByPublishedAtDesc(PUBLISHED).stream()
                .filter(p -> !present(subject) || subject.strip().equalsIgnoreCase(p.getSubject()))
                .filter(p -> (p.getCourseTitle() + " " + p.getSubject() + " " + text(p.getDescription(), ""))
                        .toLowerCase(Locale.ROOT).contains(query))
                .map(this::publication).toList();
    }

    @Override
    public Optional<LectureScriptDTO> findScript(String scriptId) {
        return present(scriptId) ? scripts.findById(scriptId).map(this::read) : Optional.empty();
    }

    @Override
    public boolean isVersionPublished(String versionId) {
        return publications.existsByVersionIdAndStatus(versionId, PUBLISHED);
    }

    @Override
    public boolean isCodeSandboxAllowedForPublishedVersion(String versionId) {
        return publications.findByVersionIdAndStatus(versionId, PUBLISHED).stream()
                .anyMatch(LecturePublicationEntity::isAllowCodeSandbox);
    }

    public StudentCoursePackageDTO getPublishedCoursePackage(String publicationId) {
        var p = findPublishedCourse(publicationId).orElseThrow(() -> new BusinessException(COURSE_NOT_PUBLISHED));
        return new StudentCoursePackageDTO(p, snapshot(p.projectId(), p.versionId()),
                matchingScript(p.activeScriptId(), p.projectId(), p.versionId()), capability(tts));
    }

    public static TtsCapabilityDTO capability(ObjectProvider<TtsService> provider) {
        var service = provider.getIfAvailable();
        return service == null ? new TtsCapabilityDTO(false, "browser", null, List.of(), true, "请使用浏览器朗读")
                : service.getCapability();
    }

    public String triggerAsyncScriptRefresh(String publicationId) {
        var p = findPublishedCourse(publicationId).orElseThrow(() -> new BusinessException(COURSE_NOT_PUBLISHED));
        ownership.requireOwnedProject(p.projectId());
        var publisher = events.getIfAvailable();
        if (publisher == null) throw new BusinessException(INTERNAL_ERROR, "任务服务不可用");
        String taskId = publisher.createTask(p.projectId(), TaskType.GENERATE, "等待刷新讲授脚本");
        try {
            executor.execute(() -> {
                try {
                    publisher.updateProgress(taskId, TaskStatus.RUNNING, 10, "正在生成讲授脚本", null);
                    var script = generator.generate(snapshot(p.projectId(), p.versionId()), p.subject());
                    var current = publications.findByPublicationIdAndStatus(publicationId, PUBLISHED)
                            .orElseThrow(() -> new BusinessException(COURSE_NOT_PUBLISHED));
                    if (!Objects.equals(current.getUpdatedAt(), p.updatedAt())) throw new BusinessException(VERSION_CONFLICT);
                    activate(current, save(script, p.teacherId()));
                    publisher.updateProgress(taskId, TaskStatus.SUCCEEDED, 100, "脚本已刷新",
                            Map.of("publicationId", publicationId, "scriptId", script.scriptId()));
                } catch (RuntimeException ex) {
                    log.error("Lecture refresh {} failed", taskId, ex);
                    publisher.updateProgress(taskId, TaskStatus.FAILED, 100, "刷新讲授脚本失败", null);
                }
            });
        } catch (TaskRejectedException ex) {
            publisher.updateProgress(taskId, TaskStatus.FAILED, 0, "刷新队列已满", null);
            throw new BusinessException(GENERATION_IN_PROGRESS, "刷新队列已满", ex);
        }
        return taskId;
    }
}
