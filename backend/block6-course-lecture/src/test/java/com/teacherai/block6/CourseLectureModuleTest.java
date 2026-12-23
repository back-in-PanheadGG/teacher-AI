package com.teacherai.block6;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.teacherai.block6.controller.FanyaIntegrationController;
import com.teacherai.block6.entity.LecturePublicationEntity;
import com.teacherai.block6.entity.LectureScriptEntity;
import com.teacherai.block6.repository.LecturePublicationRepository;
import com.teacherai.block6.repository.LectureScriptRepository;
import com.teacherai.block6.service.CourseLectureService;
import com.teacherai.block6.service.CourseLectureService.PublishCourseRequest;
import com.teacherai.block6.service.CourseLectureService.SegmentEditDTO;
import com.teacherai.block6.service.CourseLectureService.UpdateScriptRequest;
import com.teacherai.block6.service.LectureScriptGenerator;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.CoursePublicationDTO.PublicationStatus;
import com.teacherai.contract.lecture.LectureScriptDTO;
import com.teacherai.contract.lecture.LectureScriptDTO.LectureSegmentDTO;
import com.teacherai.contract.lecture.LectureScriptDTO.SegmentRole;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.tts.TtsService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class CourseLectureModuleTest {

    private final List<CourseLectureService> services = new ArrayList<>();

    @AfterEach
    void shutdownServices() {
        services.forEach(CourseLectureService::shutdown);
        services.clear();
    }

    @Test
    void programmingLectureGenerationExtractsFocusAndFiltersEvidence() throws Exception {
        ObjectMapper mapper = spy(JsonMapper.builder().build());
        doReturn("{}").when(mapper).writeValueAsString(any());

        ModelAdapterClient model = mock(ModelAdapterClient.class);
        KnowledgeRetrievalService knowledge = mock(KnowledgeRetrievalService.class);
        EvidenceChunkDTO realChunk = mock(EvidenceChunkDTO.class);
        when(realChunk.chunkId()).thenReturn("chunk-real");
        when(knowledge.searchEvidence(eq("project-1"), eq("二分查找"), isNull(), eq(6)))
                .thenReturn(List.of(realChunk));
        when(knowledge.verifyChunkIds(eq("project-1"), anyList()))
                .thenReturn(Map.of("chunk-real", true));

        String codeSource = "int left = 0;\nint right = n - 1;\nwhile (left <= right) {\n"
                + "  int mid = (left + right) / 2;\n"
                + "  if (a[mid] < target) left = mid + 1;\n"
                + "  return -1;";
        LessonBlockDTO intro = block("intro", BlockType.INTRO, "课堂导入", "今天学习二分查找。", List.of());
        LessonBlockDTO code = codeBlock("code", "二分查找代码", codeSource, List.of());
        LessonBlockDTO exercise = block("exercise", BlockType.EXERCISE, "课堂练习",
                "如果目标更大，下一轮搜索哪个区间？", List.of());
        LessonBlockDTO summary = block("summary", BlockType.SUMMARY, "总结",
                "二分查找每次排除一半。", List.of());
        LessonSnapshotDTO snapshot = snapshot("project-1", "version-1", 1, "二分查找",
                List.of(intro, code, exercise, summary));

        String modelJson = """
                {"segments":[
                  {"blockId":"intro","role":"OPENING","knowledgePoint":"导入","title":"课堂开场","spokenText":"同学们好。今天学习二分查找！","citedChunkIds":["chunk-real","chunk-fake"]},
                  {"blockId":"code","role":"EXPLANATION","knowledgePoint":"边界更新","title":"代码讲解","spokenText":"看第 3 行和第 5 行。","focusCodeLines":[3,5,5,0,99],"citedChunkIds":["chunk-fake","chunk-real"]},
                  {"blockId":"exercise","role":"INTERACTIVE_QUESTION","knowledgePoint":"练习","title":"课堂提问","spokenText":"请判断下一轮 left 是多少？","interactivePrompt":"left=?","citedChunkIds":["chunk-fake"]},
                  {"blockId":"summary","role":"SUMMARY","knowledgePoint":"总结","title":"小结","spokenText":"记住 left = mid + 1。","citedChunkIds":["chunk-real"]}
                ]}
                """;
        JsonNode result = mapper.readTree(modelJson);
        when(model.generateStructured(any(), eq(JsonNode.class))).thenReturn(result);

        LectureScriptGenerator generator = new LectureScriptGenerator(model, knowledge, mapper);
        LectureScriptDTO script = generator.generate(snapshot, "信息技术");

        Set<SegmentRole> roles = new HashSet<>(
                script.segments().stream().map(LectureSegmentDTO::role).toList());
        assertTrue(roles.containsAll(List.of(
                SegmentRole.OPENING,
                SegmentRole.EXPLANATION,
                SegmentRole.INTERACTIVE_QUESTION,
                SegmentRole.SUMMARY)));

        LectureSegmentDTO codeSegment = script.segments().stream()
                .filter(s -> "code".equals(s.blockId()))
                .findFirst()
                .orElseThrow();
        assertEquals(List.of(3, 5), codeSegment.focusCodeLines());
        assertTrue(LectureScriptGenerator.hasRunnableCode(snapshot));

        assertTrue(script.segments().stream()
                .flatMap(s -> s.citedChunkIds().stream())
                .anyMatch("chunk-real"::equals));
        assertFalse(script.segments().stream()
                .flatMap(s -> s.citedChunkIds().stream())
                .anyMatch("chunk-fake"::equals));
    }

    @Test
    void binarySearchFallbackExtractsFocusCodeLinesAndCoreRoles() throws Exception {
        ObjectMapper mapper = spy(JsonMapper.builder().build());
        doReturn("{}").when(mapper).writeValueAsString(any());

        ModelAdapterClient model = mock(ModelAdapterClient.class);
        when(model.generateStructured(any(), eq(JsonNode.class))).thenReturn(null);
        KnowledgeRetrievalService knowledge = mock(KnowledgeRetrievalService.class);
        when(knowledge.searchEvidence(anyString(), anyString(), isNull(), eq(6)))
                .thenReturn(List.of());

        String codeSource = "int left = 0;\n"
                + "int right = n - 1;\n"
                + "while (left <= right) {\n"
                + "  int mid = (left + right) / 2;\n"
                + "  if (a[mid] == target) return mid;\n"
                + "  if (a[mid] < target) left = mid + 1;\n"
                + "  else right = mid - 1;\n"
                + "}\n"
                + "return -1;";

        LessonBlockDTO intro = block("intro", BlockType.INTRO, "课堂导入", "今天学习二分查找。", List.of());
        LessonBlockDTO knowledgeBlock = block("knowledge", BlockType.KNOWLEDGE, "有序数组",
                "二分查找要求数组有序。", List.of());
        LessonBlockDTO code = codeBlock("code", "二分查找代码", codeSource, List.of());
        LessonBlockDTO exercise = block("exercise", BlockType.EXERCISE, "课堂练习",
                "如果目标更大，下一轮搜索哪个区间？", List.of());
        LessonBlockDTO summary = block("summary", BlockType.SUMMARY, "总结",
                "每次排除一半。", List.of());
        LessonSnapshotDTO snapshot = snapshot("project-2", "version-2", 1, "二分查找",
                List.of(intro, knowledgeBlock, code, exercise, summary));

        LectureScriptGenerator generator = new LectureScriptGenerator(model, knowledge, mapper);
        LectureScriptDTO script = generator.generate(snapshot, "信息技术");

        Set<SegmentRole> roles = new HashSet<>(
                script.segments().stream().map(LectureSegmentDTO::role).toList());
        assertTrue(roles.containsAll(List.of(
                SegmentRole.OPENING,
                SegmentRole.EXPLANATION,
                SegmentRole.INTERACTIVE_QUESTION,
                SegmentRole.SUMMARY)));

        LectureSegmentDTO codeFocus = script.segments().stream()
                .filter(s -> "code".equals(s.blockId()) && !s.focusCodeLines().isEmpty())
                .findFirst()
                .orElseThrow();
        assertEquals(List.of(3, 4, 5, 6, 7, 9), codeFocus.focusCodeLines());
        assertTrue(codeFocus.spokenText().contains("left = mid + 1"));
        assertTrue(LectureScriptGenerator.hasRunnableCode(snapshot));
    }

    @Test
    void nonProgrammingCourseDisablesCodeSandboxAfterPublish() {
        InMemoryRepos repos = new InMemoryRepos();
        ProjectOwnershipChecker ownership = ownership("teacher-2", "语文");
        LessonSnapshotQueryService snapshots = mock(LessonSnapshotQueryService.class);

        LessonBlockDTO intro = block("intro", BlockType.INTRO, "导入", "今天我们学习古诗。", List.of());
        LessonBlockDTO knowledge = block("knowledge", BlockType.KNOWLEDGE, "理解诗意",
                "床前明月光，疑是地上霜。", List.of());
        LessonSnapshotDTO snapshot = snapshot("project-3", "version-3", 1, "静夜思",
                List.of(intro, knowledge));
        when(snapshots.findVersionSnapshot("version-3")).thenReturn(Optional.of(snapshot));

        LectureScriptGenerator generator = mock(LectureScriptGenerator.class);
        LectureScriptDTO script = script("script-3", "project-3", "version-3", 1,
                "静夜思", "语文", "DRAFT", List.of(
                        segment("seg-1", 0, "knowledge", "KNOWLEDGE", "理解诗意",
                                SegmentRole.EXPLANATION, "理解诗意",
                                "床前明月光。疑是地上霜。", List.of(), null, List.of())));
        when(generator.generate(eq(snapshot), eq("语文"))).thenReturn(script);

        CourseLectureService service = createService(repos, ownership, snapshots, generator,
                JsonMapper.builder().build());

        assertFalse(LectureScriptGenerator.hasRunnableCode(snapshot));
        CoursePublicationDTO publication = service.publishCourse(new PublishCourseRequest(
                "project-3", "version-3", null, "静夜思", "语文", "古诗鉴赏"));

        assertFalse(publication.allowCodeSandbox());
        assertFalse(service.isCodeSandboxAllowedForPublishedVersion("version-3"));
    }

    @Test
    void teacherEditRecomputesSentenceTimingAndSavesApproved() {
        InMemoryRepos repos = new InMemoryRepos();
        ProjectOwnershipChecker ownership = ownership("teacher-3", "信息技术");
        LessonSnapshotQueryService snapshots = mock(LessonSnapshotQueryService.class);

        LessonBlockDTO knowledgeBlock = block("b1", BlockType.KNOWLEDGE, "边界更新",
                "left = mid + 1", List.of("chunk-real"));
        LessonSnapshotDTO snapshot = snapshot("project-4", "version-4", 1, "二分查找",
                List.of(knowledgeBlock));
        when(snapshots.findVersionSnapshot("version-4")).thenReturn(Optional.of(snapshot));

        LectureScriptGenerator generator = mock(LectureScriptGenerator.class);
        LectureScriptDTO initial = script("script-4", "project-4", "version-4", 1,
                "旧课程", "信息技术", "DRAFT", List.of(
                        segment("seg-1", 0, "b1", "KNOWLEDGE", "边界更新",
                                SegmentRole.EXPLANATION, "边界更新",
                                "旧句子。", List.of("chunk-real"), null, List.of())));
        when(generator.generate(eq(snapshot), anyString())).thenReturn(initial);

        CourseLectureService service = createService(repos, ownership, snapshots, generator,
                JsonMapper.builder().build());
        service.generateScript("project-4", "version-4");

        LectureScriptDTO updated = service.updateScript("script-4", new UpdateScriptRequest(
                "新课程标题",
                "APPROVED",
                List.of(new SegmentEditDTO(
                        "seg-1",
                        "b1",
                        "边界更新",
                        "EXPLANATION",
                        "更新后的讲解",
                        "第一句。第二句！",
                        "请判断下一轮 left。",
                        List.of(),
                        List.of("chunk-real", "chunk-fake")))));

        assertEquals("APPROVED", updated.status());
        assertEquals("新课程标题", updated.courseTitle());
        assertEquals(1, updated.segments().size());

        LectureSegmentDTO edited = updated.segments().get(0);
        assertEquals(2, edited.sentences().size());
        assertEquals(3000, edited.estimatedDurationMs());
        assertEquals(3, updated.totalEstimatedSeconds());
        assertEquals(List.of("chunk-real"), edited.citedChunkIds());
        assertEquals("APPROVED", service.getScriptForTeacher("script-4").status());
    }

    @Test
    void publishingSecondVersionKeepsHistoryAndArchiveHidesCourse() {
        InMemoryRepos repos = new InMemoryRepos();
        ProjectOwnershipChecker ownership = ownership("teacher-5", "信息技术");
        LessonSnapshotQueryService snapshots = mock(LessonSnapshotQueryService.class);

        LessonBlockDTO v1Block = block("intro-v1", BlockType.INTRO, "导入", "第一版内容。", List.of());
        LessonBlockDTO v2Block = block("intro-v2", BlockType.INTRO, "导入", "第二版内容。", List.of());
        LessonSnapshotDTO v1 = snapshot("project-5", "version-1", 1, "课程一", List.of(v1Block));
        LessonSnapshotDTO v2 = snapshot("project-5", "version-2", 2, "课程二", List.of(v2Block));
        when(snapshots.findVersionSnapshot("version-1")).thenReturn(Optional.of(v1));
        when(snapshots.findVersionSnapshot("version-2")).thenReturn(Optional.of(v2));

        LectureScriptGenerator generator = mock(LectureScriptGenerator.class);
        when(generator.generate(eq(v1), anyString())).thenReturn(
                script("script-v1", "project-5", "version-1", 1, "课程一", "信息技术", "DRAFT",
                        List.of(segment("seg-v1", 0, "intro-v1", "INTRO", "导入",
                                SegmentRole.OPENING, "导入", "同学们好。", List.of(), null, List.of()))));
        when(generator.generate(eq(v2), anyString())).thenReturn(
                script("script-v2", "project-5", "version-2", 2, "课程二", "信息技术", "DRAFT",
                        List.of(segment("seg-v2", 0, "intro-v2", "INTRO", "导入",
                                SegmentRole.OPENING, "导入", "同学们好。", List.of(), null, List.of()))));

        CourseLectureService service = createService(repos, ownership, snapshots, generator,
                JsonMapper.builder().build());

        CoursePublicationDTO pubV1 = service.publishCourse(new PublishCourseRequest(
                "project-5", "version-1", null, "课程一", "信息技术", "v1"));
        CoursePublicationDTO pubV2 = service.publishCourse(new PublishCourseRequest(
                "project-5", "version-2", null, "课程二", "信息技术", "v2"));

        assertNotEquals(pubV1.publicationId(), pubV2.publicationId());
        assertEquals(2, service.listTeacherPublications("project-5").size());
        assertTrue(service.findPublishedCourse(pubV1.publicationId()).isPresent());

        CoursePublicationDTO archived = service.archivePublication(pubV2.publicationId());
        assertEquals(PublicationStatus.ARCHIVED, archived.status());
        assertTrue(service.findPublishedCourse(pubV1.publicationId()).isPresent());

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.getPublishedCoursePackage(pubV2.publicationId()));
        assertEquals(ErrorCode.COURSE_NOT_PUBLISHED, error.getErrorCode());
    }

    @Test
    void fanyaCapabilitiesAndEmbedConfigExposeStandardIntegration() {
        CourseLectureService service = mock(CourseLectureService.class);
        ActorContextProvider actors = mock(ActorContextProvider.class);
        ActorContext actor = mock(ActorContext.class);
        when(actors.currentActor()).thenReturn(actor);

        @SuppressWarnings("unchecked")
        ObjectProvider<TtsService> tts = mock(ObjectProvider.class);

        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        CoursePublicationDTO course = new CoursePublicationDTO(
                "pub-1", "project-6", "version-6", 1, "课程", "信息技术", "teacher-6", "描述",
                PublicationStatus.PUBLISHED, "script-6", false, 3, 5, "/#/embed/fanya/pub-1", now, now);
        when(service.findPublishedCourse("pub-1")).thenReturn(Optional.of(course));

        FanyaIntegrationController controller = new FanyaIntegrationController(service, actors, tts);

        Map<String, Object> capabilities = controller.capabilities().data();
        assertEquals("A12", capabilities.get("standard"));
        List<?> endpoints = (List<?>) capabilities.get("endpoints");
        assertNotNull(endpoints);
        assertTrue(endpoints.size() >= 10, "expected at least 10 standard endpoints");

        FanyaIntegrationController.EmbedConfig embed = controller.config("pub-1").data();
        assertEquals("/#/embed/fanya/pub-1", embed.embedUrl());
        assertSame(course, embed.course());
        assertFalse(embed.allowCodeSandbox());
        assertTrue(embed.allowSpeech());
        assertTrue(embed.hasScript());
    }

    private CourseLectureService createService(InMemoryRepos repos,
                                               ProjectOwnershipChecker ownership,
                                               LessonSnapshotQueryService snapshots,
                                               LectureScriptGenerator generator,
                                               ObjectMapper mapper) {
        @SuppressWarnings("unchecked")
        ObjectProvider<TtsService> tts = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<TaskEventPublisher> events = mock(ObjectProvider.class);
        CourseLectureService service = new CourseLectureService(
                repos.publicationRepository,
                repos.scriptRepository,
                ownership,
                snapshots,
                generator,
                tts,
                events,
                mapper);
        services.add(service);
        return service;
    }

    private static ProjectOwnershipChecker ownership(String ownerId, String subject) {
        ProjectOwnershipChecker checker = mock(ProjectOwnershipChecker.class, RETURNS_DEEP_STUBS);
        var project = checker.requireOwnedProject("seed-project");
        when(project.ownerId()).thenReturn(ownerId);
        when(project.subject()).thenReturn(subject);
        when(checker.requireOwnedProject(anyString())).thenReturn(project);
        return checker;
    }

    private static LessonSnapshotDTO snapshot(String projectId, String versionId, int versionNo,
                                              String title, List<LessonBlockDTO> blocks) {
        LessonSnapshotDTO snapshot = mock(LessonSnapshotDTO.class);
        when(snapshot.projectId()).thenReturn(projectId);
        when(snapshot.versionId()).thenReturn(versionId);
        when(snapshot.versionNo()).thenReturn(versionNo);
        when(snapshot.title()).thenReturn(title);
        when(snapshot.blocks()).thenReturn(blocks);
        return snapshot;
    }

    private static LessonBlockDTO block(String id, BlockType type, String title,
                                        String markdown, List<String> citedChunkIds) {
        LessonBlockDTO block = mock(LessonBlockDTO.class);
        when(block.blockId()).thenReturn(id);
        when(block.blockType()).thenReturn(type);
        when(block.title()).thenReturn(title);
        when(block.markdownContent()).thenReturn(markdown);
        when(block.citedChunkIds()).thenReturn(citedChunkIds);
        when(block.terms()).thenReturn(List.of());
        return block;
    }

    private static LessonBlockDTO codeBlock(String id, String title, String source, List<Integer> breakpoints) {
        LessonBlockDTO block = mock(LessonBlockDTO.class, RETURNS_DEEP_STUBS);
        when(block.blockId()).thenReturn(id);
        when(block.blockType()).thenReturn(BlockType.CODE);
        when(block.title()).thenReturn(title);
        when(block.markdownContent()).thenReturn("看代码。");
        when(block.citedChunkIds()).thenReturn(List.of());
        when(block.terms()).thenReturn(List.of());
        var payload = block.codePayload();
        when(payload.sourceCode()).thenReturn(source);
        when(payload.suggestedBreakpoints()).thenReturn(breakpoints);
        when(block.codePayload()).thenReturn(payload);
        return block;
    }

    private static LectureScriptDTO script(String scriptId, String projectId, String versionId, int versionNo,
                                           String courseTitle, String subject, String status,
                                           List<LectureSegmentDTO> segments) {
        int totalMs = segments.stream().mapToInt(LectureSegmentDTO::estimatedDurationMs).sum();
        int totalSeconds = (totalMs + 999) / 1000;
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        return new LectureScriptDTO(scriptId, projectId, versionId, versionNo,
                courseTitle, subject, status, totalSeconds, segments, now, now);
    }

    private static LectureSegmentDTO segment(String segmentId, int index, String blockId, String blockType,
                                             String knowledgePoint, SegmentRole role, String title,
                                             String spokenText, List<String> citedChunkIds,
                                             String interactivePrompt, List<Integer> focusCodeLines) {
        var sentences = LectureScriptGenerator.splitSentences(segmentId, spokenText);
        int durationMs = sentences.stream().mapToInt(s -> s.estimatedDurationMs()).sum();
        return new LectureSegmentDTO(segmentId, index, blockId, blockType, knowledgePoint,
                role, title, spokenText.strip(), sentences, citedChunkIds,
                interactivePrompt, focusCodeLines, durationMs);
    }

    private static final class InMemoryRepos {
        final Map<String, LecturePublicationEntity> publications = new LinkedHashMap<>();
        final Map<String, LectureScriptEntity> scripts = new LinkedHashMap<>();
        final LecturePublicationRepository publicationRepository = mock(LecturePublicationRepository.class);
        final LectureScriptRepository scriptRepository = mock(LectureScriptRepository.class);

        InMemoryRepos() {
            when(publicationRepository.saveAndFlush(any(LecturePublicationEntity.class))).thenAnswer(inv -> {
                LecturePublicationEntity e = inv.getArgument(0);
                Instant now = Instant.now();
                if (e.getCreatedAt() == null) e.setCreatedAt(now);
                e.setUpdatedAt(now);
                publications.put(e.getPublicationId(), e);
                return e;
            });
            when(publicationRepository.findById(anyString())).thenAnswer(inv ->
                    Optional.ofNullable(publications.get((String) inv.getArgument(0))));
            when(publicationRepository.findByPublicationIdAndStatus(anyString(), anyString())).thenAnswer(inv -> {
                LecturePublicationEntity e = publications.get((String) inv.getArgument(0));
                return e != null && inv.getArgument(1).equals(e.getStatus()) ? Optional.of(e) : Optional.empty();
            });
            when(publicationRepository.findByVersionIdAndStatus(anyString(), anyString())).thenAnswer(inv ->
                    publications.values().stream()
                            .filter(e -> inv.getArgument(0).equals(e.getVersionId())
                                    && inv.getArgument(1).equals(e.getStatus())).toList());
            when(publicationRepository.findFirstByProjectIdAndVersionIdAndStatus(anyString(), anyString(), anyString()))
                    .thenAnswer(inv -> publications.values().stream()
                            .filter(e -> inv.getArgument(0).equals(e.getProjectId())
                                    && inv.getArgument(1).equals(e.getVersionId())
                                    && inv.getArgument(2).equals(e.getStatus())).findFirst());
            when(publicationRepository.findByProjectIdOrderByUpdatedAtDesc(anyString())).thenAnswer(inv ->
                    publications.values().stream()
                            .filter(e -> inv.getArgument(0).equals(e.getProjectId())).toList());
            when(publicationRepository.findByStatusOrderByPublishedAtDesc(anyString())).thenAnswer(inv ->
                    publications.values().stream()
                            .filter(e -> inv.getArgument(0).equals(e.getStatus())).toList());
            when(publicationRepository.existsByVersionIdAndStatus(anyString(), anyString())).thenAnswer(inv ->
                    publications.values().stream()
                            .anyMatch(e -> inv.getArgument(0).equals(e.getVersionId())
                                    && inv.getArgument(1).equals(e.getStatus())));

            when(scriptRepository.save(any(LectureScriptEntity.class))).thenAnswer(inv -> {
                LectureScriptEntity e = inv.getArgument(0);
                Instant now = Instant.now();
                if (e.getCreatedAt() == null) e.setCreatedAt(now);
                e.setUpdatedAt(now);
                scripts.put(e.getScriptId(), e);
                return e;
            });
            when(scriptRepository.findById(anyString())).thenAnswer(inv ->
                    Optional.ofNullable(scripts.get((String) inv.getArgument(0))));
            when(scriptRepository.findByProjectIdAndVersionIdOrderByUpdatedAtDesc(anyString(), anyString()))
                    .thenAnswer(inv -> scripts.values().stream()
                            .filter(e -> inv.getArgument(0).equals(e.getProjectId())
                                    && inv.getArgument(1).equals(e.getVersionId())).toList());
        }
    }
}
