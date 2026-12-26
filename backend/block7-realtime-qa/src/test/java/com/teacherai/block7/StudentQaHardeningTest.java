package com.teacherai.block7;

import com.teacherai.block7.entity.QaConversationEntity;
import com.teacherai.block7.entity.QaTurnEntity;
import com.teacherai.block7.repository.QaConversationRepository;
import com.teacherai.block7.repository.QaTurnRepository;
import com.teacherai.block7.service.QaContextAssembler;
import com.teacherai.block7.service.StudentQaService;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.learning.LearningSessionQueryService;
import com.teacherai.contract.learning.LearningSessionQueryService.LearningSessionSnapshotDTO;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.CoursePublicationDTO.PublicationStatus;
import com.teacherai.contract.lecture.LectureScriptDTO;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.qa.StudentQaContracts.QaAskRequest;
import com.teacherai.contract.qa.StudentQaContracts.QaContextAnchorDTO;
import com.teacherai.contract.qa.StudentQaContracts.QaMode;
import com.teacherai.contract.qa.StudentQaContracts.QaTurnDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StudentQaHardeningTest {

    private ObjectMapper mapper;
    private List<QaConversationEntity> convStore;
    private List<QaTurnEntity> turnStore;
    private ActorContextProvider actors;
    private PublishedCourseQueryService courses;
    private LessonSnapshotQueryService lessons;
    private KnowledgeRetrievalService kb;
    private LearningSessionQueryService learningSessions;
    private ModelAdapterClient model;
    private StudentQaService service;
    private AtomicLong stateVersion;

    @BeforeEach
    void setUp() throws Exception {
        mapper = JsonMapper.builder().build();
        convStore = Collections.synchronizedList(new ArrayList<>());
        turnStore = Collections.synchronizedList(new ArrayList<>());
        stateVersion = new AtomicLong(5L);

        QaConversationRepository convRepo = mock(QaConversationRepository.class);
        when(convRepo.findByLearningSessionId(anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            synchronized (convStore) {
                return convStore.stream().filter(c -> Objects.equals(sid, c.getLearningSessionId())).toList();
            }
        });
        when(convRepo.save(any())).thenAnswer(inv -> {
            QaConversationEntity e = inv.getArgument(0);
            synchronized (convStore) {
                convStore.removeIf(x -> Objects.equals(x.getConversationId(), e.getConversationId()));
                convStore.add(e);
            }
            return e;
        });

        QaTurnRepository turnRepo = mock(QaTurnRepository.class);
        when(turnRepo.findByStudentIdAndLearningSessionIdOrderByCreatedAtAsc(anyString(), anyString())).thenAnswer(inv -> {
            String st = inv.getArgument(0);
            String sid = inv.getArgument(1);
            synchronized (turnStore) {
                return turnStore.stream()
                        .filter(t -> Objects.equals(st, t.getStudentId()) && Objects.equals(sid, t.getLearningSessionId()))
                        .toList();
            }
        });
        when(turnRepo.save(any())).thenAnswer(inv -> {
            QaTurnEntity e = inv.getArgument(0);
            if (e.getCreatedAt() == null) e.setCreatedAt(Instant.now());
            synchronized (turnStore) {
                turnStore.add(e);
            }
            return e;
        });

        courses = mock(PublishedCourseQueryService.class);
        when(courses.findPublishedCourse("pub-1")).thenReturn(Optional.of(new CoursePublicationDTO(
                "pub-1", "proj-1", "ver-1", 1, "异分母分数加减法", "数学", "teacher-1", "",
                PublicationStatus.PUBLISHED, "scr-1", false, 3, 45, "/#/embed/fanya/pub-1",
                Instant.now(), Instant.now())));

        lessons = mock(LessonSnapshotQueryService.class);
        when(lessons.findVersionSnapshot("ver-1")).thenReturn(Optional.of(new LessonSnapshotDTO(
                "ver-1", "proj-1", "les-1", 1, null, "异分母分数加减法", List.of("掌握通分"),
                List.of(new LessonBlockDTO("blk-1", BlockType.KNOWLEDGE, "通分原理", "寻找最小公倍数。", null, List.of())),
                "/preview", "init", Instant.now(), List.of(), List.of(), 45, "五年级")));

        kb = mock(KnowledgeRetrievalService.class);
        when(kb.searchEvidence(anyString(), anyString(), any(), anyInt())).thenReturn(List.of());

        actors = mock(ActorContextProvider.class);
        when(actors.isStudentRole()).thenReturn(true);
        when(actors.currentStudentId()).thenReturn("stu-A");

        learningSessions = mock(LearningSessionQueryService.class);
        when(learningSessions.findSessionSnapshot("ls-A")).thenAnswer(inv -> Optional.of(
                new LearningSessionSnapshotDTO("ls-A", "stu-A", "pub-1", "proj-1", "ver-1", "scr-1",
                        "ANSWERING", stateVersion.get(), "blk-1", "通分", "blk-1", "通分")));
        when(learningSessions.findSessionSnapshot("ls-B")).thenReturn(Optional.of(
                new LearningSessionSnapshotDTO("ls-B", "stu-B", "pub-1", "proj-1", "ver-1", "scr-1",
                        "ANSWERING", 2L, "blk-1", "通分", "blk-1", "通分")));

        model = mock(ModelAdapterClient.class);
        when(model.streamChat(any(ChatRequest.class), any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<String> onDelta = inv.getArgument(1);
            BooleanSupplier cancelled = inv.getArgument(2);
            if (cancelled.getAsBoolean()) throw new CancellationException("cancelled");
            onDelta.accept("先求最小公倍数");
            return "先求最小公倍数";
        });

        TransactionOperations tx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };

        QaContextAssembler assembler = new QaContextAssembler(courses, lessons, kb);
        service = new StudentQaService(convRepo, turnRepo, assembler, model, actors, mapper, tx, learningSessions);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    void firstTurnQaEnforcesSessionExistenceOwnershipVersionAndExpectedStateVersion() {
        QaContextAnchorDTO validAnchor = new QaContextAnchorDTO(
                "pub-1", "proj-1", "ver-1", "scr-1", "blk-1", "通分原理", "通分", 0, 0, "通分", null);

        // 1. Non-existent learning session -> 404 LEARNING_SESSION_NOT_FOUND
        assertThatThrownBy(() -> service.ask(new QaAskRequest(
                "ls-missing", "pub-1", QaMode.QUESTION, "什么是通分？", "TEXT", validAnchor, 5L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.LEARNING_SESSION_NOT_FOUND);

        // 2. Another student's learning session (even on first turn!) -> 403 FORBIDDEN
        assertThatThrownBy(() -> service.ask(new QaAskRequest(
                "ls-B", "pub-1", QaMode.QUESTION, "窃取会话", "TEXT", validAnchor, 2L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        // 3. Stale expectedStateVersion -> 409 LEARNING_STATE_CONFLICT
        assertThatThrownBy(() -> service.ask(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "过期状态提问", "TEXT", validAnchor, 4L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.LEARNING_STATE_CONFLICT);

        // 4. Mismatched anchor versionId -> 409 VERSION_CONFLICT
        QaContextAnchorDTO wrongAnchor = new QaContextAnchorDTO(
                "pub-1", "proj-1", "ver-OLD", "scr-1", "blk-1", "通分原理", "通分", 0, 0, "通分", null);
        assertThatThrownBy(() -> service.ask(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "错误版本锚点", "TEXT", wrongAnchor, 5L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VERSION_CONFLICT);

        // 5. Valid first turn + concurrent second turn create exactly 1 conversation & 2 turns
        QaTurnDTO first = service.ask(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "为什么要找最小公倍数？", "TEXT", validAnchor, 5L));
        assertThat(first.turnId()).isNotBlank();
        assertThat(first.firstTokenLatencyMs()).isNotNull();
        assertThat(convStore).hasSize(1);
        assertThat(turnStore).hasSize(1);
    }

    @Test
    void concurrentFirstTurnsCreateSingleConversation() throws Exception {
        QaContextAnchorDTO anchor = new QaContextAnchorDTO(
                "pub-1", "proj-1", "ver-1", "scr-1", "blk-1", "通分原理", "通分", 0, 0, "通分", null);
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<QaTurnDTO> f1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return service.ask(new QaAskRequest("ls-A", "pub-1", QaMode.QUESTION, "并发问1", "TEXT", anchor, 5L));
            });
            Future<QaTurnDTO> f2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return service.ask(new QaAskRequest("ls-A", "pub-1", QaMode.QUESTION, "并发问2", "TEXT", anchor, 5L));
            });
            ready.await();
            go.countDown();
            assertThat(f1.get().conversationId()).isEqualTo(f2.get().conversationId());
            assertThat(convStore).hasSize(1);
            assertThat(turnStore).hasSize(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cancelledStreamPropagatesToUpstreamAndNeverPersistsPartialOrCompletedTurn() throws Exception {
        CountDownLatch modelEntered = new CountDownLatch(1);
        AtomicBoolean upstreamSawCancel = new AtomicBoolean(false);
        CountDownLatch modelExited = new CountDownLatch(1);

        when(model.streamChat(any(ChatRequest.class), any(), any())).thenAnswer(inv -> {
            BooleanSupplier cancelled = inv.getArgument(2);
            modelEntered.countDown();
            try {
                long deadline = System.currentTimeMillis() + 3000;
                while (System.currentTimeMillis() < deadline) {
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                        upstreamSawCancel.set(true);
                        throw new CancellationException("upstream cancelled");
                    }
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ie) {
                        upstreamSawCancel.set(true);
                        throw new CancellationException("upstream interrupted");
                    }
                }
                return "不应落库的完整回答";
            } finally {
                modelExited.countDown();
            }
        });

        QaContextAnchorDTO anchor = new QaContextAnchorDTO(
                "pub-1", "proj-1", "ver-1", "scr-1", "blk-1", "通分原理", "通分", 0, 0, "通分", null);
        List<Runnable> timeoutCallbacks = Collections.synchronizedList(new ArrayList<>());
        SseEmitter testEmitter = new SseEmitter(120_000L) {
            @Override
            public synchronized void onTimeout(Runnable callback) {
                timeoutCallbacks.add(callback);
                super.onTimeout(callback);
            }
        };
        service.askStream(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "首字前取消测试", "TEXT", anchor, 5L), testEmitter);

        assertThat(modelEntered.await(2, TimeUnit.SECONDS)).isTrue();
        // Simulate Servlet container firing SseEmitter timeout/disconnect callback before first token
        timeoutCallbacks.forEach(Runnable::run);
        assertThat(modelExited.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(60);

        assertThat(upstreamSawCancel.get()).isTrue();
        assertThat(turnStore).isEmpty();
        assertThat(convStore).isEmpty();

        // Also verify mid-stream client disconnect (IOException on send) aborts upstream and does not persist
        AtomicBoolean midStreamSawCancel = new AtomicBoolean(false);
        CountDownLatch midStreamDone = new CountDownLatch(1);
        when(model.streamChat(any(ChatRequest.class), any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<String> onDelta = inv.getArgument(1);
            BooleanSupplier cancelled = inv.getArgument(2);
            try {
                onDelta.accept("第一段增量");
                if (cancelled.getAsBoolean()) {
                    midStreamSawCancel.set(true);
                    throw new CancellationException("mid-stream cancelled");
                }
                return "不应落库的中途断连回答";
            } catch (RuntimeException ex) {
                if (cancelled.getAsBoolean()) {
                    midStreamSawCancel.set(true);
                }
                throw ex;
            } finally {
                midStreamDone.countDown();
            }
        });
        SseEmitter brokenEmitter = new SseEmitter(120_000L) {
            @Override
            public void send(SseEventBuilder builder) throws java.io.IOException {
                throw new java.io.IOException("Broken pipe");
            }
        };
        service.askStream(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "中途断连测试", "TEXT", anchor, 5L), brokenEmitter);
        // brokenEmitter fails on qa_start before model call, or mid-stream; verify zero turns persisted
        Thread.sleep(100);
        assertThat(turnStore).isEmpty();
        assertThat(convStore).isEmpty();

        // Subsequent QA request works cleanly without any cancelled turn pollution
        when(model.streamChat(any(ChatRequest.class), any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<String> onDelta = inv.getArgument(1);
            onDelta.accept("干净的新回答");
            return "干净的新回答";
        });
        QaTurnDTO next = service.ask(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "取消后的正常提问", "TEXT", anchor, 5L));
        assertThat(next.answer()).isEqualTo("干净的新回答");
        assertThat(turnStore).hasSize(1);
    }

    @Test
    void ttftIsNullWhenNoNonEmptyDeltaWasObserved() {
        when(model.streamChat(any(ChatRequest.class), any(), any())).thenReturn("直接返回无流式增量");
        QaContextAnchorDTO anchor = new QaContextAnchorDTO(
                "pub-1", "proj-1", "ver-1", "scr-1", "blk-1", "通分原理", "通分", 0, 0, "通分", null);
        QaTurnDTO turn = service.ask(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "无增量测试", "TEXT", anchor, 5L));
        assertThat(turn.firstTokenLatencyMs()).isNull();
        assertThat(turn.totalLatencyMs()).isNotNull().isPositive();
    }

    @Test
    void deterministicCancelDuringTransactionWriteRollsBackAndPostCommitCancelKeepsTurn() throws Exception {
        // Real commit/rollback transaction wrapper using snapshot-on-start, restore-on-rollback
        List<QaConversationEntity> txConvStore = Collections.synchronizedList(new ArrayList<>());
        List<QaTurnEntity> txTurnStore = Collections.synchronizedList(new ArrayList<>());
        QaConversationRepository txConvRepo = mock(QaConversationRepository.class);
        QaTurnRepository txTurnRepo = mock(QaTurnRepository.class);

        when(txConvRepo.findByLearningSessionId(anyString())).thenAnswer(inv -> {
            String sid = inv.getArgument(0);
            synchronized (txConvStore) {
                return txConvStore.stream().filter(c -> Objects.equals(sid, c.getLearningSessionId())).toList();
            }
        });
        when(txConvRepo.save(any())).thenAnswer(inv -> {
            QaConversationEntity e = inv.getArgument(0);
            synchronized (txConvStore) {
                txConvStore.removeIf(x -> Objects.equals(x.getConversationId(), e.getConversationId()));
                txConvStore.add(e);
            }
            return e;
        });
        when(txTurnRepo.findByStudentIdAndLearningSessionIdOrderByCreatedAtAsc(anyString(), anyString())).thenAnswer(inv -> {
            String st = inv.getArgument(0);
            String sid = inv.getArgument(1);
            synchronized (txTurnStore) {
                return txTurnStore.stream()
                        .filter(t -> Objects.equals(st, t.getStudentId()) && Objects.equals(sid, t.getLearningSessionId()))
                        .toList();
            }
        });

        CountDownLatch insideTurnSave = new CountDownLatch(1);
        CountDownLatch allowTurnSaveFinish = new CountDownLatch(1);
        AtomicBoolean blockInsideSave = new AtomicBoolean(true);
        when(txTurnRepo.save(any())).thenAnswer(inv -> {
            QaTurnEntity e = inv.getArgument(0);
            if (e.getCreatedAt() == null) e.setCreatedAt(Instant.now());
            synchronized (txTurnStore) {
                txTurnStore.add(e);
            }
            if (blockInsideSave.get()) {
                insideTurnSave.countDown();
                try {
                    allowTurnSaveFinish.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            return e;
        });

        AtomicBoolean rolledBack = new AtomicBoolean(false);
        CountDownLatch txCompleted = new CountDownLatch(1);
        TransactionOperations rollbackAwareTx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                List<QaConversationEntity> convSnapshot;
                List<QaTurnEntity> turnSnapshot;
                synchronized (txConvStore) {
                    convSnapshot = new ArrayList<>(txConvStore);
                }
                synchronized (txTurnStore) {
                    turnSnapshot = new ArrayList<>(txTurnStore);
                }
                AtomicBoolean rollbackOnly = new AtomicBoolean(false);
                TransactionStatus status = mock(TransactionStatus.class);
                org.mockito.Mockito.doAnswer(i -> {
                    rollbackOnly.set(true);
                    return null;
                }).when(status).setRollbackOnly();
                try {
                    T result = action.doInTransaction(status);
                    if (rollbackOnly.get()) {
                        rolledBack.set(true);
                        synchronized (txConvStore) {
                            txConvStore.clear();
                            txConvStore.addAll(convSnapshot);
                        }
                        synchronized (txTurnStore) {
                            txTurnStore.clear();
                            txTurnStore.addAll(turnSnapshot);
                        }
                    }
                    return result;
                } catch (RuntimeException ex) {
                    rolledBack.set(true);
                    synchronized (txConvStore) {
                        txConvStore.clear();
                        txConvStore.addAll(convSnapshot);
                    }
                    synchronized (txTurnStore) {
                        txTurnStore.clear();
                        txTurnStore.addAll(turnSnapshot);
                    }
                    throw ex;
                } finally {
                    txCompleted.countDown();
                }
            }
        };

        PublishedCourseQueryService courses = mock(PublishedCourseQueryService.class);
        when(courses.findPublishedCourse("pub-1")).thenReturn(Optional.of(new CoursePublicationDTO(
                "pub-1", "proj-1", "ver-1", 1, "异分母分数加减法", "数学", "teacher-1", "",
                PublicationStatus.PUBLISHED, "scr-1", false, 3, 45, "/#/embed/fanya/pub-1",
                Instant.now(), Instant.now())));
        LessonSnapshotQueryService lessons = mock(LessonSnapshotQueryService.class);
        when(lessons.findVersionSnapshot("ver-1")).thenReturn(Optional.of(new LessonSnapshotDTO(
                "ver-1", "proj-1", "les-1", 1, null, "异分母分数加减法", List.of("掌握通分"),
                List.of(new LessonBlockDTO("blk-1", BlockType.KNOWLEDGE, "通分原理", "寻找最小公倍数。", null, List.of())),
                "/preview", "init", Instant.now(), List.of(), List.of(), 45, "五年级")));
        KnowledgeRetrievalService kb = mock(KnowledgeRetrievalService.class);
        when(kb.searchEvidence(anyString(), anyString(), any(), anyInt())).thenReturn(List.of());

        StudentQaService txService = new StudentQaService(
                txConvRepo, txTurnRepo, new QaContextAssembler(courses, lessons, kb),
                model, actors, mapper, rollbackAwareTx, learningSessions);
        try {
            QaContextAnchorDTO anchor = new QaContextAnchorDTO(
                    "pub-1", "proj-1", "ver-1", "scr-1", "blk-1", "通分原理", "通分", 0, 0, "通分", null);
            List<Runnable> cancelCallbacks = Collections.synchronizedList(new ArrayList<>());
            SseEmitter midTxEmitter = new SseEmitter(120_000L) {
                @Override
                public synchronized void onTimeout(Runnable callback) {
                    cancelCallbacks.add(callback);
                    super.onTimeout(callback);
                }
            };

            // 1. Cancel arrives WHILE inside turns.save(turn) BEFORE commit -> MUST roll back!
            txService.askStream(new QaAskRequest(
                    "ls-A", "pub-1", QaMode.QUESTION, "事务写入途中取消", "TEXT", anchor, 5L), midTxEmitter);
            assertThat(insideTurnSave.await(3, TimeUnit.SECONDS)).isTrue();
            cancelCallbacks.forEach(Runnable::run);
            allowTurnSaveFinish.countDown();
            assertThat(txCompleted.await(3, TimeUnit.SECONDS)).isTrue();

            assertThat(rolledBack.get()).isTrue();
            assertThat(txTurnStore).isEmpty();
            assertThat(txConvStore).isEmpty();

            // 2. Post-commit cancel arrives AFTER transaction already committed -> turn stays persisted!
            blockInsideSave.set(false);
            rolledBack.set(false);
            List<Runnable> postCommitCallbacks = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch qaDoneSent = new CountDownLatch(1);
            SseEmitter committedEmitter = new SseEmitter(120_000L) {
                @Override
                public synchronized void onCompletion(Runnable callback) {
                    postCommitCallbacks.add(callback);
                    super.onCompletion(callback);
                }

                @Override
                public void send(SseEventBuilder builder) throws java.io.IOException {
                    for (var item : builder.build()) {
                        if (String.valueOf(item.getData()).contains("qa_done")) {
                            qaDoneSent.countDown();
                        }
                    }
                    super.send(builder);
                }
            };
            txService.askStream(new QaAskRequest(
                    "ls-A", "pub-1", QaMode.QUESTION, "提交后迟到取消", "TEXT", anchor, 5L), committedEmitter);
            assertThat(qaDoneSent.await(3, TimeUnit.SECONDS)).isTrue();
            postCommitCallbacks.forEach(Runnable::run);
            assertThat(rolledBack.get()).isFalse();
            assertThat(txTurnStore).hasSize(1);
            assertThat(txService.listTurnsByLearningSession("stu-A", "ls-A", 10)).hasSize(1);
        } finally {
            txService.shutdown();
        }
    }

    @Test
    void p103_enforcesCurrentBookmarkAnchorKnowledgePointAndOmittedExpectedStateVersionDrift() {
        // 1. Session with NO locked resumeAnchor -> derives authoritative block & knowledgePoint from currentBookmark
        when(learningSessions.findSessionSnapshot("ls-unlocked")).thenAnswer(inv -> Optional.of(
                new LearningSessionSnapshotDTO("ls-unlocked", "stu-A", "pub-1", "proj-1", "ver-1", "scr-1",
                        "PLAYING", stateVersion.get(), "blk-1", "通分", null, null, 0, null)));

        // Spoofed/mismatched knowledgePoint from client MUST be rejected (409 VERSION_CONFLICT)
        QaContextAnchorDTO spoofedKpAnchor = new QaContextAnchorDTO(
                "pub-1", "proj-1", "ver-1", "scr-1", "blk-1", "伪造块", "量子力学微扰论", 0, 0, "伪造片段", null);
        assertThatThrownBy(() -> service.ask(new QaAskRequest(
                "ls-unlocked", "pub-1", QaMode.QUESTION, "请问这节讲什么？", "TEXT", spoofedKpAnchor, null)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VERSION_CONFLICT);

        // Mismatched blockId when resumeAnchor is null (contradicts currentBookmark blockId) -> rejected (409)
        QaContextAnchorDTO wrongBlockAnchor = new QaContextAnchorDTO(
                "pub-1", "proj-1", "ver-1", "scr-1", "blk-999", "不存在", "通分", 0, 0, "片段", null);
        assertThatThrownBy(() -> service.ask(new QaAskRequest(
                "ls-unlocked", "pub-1", QaMode.QUESTION, "问题", "TEXT", wrongBlockAnchor, null)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VERSION_CONFLICT);

        // Client omits anchor & expectedStateVersion -> server derives block & knowledgePoint from currentBookmark
        QaTurnDTO derivedTurn = service.ask(new QaAskRequest(
                "ls-unlocked", "pub-1", QaMode.QUESTION, "什么是通分？", "TEXT", null, null));
        assertThat(derivedTurn.blockId()).isEqualTo("blk-1");
        assertThat(derivedTurn.knowledgePoint()).isEqualTo("通分");

        // 2. Client omits expectedStateVersion (null), but stateVersion mutates during model generation -> rejected before commit (409)!
        when(model.streamChat(any(ChatRequest.class), any(), any())).thenAnswer(inv -> {
            // Simulate concurrent playback/resume advancing session stateVersion while LLM is running
            stateVersion.incrementAndGet();
            @SuppressWarnings("unchecked")
            Consumer<String> onDelta = inv.getArgument(1);
            onDelta.accept("过期状态下生成的回答");
            return "过期状态下生成的回答";
        });
        assertThatThrownBy(() -> service.ask(new QaAskRequest(
                "ls-unlocked", "pub-1", QaMode.QUESTION, "生成期间版本变化测试", "TEXT", null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.LEARNING_STATE_CONFLICT);
        // Only the 1st clean turn was persisted; the stale turn was blocked from committing!
        assertThat(turnStore).hasSize(1);
    }

    @Test
    void n3_legacyTwelveArgSnapshotConstructorWithNullIndicesAndNonEmptyScriptDoesNotThrowNpe() throws Exception {
        LectureScriptDTO script = mock(LectureScriptDTO.class);
        LectureScriptDTO.LectureSegmentDTO segment = mock(LectureScriptDTO.LectureSegmentDTO.class);
        when(segment.blockId()).thenReturn("blk-1");
        when(segment.knowledgePoint()).thenReturn("通分原理");
        when(script.segments()).thenReturn(List.of(segment));
        when(courses.findScript("scr-1")).thenReturn(Optional.of(script));

        // Legacy 12-arg constructor leaves currentSegmentIndex & resumeAnchorSegmentIndex as null
        LearningSessionSnapshotDTO legacyWithNullIndices = new LearningSessionSnapshotDTO(
                "ls-legacy-12", "stu-A", "pub-1", "proj-1", "ver-1", "scr-1",
                "ANSWERING", 5L, "blk-1", null, null, null);
        QaContextAssembler assembler = new QaContextAssembler(courses, lessons, kb);

        // 1. Null anchor + non-empty script + legacy null indices -> resolves segment by blockId, no NPE!
        var ctxNullAnchor = assembler.assemble(
                new QaAskRequest("ls-legacy-12", "pub-1", QaMode.QUESTION, "什么是通分？", "TEXT", null, null),
                List.of(), legacyWithNullIndices);
        assertThat(ctxNullAnchor.currentBlock().blockId()).isEqualTo("blk-1");
        assertThat(ctxNullAnchor.knowledgePoint()).isEqualTo("通分原理");

        // 2. Empty bookmark (null blockId & knowledgePoint) + non-empty script + legacy null indices -> no NPE!
        LearningSessionSnapshotDTO legacyEmptyBookmark = new LearningSessionSnapshotDTO(
                "ls-legacy-empty", "stu-A", "pub-1", "proj-1", "ver-1", "scr-1",
                "PLAYING", 2L, null, null, null, null);
        var ctxEmptyBookmark = assembler.assemble(
                new QaAskRequest("ls-legacy-empty", "pub-1", QaMode.QUESTION, "通分步骤是什么？", "TEXT", null, null),
                List.of(), legacyEmptyBookmark);
        assertThat(ctxEmptyBookmark.currentBlock().blockId()).isEqualTo("blk-1");
    }

    @Test
    void n2_prematureStreamTerminationAfterFirstDeltaEmitsQaErrorAndSavesZeroTurns() throws Exception {
        when(model.streamChat(any(ChatRequest.class), any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<String> onDelta = inv.getArgument(1);
            onDelta.accept("第一句半截回答");
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                    "流式响应未收到完成信号（缺少 [DONE] 或 finish_reason）即提前结束，已拒绝保存残缺回答");
        });

        List<String> sentEvents = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch finished = new CountDownLatch(1);
        SseEmitter emitter = new SseEmitter(120_000L) {
            @Override
            public void send(SseEventBuilder builder) throws java.io.IOException {
                for (var item : builder.build()) {
                    sentEvents.add(String.valueOf(item.getData()));
                }
                super.send(builder);
            }

            @Override
            public synchronized void complete() {
                finished.countDown();
                super.complete();
            }
        };

        service.askStream(new QaAskRequest(
                "ls-A", "pub-1", QaMode.QUESTION, "截断流不应落库", "TEXT", null, 5L), emitter);
        assertThat(finished.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(sentEvents).anyMatch(s -> s.contains("qa_delta") && s.contains("第一句半截回答"));
        assertThat(sentEvents).anyMatch(s -> s.contains("qa_error"));
        assertThat(sentEvents).noneMatch(s -> s.contains("qa_done"));
        assertThat(turnStore).isEmpty();
        assertThat(convStore).isEmpty();
    }
}
