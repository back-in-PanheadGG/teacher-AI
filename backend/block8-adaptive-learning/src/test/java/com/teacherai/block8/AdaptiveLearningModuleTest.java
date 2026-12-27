package com.teacherai.block8;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.teacherai.block8.service.AdaptiveLearningService;
import com.teacherai.block8.service.AdaptiveLearningService.*;
import com.teacherai.block8.service.UnderstandingAssessmentEngine;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.UserRole;
import com.teacherai.contract.learning.LearningContracts.*;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.CoursePublicationDTO.PublicationStatus;
import com.teacherai.contract.lecture.LectureScriptDTO;
import com.teacherai.contract.lecture.LectureScriptDTO.*;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.lesson.*;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.qa.StudentQaContracts.*;
import com.teacherai.contract.qa.StudentQaQueryService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        classes = AdaptiveLearningModuleTest.TestConfig.class,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:block8modtest;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "spring.datasource.driver-class-name=org.h2.Driver",
                "spring.datasource.username=sa",
                "spring.datasource.password=",
                "spring.jpa.hibernate.ddl-auto=create-drop"
        }
)
class AdaptiveLearningModuleTest {

    private static final AtomicReference<String> CURRENT_STUDENT = new AtomicReference<>("student-alice");
    private static final String PUB_ID = "pub-bin-01";
    private static final String VER_ID = "ver-bin-01";
    private static final String SCRIPT_ID = "scr-bin-01";

    @Configuration
    @EnableAutoConfiguration
    @EntityScan("com.teacherai.block8.entity")
    @EnableJpaRepositories("com.teacherai.block8.repository")
    @Import({AdaptiveLearningService.class, UnderstandingAssessmentEngine.class})
    static class TestConfig {
        @Bean
        ObjectMapper objectMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        ActorContextProvider actorContextProvider() {
            return new ActorContextProvider() {
                @Override
                public ActorContext currentActor() {
                    String s = CURRENT_STUDENT.get();
                    return new ActorContext(s, UserRole.STUDENT, "teacher-demo-01", s, null, null, false);
                }

                @Override
                public String currentTeacherId() {
                    return "teacher-demo-01";
                }

                @Override
                public String currentStudentId() {
                    return CURRENT_STUDENT.get();
                }

                @Override
                public boolean isStudentRole() {
                    return true;
                }
            };
        }

        @Bean
        PublishedCourseQueryService publishedCourseQueryService() {
            Instant now = Instant.now();
            CoursePublicationDTO pub = new CoursePublicationDTO(
                    PUB_ID, "proj-bin", VER_ID, 1, "二分查找算法精讲", "数据结构与算法",
                    "teacher-demo-01", "二分查找边界剖析", PublicationStatus.PUBLISHED,
                    SCRIPT_ID, true, 2, 10, "/#/embed/fanya/" + PUB_ID, now, now);

            LectureSegmentDTO seg0 = new LectureSegmentDTO(
                    "seg-0", 0, "blk-intro", "INTRO", "二分查找思想", SegmentRole.OPENING, "课程导入",
                    "欢迎学习二分查找。每次都能排除一半区间。",
                    List.of(new LectureSentenceDTO("s0-0", 0, "欢迎学习二分查找。", 2000),
                            new LectureSentenceDTO("s0-1", 1, "每次都能排除一半区间。", 2200)),
                    List.of(), null, List.of(), 4200);
            LectureSegmentDTO seg1 = new LectureSegmentDTO(
                    "seg-1", 1, "blk-code", "CODE", "二分查找边界 mid+1", SegmentRole.EXPLANATION, "核心代码剖析",
                    "先计算中点 mid。如果 nums[mid] < target，则令 left = mid + 1。",
                    List.of(new LectureSentenceDTO("s1-0", 0, "先计算中点 mid。", 1800),
                            new LectureSentenceDTO("s1-1", 1, "如果 nums[mid] < target，则令 left = mid + 1。", 3000)),
                    List.of("chunk-bin-1"), null, List.of(4), 4800);

            LectureScriptDTO script = new LectureScriptDTO(
                    SCRIPT_ID, "proj-bin", VER_ID, 1, "二分查找算法精讲", "数据结构与算法",
                    "APPROVED", 9, List.of(seg0, seg1), now, now);

            PublishedCourseQueryService mock = mock(PublishedCourseQueryService.class);
            when(mock.findPublishedCourse(PUB_ID)).thenReturn(Optional.of(pub));
            when(mock.findScript(SCRIPT_ID)).thenReturn(Optional.of(script));
            return mock;
        }

