package com.teacherai.block6;

import com.teacherai.block6.entity.LecturePublicationEntity;
import com.teacherai.block6.entity.LectureScriptEntity;
import com.teacherai.block6.repository.LecturePublicationRepository;
import com.teacherai.block6.repository.LectureScriptRepository;
import com.teacherai.block6.service.CourseLectureService;
import com.teacherai.block6.service.CourseLectureService.PublishCourseRequest;
import com.teacherai.block6.service.CourseLectureService.SegmentEditDTO;
import com.teacherai.block6.service.CourseLectureService.UpdateScriptRequest;
import com.teacherai.block6.service.LectureScriptGenerator;
import com.teacherai.contract.common.ProjectDTO;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.lecture.LectureScriptDTO;
import com.teacherai.contract.lecture.LectureScriptDTO.TimeAllocationDTO;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.tts.TtsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScriptImmutabilityAndDurationTest {

    private CourseLectureService service;

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    @Test
    void everPublishedScriptRemainsPermanentlyImmutableEvenAfterReplacementOrArchive() {
        ObjectMapper mapper = JsonMapper.builder().build();
        Map<String, LectureScriptEntity> scriptStore = new LinkedHashMap<>();
        Map<String, LecturePublicationEntity> pubStore = new LinkedHashMap<>();

        LectureScriptRepository scriptRepo = mock(LectureScriptRepository.class);
        when(scriptRepo.save(any())).thenAnswer(inv -> {
            LectureScriptEntity e = inv.getArgument(0);
            scriptStore.put(e.getScriptId(), e);
            return e;
        });
        when(scriptRepo.saveAndFlush(any())).thenAnswer(inv -> {
            LectureScriptEntity e = inv.getArgument(0);
            scriptStore.put(e.getScriptId(), e);
            return e;
        });
        when(scriptRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(scriptStore.get(inv.getArgument(0))));

        LecturePublicationRepository pubRepo = mock(LecturePublicationRepository.class);
        when(pubRepo.saveAndFlush(any())).thenAnswer(inv -> {
            LecturePublicationEntity p = inv.getArgument(0);
            pubStore.put(p.getPublicationId(), p);
            return p;
        });
        when(pubRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(pubStore.get(inv.getArgument(0))));
        when(pubRepo.findFirstByProjectIdAndVersionIdAndStatus(anyString(), anyString(), anyString())).thenAnswer(inv ->
                pubStore.values().stream()
                        .filter(p -> inv.getArgument(0).equals(p.getProjectId())
                                && inv.getArgument(1).equals(p.getVersionId())
                                && inv.getArgument(2).equals(p.getStatus()))
                        .findFirst());
        when(pubRepo.existsByActiveScriptId(anyString())).thenAnswer(inv ->
                pubStore.values().stream().anyMatch(p -> inv.getArgument(0).equals(p.getActiveScriptId())));

        ProjectOwnershipChecker ownership = mock(ProjectOwnershipChecker.class);
        when(ownership.requireOwnedProject("proj-1")).thenReturn(
                new ProjectDTO("proj-1", "分数加减法", "数学", "teacher-1", Instant.now(), Instant.now()));

        LessonSnapshotDTO snap = new LessonSnapshotDTO(
                "ver-1", "proj-1", "les-1", 1, null, "异分母分数加减法", List.of("掌握通分"),
                List.of(
                        new LessonBlockDTO("b1", BlockType.INTRO, "导入", "复习同分母分数。", null, List.of()),
                        new LessonBlockDTO("b2", BlockType.KNOWLEDGE, "通分", "用最小公倍数通分。", null, List.of()),
                        new LessonBlockDTO("b3", BlockType.SUMMARY, "总结", "总结通分步骤。", null, List.of())
                ), "/preview", "init", Instant.now(), List.of(), List.of(), 45, "五年级");
        LessonSnapshotQueryService snapshots = mock(LessonSnapshotQueryService.class);
        when(snapshots.findVersionSnapshot("ver-1")).thenReturn(Optional.of(snap));

        ModelAdapterClient model = mock(ModelAdapterClient.class);
        KnowledgeRetrievalService kb = mock(KnowledgeRetrievalService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<TtsService> tts = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<TaskEventPublisher> events = mock(ObjectProvider.class);

        service = new CourseLectureService(pubRepo, scriptRepo, ownership, snapshots,
                new LectureScriptGenerator(model, kb, mapper), tts, events, mapper);

        // 1. Generate script A & publish it
        LectureScriptDTO scriptA = service.generateScript("proj-1", "ver-1");
        String originalTitleA = scriptA.courseTitle();
        String originalFirstSpeechA = scriptA.segments().getFirst().spokenText();
        var pub1 = service.publishCourse(new PublishCourseRequest("proj-1", "ver-1", scriptA.scriptId(), null, "数学", null));
        assertThat(pub1.activeScriptId()).isEqualTo(scriptA.scriptId());

        // 2. Generate script B & publish B on same version (replacing A)
        LectureScriptDTO scriptB = service.generateScript("proj-1", "ver-1");
        var pub2 = service.publishCourse(new PublishCourseRequest("proj-1", "ver-1", scriptB.scriptId(), null, "数学", null));
        assertThat(pub2.activeScriptId()).isEqualTo(scriptB.scriptId());

        // 3. Edit historical script A (title-only, status-only, segments) -> EVERY edit clones a new DRAFT and keeps A intact!
        LectureScriptDTO editedTitle = service.updateScript(scriptA.scriptId(),
                new UpdateScriptRequest("篡改后的标题", null, null));
        assertThat(editedTitle.scriptId()).isNotEqualTo(scriptA.scriptId());
        assertThat(editedTitle.status()).isEqualTo("DRAFT");
        assertThat(editedTitle.sourceScriptId()).isEqualTo(scriptA.scriptId());

        LectureScriptDTO editedStatus = service.updateScript(scriptA.scriptId(),
                new UpdateScriptRequest(null, "ARCHIVED", null));
        assertThat(editedStatus.scriptId()).isNotEqualTo(scriptA.scriptId());
        assertThat(editedStatus.status()).isEqualTo("DRAFT");

        var firstSeg = scriptA.segments().getFirst();
        LectureScriptDTO editedSeg = service.updateScript(scriptA.scriptId(),
                new UpdateScriptRequest(null, null, List.of(new SegmentEditDTO(
                        firstSeg.segmentId(), firstSeg.blockId(), firstSeg.knowledgePoint(),
                        firstSeg.role().name(), firstSeg.title(), "全新的修改讲稿内容。", null, null, null))));
        assertThat(editedSeg.scriptId()).isNotEqualTo(scriptA.scriptId());
        assertThat(editedSeg.sourceScriptId()).isEqualTo(scriptA.scriptId());

        // 4. Archive publication and try editing B -> STILL immutable!
        service.archivePublication(pub2.publicationId());
        LectureScriptDTO editedAfterArchive = service.updateScript(scriptB.scriptId(),
                new UpdateScriptRequest("归档后改标题", null, null));
        assertThat(editedAfterArchive.scriptId()).isNotEqualTo(scriptB.scriptId());

        // 5. Verify original script A is completely untouched & active publication was not hijacked by drafts
        LectureScriptDTO reloadedA = service.findScript(scriptA.scriptId()).orElseThrow();
        assertThat(reloadedA.courseTitle()).isEqualTo(originalTitleA);
        assertThat(reloadedA.status()).isEqualTo("PUBLISHED");
        assertThat(reloadedA.segments().getFirst().spokenText()).isEqualTo(originalFirstSpeechA);
        assertThat(pubStore.get(pub2.publicationId()).getActiveScriptId()).isEqualTo(scriptB.scriptId());
    }

    @Test
    void durationCalibrationSupports30_40_45_60MinutesAndExplicitlyReports50MinOvertime() {
        ModelAdapterClient model = mock(ModelAdapterClient.class);
        KnowledgeRetrievalService kb = mock(KnowledgeRetrievalService.class);
        LectureScriptGenerator generator = new LectureScriptGenerator(model, kb, JsonMapper.builder().build());

        for (int duration : List.of(30, 40, 45, 60)) {
            LessonSnapshotDTO snap = new LessonSnapshotDTO(
                    "ver-" + duration, "proj-1", "les-" + duration, 1, null, "示例课 " + duration, List.of("目标"),
                    List.of(
                            new LessonBlockDTO("b1", BlockType.INTRO, "导入", "引入问题。", null, List.of()),
                            new LessonBlockDTO("b2", BlockType.KNOWLEDGE, "核心知识", "详细推导步骤与例题。", null, List.of()),
                            new LessonBlockDTO("b3", BlockType.EXERCISE, "练习", "课堂练习。", null, List.of()),
                            new LessonBlockDTO("b4", BlockType.SUMMARY, "总结", "课堂总结。", null, List.of())
                    ), "/preview", "init", Instant.now(), List.of(), List.of(), duration, "初中");
            LectureScriptDTO script = generator.generate(snap, "数学");
            TimeAllocationDTO alloc = script.timeAllocation();
            assertThat(alloc.totalMinutes()).isEqualTo(duration);
            assertThat(alloc.narrationMinutes() + alloc.interactionMinutes()
                    + alloc.practiceMinutes() + alloc.selfStudyMinutes()).isEqualTo(duration);
            assertThat(alloc.actualNarrationSeconds()).isEqualTo(script.totalEstimatedSeconds());
        }

        // 45-min course whose actual script narration is ~50 min (3000s): must flag overtime WITHOUT deleting content
        String longSpoken = "这是详细讲授内容，我们一步一步拆解异分母通分的原理与计算细节。".repeat(450); // ~13000 chars -> ~3000s (~50min)
        LessonSnapshotDTO overtimeSnap = new LessonSnapshotDTO(
                "ver-over", "proj-1", "les-over", 1, null, "超长讲稿课", List.of("目标"),
                List.of(
                        new LessonBlockDTO("b1", BlockType.INTRO, "导入", longSpoken, null, List.of()),
                        new LessonBlockDTO("b2", BlockType.SUMMARY, "总结", "课程总结。", null, List.of())
                ), "/preview", "init", Instant.now(), List.of(), List.of(), 45, "五年级");
        LectureScriptDTO overtimeScript = generator.generate(overtimeSnap, "数学");
        TimeAllocationDTO overtimeAlloc = overtimeScript.timeAllocation();
        assertThat(overtimeAlloc.totalMinutes()).isEqualTo(45);
        assertThat(overtimeAlloc.narrationMinutes() + overtimeAlloc.interactionMinutes()
                + overtimeAlloc.practiceMinutes() + overtimeAlloc.selfStudyMinutes()).isEqualTo(45);
        assertThat(overtimeAlloc.actualNarrationMinutes()).isGreaterThan(45);
        assertThat(overtimeAlloc.overtime()).isTrue();
        assertThat(overtimeAlloc.overtimeMinutes()).isEqualTo(overtimeAlloc.actualNarrationMinutes() - 45);
        assertThat(overtimeAlloc.adjustmentAdvice()).contains("超时").contains("未自动删除教学内容");
        assertThat(overtimeScript.segments()).hasSize(2);
    }
}
