package com.teacherai.block7;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.teacherai.block7.entity.QaConversationEntity;
import com.teacherai.block7.entity.QaTurnEntity;
import com.teacherai.block7.repository.QaConversationRepository;
import com.teacherai.block7.repository.QaTurnRepository;
import com.teacherai.block7.service.QaContextAssembler;
import com.teacherai.block7.service.StudentQaService;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.qa.StudentQaContracts.QaAskRequest;
import com.teacherai.contract.qa.StudentQaContracts.QaMode;
import com.teacherai.contract.qa.StudentQaContracts.QaTurnDTO;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class RealtimeQaModuleTest {

    private static final String STUDENT_A = "student-A";
    private static final String STUDENT_B = "student-B";
    private static final String PUBLICATION_ID = "publication-1";
    private static final String PROJECT_ID = "project-1";
    private static final String VERSION_ID = "version-1";
    private static final String BLOCK_ID = "block-binary-search";
    private static final String KNOWLEDGE_POINT = "二分查找";

    private static final String BINARY_SEARCH_CODE = """
            while left <= right:
                mid = left + (right - left) // 2
                if nums[mid] < target:
                    left = mid + 1
                else:
                    right = mid - 1
            """;

    private ObjectMapper mapper;
    private PublishedCourseQueryService courses;
    private LessonSnapshotQueryService lessons;
    private KnowledgeRetrievalService retrieval;
    private QaConversationRepository conversations;
    private QaTurnRepository turns;
    private ModelAdapterClient model;
    private ActorContextProvider actors;
    private StudentQaService service;

    private List<QaConversationEntity> conversationStore;
    private List<QaTurnEntity> turnStore;
    private AtomicReference<ChatRequest> capturedChatRequest;
    private AtomicReference<String> generatedAnswer;
    private volatile CountDownLatch saveLatch;

    @BeforeEach
    void setUp() throws Exception {
        mapper = JsonMapper.builder().build();
        courses = mock(PublishedCourseQueryService.class);
        lessons = mock(LessonSnapshotQueryService.class);
        retrieval = mock(KnowledgeRetrievalService.class);
        conversations = mock(QaConversationRepository.class);
        turns = mock(QaTurnRepository.class);
        model = mock(ModelAdapterClient.class);
        actors = mock(ActorContextProvider.class);

        conversationStore = Collections.synchronizedList(new ArrayList<>());
        turnStore = Collections.synchronizedList(new ArrayList<>());
        capturedChatRequest = new AtomicReference<>();
        generatedAnswer = new AtomicReference<>("使用 left = mid + 1 可以排除已检查的 mid，避免区间不收缩陷入死循环。");
        saveLatch = null;

        when(conversations.findByLearningSessionId(anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            synchronized (conversationStore) {
                return conversationStore.stream()
                        .filter(c -> Objects.equals(sid, c.getLearningSessionId())).toList();
            }
        });
        when(conversations.save(any(QaConversationEntity.class))).thenAnswer(inv -> {
            QaConversationEntity e = inv.getArgument(0);
            synchronized (conversationStore) {
                conversationStore.removeIf(x -> Objects.equals(x.getConversationId(), e.getConversationId()));
                conversationStore.add(e);
            }
            return e;
        });
        when(turns.findByStudentIdAndLearningSessionIdOrderByCreatedAtAsc(anyString(), anyString()))
                .thenAnswer(inv -> {
                    String st = inv.getArgument(0);
                    String sid = inv.getArgument(1);
                    synchronized (turnStore) {
                        return turnStore.stream()
                                .filter(t -> Objects.equals(st, t.getStudentId())
                                        && Objects.equals(sid, t.getLearningSessionId()))
                                .sorted(Comparator.comparing(QaTurnEntity::getCreatedAt,
                                        Comparator.nullsLast(Comparator.naturalOrder())))
                                .toList();
                    }
                });
        when(turns.findByStudentIdAndTurnId(anyString(), anyString())).thenAnswer(inv -> {
            String st = inv.getArgument(0);
            String tid = inv.getArgument(1);
            synchronized (turnStore) {
                return turnStore.stream()
                        .filter(t -> Objects.equals(st, t.getStudentId()) && Objects.equals(tid, t.getTurnId()))
                        .findFirst();
            }
        });
        when(turns.save(any(QaTurnEntity.class))).thenAnswer(inv -> {
            QaTurnEntity e = inv.getArgument(0);
            if (e.getCreatedAt() == null) e.setCreatedAt(Instant.now());
            synchronized (turnStore) {
                turnStore.removeIf(x -> Objects.equals(x.getTurnId(), e.getTurnId()));
                turnStore.add(e);
            }
            CountDownLatch latch = saveLatch;
            if (latch != null) latch.countDown();
            return e;
        });

        when(actors.isStudentRole()).thenReturn(true);
        when(actors.currentStudentId()).thenReturn(STUDENT_A);

        when(model.streamChat(any(ChatRequest.class), any())).thenAnswer(inv -> {
            capturedChatRequest.set(inv.getArgument(0));
            @SuppressWarnings("unchecked")
            Consumer<String> onDelta = inv.getArgument(1);
            String answer = generatedAnswer.get();
            if (onDelta != null) onDelta.accept(answer);
            return answer;
        });

        TransactionOperations transactions = mock(TransactionOperations.class);
        doAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        }).when(transactions).execute(any());

        QaContextAssembler assembler = new QaContextAssembler(courses, lessons, retrieval);
        service = new StudentQaService(conversations, turns, assembler, model, actors, mapper, transactions);
    }

    @AfterEach
    void tearDown() {
        if (service != null) service.shutdown();
    }

    @Test
    void ask_midPlusOne_assemblesCodeAndRagEvidenceWithVerifiedCitations() throws Exception {
        givenPublishedCourseAndLesson(binarySearchBlock());
        when(retrieval.searchEvidence(eq(PROJECT_ID), anyString(), isNull(), eq(6)))
                .thenReturn(List.of(mockChunk("chunk-mid-plus-one",
                        "二分查找更新左边界时使用 mid + 1，可排除已经检查过的 mid 位置。", 0.92)));

        QaTurnDTO turn = service.ask(askRequest(PUBLICATION_ID, "session-basic", BLOCK_ID,
                KNOWLEDGE_POINT, QaMode.QUESTION, "为什么这里要使用mid+1？"));

        assertNotNull(turn);
        assertFalse(turn.evidenceInsufficient());
        assertEquals(2, turn.citations().size());
        String citationsJson = mapper.writeValueAsString(turn.citations());
        assertTrue(citationsJson.contains("KB_CHUNK"));
        assertTrue(citationsJson.contains("chunk-mid-plus-one"));
        assertTrue(citationsJson.contains("LESSON_BLOCK"));

        String chatJson = mapper.writeValueAsString(capturedChatRequest.get());
        assertTrue(chatJson.contains("left = mid + 1"));
        assertTrue(chatJson.contains("chunk-mid-plus-one"));
    }

    @Test
    void followUpModes_carryStudentHistoryWithoutTeacherSession() throws Exception {
        givenPublishedCourseAndLesson(binarySearchBlock());
        when(retrieval.searchEvidence(eq(PROJECT_ID), anyString(), isNull(), eq(6)))
                .thenReturn(List.of(mockChunk("chunk-mid", "二分查找使用 mid + 1 排除中点。", 0.90)));

        seedConversation("conv-1", "session-multi", STUDENT_A, 1);
        seedTurn("conv-1", STUDENT_A, "session-multi", "turn-1", QaMode.QUESTION,
                "为什么这里要使用mid+1？", "因为 mid 已检查过。", Instant.parse("2026-01-01T00:00:00Z"));

        Map<QaMode, String> modes = new LinkedHashMap<>();
        modes.put(QaMode.FOLLOW_UP, "那什么时候用 right = mid - 1？");
        modes.put(QaMode.EXAMPLE, "请结合 [1,3,5,7] 举例解释 mid+1");
        modes.put(QaMode.REPHRASE, "请换一种更通俗的方式讲解 mid+1");

        for (var e : modes.entrySet()) {
            generatedAnswer.set("模式回答-" + e.getKey().name());
            QaTurnDTO turn = service.ask(askRequest(PUBLICATION_ID, "session-multi", BLOCK_ID,
                    KNOWLEDGE_POINT, e.getKey(), e.getValue()));
            assertEquals(e.getKey(), turn.mode());
            String payload = mapper.writeValueAsString(capturedChatRequest.get());
            assertTrue(payload.contains("为什么这里要使用mid+1？"));
            assertTrue(payload.contains("模式：" + e.getKey().name()));
        }
    }

    @Test
    void evidenceInsufficient_degradesHonestlyWithoutFabricatingCitations() {
        givenPublishedCourseAndLesson(binarySearchBlock());
        when(retrieval.searchEvidence(eq(PROJECT_ID), anyString(), isNull(), eq(6))).thenReturn(List.of());

        QaTurnDTO turn = service.ask(askRequest(PUBLICATION_ID, "session-insuff", BLOCK_ID,
                KNOWLEDGE_POINT, QaMode.QUESTION, "量子纠缠中的贝尔不等式如何推导？"));

        assertTrue(turn.evidenceInsufficient());
        assertNotNull(turn.evidenceNotice());
        assertTrue(turn.evidenceNotice().contains("证据不足"));
        assertTrue(turn.citations().isEmpty());
    }

    @Test
    void crossStudentAccess_isForbidden() {
        seedConversation("conv-a", "session-A", STUDENT_A, 1);
        when(actors.currentStudentId()).thenReturn(STUDENT_B);

        BusinessException askErr = assertThrows(BusinessException.class, () -> service.ask(
                askRequest(PUBLICATION_ID, "session-A", BLOCK_ID, KNOWLEDGE_POINT, QaMode.QUESTION, "偷看")));
        assertEquals(ErrorCode.FORBIDDEN, askErr.getErrorCode());

        BusinessException listErr = assertThrows(BusinessException.class,
                () -> service.listMySessionTurns("session-A", 10));
        assertEquals(ErrorCode.FORBIDDEN, listErr.getErrorCode());
        verify(model, never()).streamChat(any(), any());
    }

    @Test
    void blankQuestionAndUnpublishedCourseAreRejected() {
        BusinessException blank = assertThrows(BusinessException.class, () -> service.ask(
                askRequest(PUBLICATION_ID, "s1", BLOCK_ID, KNOWLEDGE_POINT, QaMode.QUESTION, "   ")));
        assertEquals(ErrorCode.EMPTY_MESSAGE, blank.getErrorCode());

        when(courses.findPublishedCourse(PUBLICATION_ID)).thenReturn(Optional.empty());
        BusinessException unpub = assertThrows(BusinessException.class, () -> service.ask(
                askRequest(PUBLICATION_ID, "s2", BLOCK_ID, KNOWLEDGE_POINT, QaMode.QUESTION, "为什么用mid+1？")));
        assertEquals(ErrorCode.COURSE_NOT_PUBLISHED, unpub.getErrorCode());
    }

    @Test
    void askStream_returnsEmitterAndPersistsTurn() throws Exception {
        givenPublishedCourseAndLesson(binarySearchBlock());
        when(retrieval.searchEvidence(eq(PROJECT_ID), anyString(), isNull(), eq(6)))
                .thenReturn(List.of(mockChunk("chunk-stream", "二分查找使用 mid + 1 更新左边界。", 0.95)));

        CountDownLatch latch = new CountDownLatch(1);
        saveLatch = latch;
        generatedAnswer.set("流式答疑完成。");

        SseEmitter emitter = service.askStream(askRequest(PUBLICATION_ID, "session-stream", BLOCK_ID,
                KNOWLEDGE_POINT, QaMode.QUESTION, "为什么这里要使用mid+1？"));

        assertNotNull(emitter);
        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertEquals(1, turnStore.size());
        assertEquals("流式答疑完成。", turnStore.get(0).getAnswer());
    }

    private void givenPublishedCourseAndLesson(LessonBlockDTO block) {
        CoursePublicationDTO pub = mock(CoursePublicationDTO.class);
        when(pub.publicationId()).thenReturn(PUBLICATION_ID);
        when(pub.projectId()).thenReturn(PROJECT_ID);
        when(pub.versionId()).thenReturn(VERSION_ID);
        when(pub.courseTitle()).thenReturn("数据结构与算法");
        when(pub.status()).thenReturn(CoursePublicationDTO.PublicationStatus.PUBLISHED);
        when(courses.findPublishedCourse(PUBLICATION_ID)).thenReturn(Optional.of(pub));

        LessonSnapshotDTO snap = mock(LessonSnapshotDTO.class);
        when(snap.versionId()).thenReturn(VERSION_ID);
        when(snap.projectId()).thenReturn(PROJECT_ID);
        when(snap.blocks()).thenReturn(List.of(block));
        when(lessons.findVersionSnapshot(VERSION_ID)).thenReturn(Optional.of(snap));
    }

    private LessonBlockDTO binarySearchBlock() {
        LessonBlockDTO block = mock(LessonBlockDTO.class, Answers.RETURNS_DEEP_STUBS);
        when(block.blockId()).thenReturn(BLOCK_ID);
        when(block.title()).thenReturn("二分查找边界更新");
        when(block.sectionLabel()).thenReturn("循环不变量");
        when(block.markdownContent()).thenReturn("二分查找使用 left = mid + 1 排除中点。");
        var cp = block.codePayload();
        when(cp.sourceCode()).thenReturn(BINARY_SEARCH_CODE);
        when(block.codePayload()).thenReturn(cp);
        return block;
    }

    private EvidenceChunkDTO mockChunk(String id, String content, double score) {
        return new EvidenceChunkDTO(id, "mat-1", "算法讲义.pdf", 0, content, "P.12", score);
    }

    private QaAskRequest askRequest(String pubId, String sid, String blockId, String kp, QaMode mode, String q) {
        QaAskRequest req = mock(QaAskRequest.class, Answers.RETURNS_DEEP_STUBS);
        when(req.publicationId()).thenReturn(pubId);
        when(req.learningSessionId()).thenReturn(sid);
        when(req.mode()).thenReturn(mode);
        when(req.question()).thenReturn(q);
        when(req.inputType()).thenReturn("TEXT");
        var anchor = req.anchor();
        when(anchor.blockId()).thenReturn(blockId);
        when(anchor.knowledgePoint()).thenReturn(kp);
        when(anchor.spokenSnippet()).thenReturn("教师刚才讲到 left = mid + 1");
        when(req.anchor()).thenReturn(anchor);
        return req;
    }

    private void seedConversation(String cid, String sid, String studentId, int count) {
        QaConversationEntity c = new QaConversationEntity();
        c.setConversationId(cid);
        c.setLearningSessionId(sid);
        c.setStudentId(studentId);
        c.setPublicationId(PUBLICATION_ID);
        c.setProjectId(PROJECT_ID);
        c.setVersionId(VERSION_ID);
        c.setTurnCount(count);
        conversationStore.add(c);
    }

    private void seedTurn(String cid, String studentId, String sid, String tid, QaMode mode,
                          String q, String a, Instant ts) {
        QaTurnEntity t = new QaTurnEntity();
        t.setTurnId(tid);
        t.setConversationId(cid);
        t.setStudentId(studentId);
        t.setLearningSessionId(sid);
        t.setPublicationId(PUBLICATION_ID);
        t.setVersionId(VERSION_ID);
        t.setBlockId(BLOCK_ID);
        t.setKnowledgePoint(KNOWLEDGE_POINT);
        t.setMode(mode.name());
        t.setQuestion(q);
        t.setInputType("TEXT");
        t.setAnswer(a);
        t.setCitationsJson("[]");
        t.setEvidenceInsufficient(false);
        t.setCreatedAt(ts);
        turnStore.add(t);
    }
}