        @Bean
        LessonSnapshotQueryService lessonSnapshotQueryService() {
            CodePayloadDTO code = new CodePayloadDTO(
                    "python",
                    "def binary_search(nums, target):\n    left, right = 0, len(nums) - 1\n    while left <= right:\n        mid = (left + right) // 2\n        if nums[mid] < target:\n            left = mid + 1\n    return -1\n",
                    List.of(4, 6), List.of(), "python3 main.py");
            LessonBlockDTO b0 = new LessonBlockDTO("blk-intro", BlockType.INTRO, "课程导入", "介绍二分查找", null, List.of());
            LessonBlockDTO b1 = new LessonBlockDTO("blk-code", BlockType.CODE, "二分查找代码", "边界更新", code, List.of());
            LessonSnapshotDTO snap = new LessonSnapshotDTO(
                    VER_ID, "proj-bin", "lesson-bin", 1, null, "二分查找算法精讲",
                    List.of("掌握 mid+1 边界收缩"), List.of(b0, b1), "/api/versions/" + VER_ID + "/preview",
                    "v1", Instant.now(), List.of(), List.of());

            LessonSnapshotQueryService mock = mock(LessonSnapshotQueryService.class);
            when(mock.findVersionSnapshot(VER_ID)).thenReturn(Optional.of(snap));
            return mock;
        }

        @Bean
        StudentQaQueryService studentQaQueryService() {
            StudentQaQueryService mock = mock(StudentQaQueryService.class);
            when(mock.listTurnsByLearningSession(anyString(), anyString(), anyInt())).thenAnswer(inv -> List.of(
                    new QaTurnDTO("turn-1", "conv-1", inv.getArgument(1), inv.getArgument(0),
                            PUB_ID, VER_ID, "blk-code", "二分查找边界 mid+1", QaMode.QUESTION,
                            "为什么这里要使用mid+1？", "TEXT", "因为 mid 已检查过，用 mid+1 可防止死循环。",
                            List.of(), false, null, Instant.now())));
            return mock;
        }

        @Bean
        ModelAdapterClient modelAdapterClient() {
            ModelAdapterClient mock = mock(ModelAdapterClient.class);
            when(mock.generateStructured(any(), any())).thenThrow(new RuntimeException("offline-deterministic"));
            return mock;
        }
    }

    @Autowired
    private AdaptiveLearningService service;

    @BeforeEach
    void resetActor() {
        CURRENT_STUDENT.set("student-alice");
    }

    @Test
    void fullSevenStateLifecycleWithAnchorPreservationQuizAndGuard() {
        // 1. Start session -> IDLE -> PLAYING
        LearningSessionDTO s0 = service.startOrResume(new StartSessionRequest(PUB_ID, true));
        assertEquals(LearningState.IDLE, s0.state());
        assertEquals(2, s0.masteryList().size());

        LearningSessionDTO playing = service.playback(s0.sessionId(),
                new PlaybackActionRequest("PLAY", null, 1.25, null, s0.stateVersion()));
        assertEquals(LearningState.PLAYING, playing.state());

        // Move to segment 1 sentence 1 (binary search mid+1)
        PlaybackBookmarkDTO codeSpot = new PlaybackBookmarkDTO(
                VER_ID, SCRIPT_ID, "blk-code", "二分查找边界 mid+1", 1, 1, 1450, 1.25);
        LearningSessionDTO paused = service.playback(s0.sessionId(),
                new PlaybackActionRequest("PAUSE", codeSpot, 1.25, null, playing.stateVersion()));
        assertEquals(LearningState.PAUSED, paused.state());

        // 2. Interrupt -> ANSWERING, lock exact resumeAnchor
        LearningSessionDTO answering = service.interrupt(s0.sessionId(),
                new InterruptRequest(codeSpot, "为什么这里要使用mid+1？", paused.stateVersion()));
        assertEquals(LearningState.ANSWERING, answering.state());
        assertEquals(codeSpot, answering.resumeAnchor());

        // 3. Stale optimistic stateVersion rejected with 40904
        BusinessException conflict = assertThrows(BusinessException.class, () ->
                service.assess(s0.sessionId(), new AssessRequest(null, "还是没懂", "NOT_UNDERSTOOD", paused.stateVersion())));
        assertEquals(ErrorCode.LEARNING_STATE_CONFLICT, conflict.getErrorCode());

        // 4. Assess NOT_UNDERSTOOD -> SUPPLEMENTING (round 1, PREREQUISITE_AND_QUIZ with interactive miniQuiz)
        LearningSessionDTO supp1 = service.assess(s0.sessionId(),
                new AssessRequest(null, "还是没懂为什么不能写left=mid", "NOT_UNDERSTOOD", answering.stateVersion()));
        assertEquals(LearningState.SUPPLEMENTING, supp1.state());
        assertEquals(1, supp1.supplementRound());
        assertNotNull(supp1.activeSupplement());
        assertEquals(SupplementStrategy.PREREQUISITE_AND_QUIZ, supp1.activeSupplement().strategy());
        assertNotNull(supp1.activeSupplement().miniQuiz());

        // 5. Follow-up interrupt during supplement MUST preserve original resumeAnchor!
        LearningSessionDTO reAnswering = service.interrupt(s0.sessionId(),
                new InterruptRequest(
                        new PlaybackBookmarkDTO(VER_ID, SCRIPT_ID, "blk-intro", "二分查找思想", 0, 0, 0, 1.0),
                        "再举个例子", supp1.stateVersion()));
        assertEquals(codeSpot, reAnswering.resumeAnchor(), "多轮追问不得覆盖原始讲授锚点");

        // 6. Round 2 PARTIAL supplement -> EXAMPLE_AND_SIMPLIFY
        LearningSessionDTO supp2 = service.assess(s0.sessionId(),
                new AssessRequest(null, "有点懂但想看例子", "PARTIAL", reAnswering.stateVersion()));
        assertEquals(LearningState.SUPPLEMENTING, supp2.state());
        assertEquals(2, supp2.supplementRound());
        assertFalse(supp2.activeSupplement().guardReached());

        // 7. Round 3 hits anti-infinite-supplement guard -> FORCE_CONTINUE_GUARD -> RESUMING
        LearningSessionDTO guarded = service.assess(s0.sessionId(),
                new AssessRequest(null, "还是不太明白", "NOT_UNDERSTOOD", supp2.stateVersion()));
        assertEquals(LearningState.RESUMING, guarded.state());
        assertTrue(guarded.activeSupplement().guardReached());
        assertEquals(SupplementStrategy.FORCE_CONTINUE_GUARD, guarded.activeSupplement().strategy());

        // 8. Resume -> PLAYING at EXACT saved resumeAnchor + natural transition bridge
        LearningSessionDTO resumed = service.resume(s0.sessionId(),
                new ResumeRequest(false, false, guarded.stateVersion()));
        assertEquals(LearningState.PLAYING, resumed.state());
        assertEquals(codeSpot, resumed.currentBookmark());
        assertNull(resumed.resumeAnchor());
        assertNotNull(resumed.resumeBridgeText());
        assertFalse(resumed.resumeBridgeText().isBlank());

        // 9. Refresh recovery returns exact persisted state & bookmark
        LearningSessionDTO recovered = service.startOrResume(new StartSessionRequest(PUB_ID, false));
        assertEquals(resumed.sessionId(), recovered.sessionId());
        assertEquals(codeSpot, recovered.currentBookmark());
        assertEquals(resumed.stateVersion(), recovered.stateVersion());

        // 10. Cross-student isolation: student-bob cannot read or mutate student-alice's session
        CURRENT_STUDENT.set("student-bob");
        BusinessException forbidden = assertThrows(BusinessException.class, () -> service.get(resumed.sessionId()));
        assertEquals(ErrorCode.FORBIDDEN, forbidden.getErrorCode());
    }

    @Test
    void miniQuizCorrectAnswerUpdatesMasteryAndTransitionsToResuming() {
        LearningSessionDTO s = service.startOrResume(new StartSessionRequest(PUB_ID, true));
        LearningSessionDTO playing = service.playback(s.sessionId(),
                new PlaybackActionRequest("PLAY", null, 1.0, null, s.stateVersion()));
        PlaybackBookmarkDTO spot = new PlaybackBookmarkDTO(
                VER_ID, SCRIPT_ID, "blk-code", "二分查找边界 mid+1", 1, 0, 500, 1.0);
        LearningSessionDTO ans = service.interrupt(s.sessionId(),
                new InterruptRequest(spot, "为什么用mid+1？", playing.stateVersion()));
        LearningSessionDTO supp = service.assess(s.sessionId(),
                new AssessRequest(null, "不懂", "NOT_UNDERSTOOD", ans.stateVersion()));
        MiniQuizDTO quiz = supp.activeSupplement().miniQuiz();
        assertNotNull(quiz);

        assertNull(quiz.correctKey());
        assertNull(quiz.explanation());
        var wrong = service.submitQuiz(s.sessionId(),
                new QuizSubmitRequest(quiz.quizId(), "blk-code", "A", supp.stateVersion()));
        assertFalse(wrong.correct());
        assertEquals(LearningState.SUPPLEMENTING, wrong.session().state());
        assertNull(wrong.session().activeSupplement().miniQuiz().correctKey());
        assertTrue(wrong.session().masteryList().stream()
                .anyMatch(m -> "blk-code".equals(m.blockId()) && m.status() == MasteryStatus.NEEDS_REVIEW));

        QuizSubmitResponse resp = service.submitQuiz(s.sessionId(),
                new QuizSubmitRequest(quiz.quizId(), "blk-code", "B", wrong.session().stateVersion()));
        assertTrue(resp.correct());
        assertTrue(resp.recommendedResume());
        assertEquals(LearningState.RESUMING, resp.session().state());
        assertTrue(resp.session().masteryList().stream()
                .anyMatch(m -> "blk-code".equals(m.blockId())
                        && m.status() == MasteryStatus.MASTERED
                        && m.quizCorrect() == 1));
    }
}
