package com.teacherai.block7.service;

import com.teacherai.block7.entity.QaConversationEntity;
import com.teacherai.block7.entity.QaTurnEntity;
import com.teacherai.block7.repository.QaConversationRepository;
import com.teacherai.block7.repository.QaTurnRepository;
import com.teacherai.block7.service.QaContextAssembler.AssembledQaContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.SpeechTextNormalizer;
import com.teacherai.contract.learning.LearningSessionQueryService;
import com.teacherai.contract.learning.LearningSessionQueryService.LearningSessionSnapshotDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.qa.StudentQaContracts.*;
import com.teacherai.contract.qa.StudentQaQueryService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

@Service
public class StudentQaService implements StudentQaQueryService {
    private static final Logger log = LoggerFactory.getLogger(StudentQaService.class);
    private final QaConversationRepository conversations;
    private final QaTurnRepository turns;
    private final QaContextAssembler assembler;
    private final ModelAdapterClient model;
    private final ActorContextProvider actors;
    private final ObjectMapper mapper;
    private final TransactionOperations transactions;
    private final ObjectProvider<LearningSessionQueryService> learningSessionProvider;
    private final LearningSessionQueryService directLearningSessionService;
    private final boolean requireLearningSessionBinding;
    private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    private final Object[] sessionLocks = IntStream.range(0, 128).mapToObj(i -> new Object()).toArray();

    public StudentQaService(QaConversationRepository conversations, QaTurnRepository turns,
                            QaContextAssembler assembler, ModelAdapterClient model, ActorContextProvider actors,
                            ObjectMapper mapper, TransactionOperations transactions) {
        this(conversations, turns, assembler, model, actors, mapper, transactions, null, null, false);
    }

    public StudentQaService(QaConversationRepository conversations, QaTurnRepository turns,
                            QaContextAssembler assembler, ModelAdapterClient model, ActorContextProvider actors,
                            ObjectMapper mapper, TransactionOperations transactions,
                            LearningSessionQueryService learningSessionService) {
        this(conversations, turns, assembler, model, actors, mapper, transactions, null, learningSessionService, true);
    }

    @Autowired
    public StudentQaService(QaConversationRepository conversations, QaTurnRepository turns,
                            QaContextAssembler assembler, ModelAdapterClient model, ActorContextProvider actors,
                            ObjectMapper mapper, TransactionOperations transactions,
                            ObjectProvider<LearningSessionQueryService> learningSessionProvider) {
        this(conversations, turns, assembler, model, actors, mapper, transactions, learningSessionProvider, null, true);
    }

    private StudentQaService(QaConversationRepository conversations, QaTurnRepository turns,
                             QaContextAssembler assembler, ModelAdapterClient model, ActorContextProvider actors,
                             ObjectMapper mapper, TransactionOperations transactions,
                             ObjectProvider<LearningSessionQueryService> learningSessionProvider,
                             LearningSessionQueryService directLearningSessionService,
                             boolean requireLearningSessionBinding) {
        this.conversations = conversations;
        this.turns = turns;
        this.assembler = assembler;
        this.model = model;
        this.actors = actors;
        this.mapper = mapper;
        this.transactions = transactions;
        this.learningSessionProvider = learningSessionProvider;
        this.directLearningSessionService = directLearningSessionService;
        this.requireLearningSessionBinding = requireLearningSessionBinding;
        executor.setThreadNamePrefix("student-qa-");
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(128);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(90);
        executor.initialize();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }

    private record Pending(String studentId, String turnId, QaAskRequest request,
                           AssembledQaContext context, Long baselineStateVersion) {}

    private String currentStudent() {
        String student = actors.currentStudentId();
        if (!actors.isStudentRole() || !StringUtils.hasText(student)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return student;
    }

    private LearningSessionQueryService resolveLearningSessions() {
        if (directLearningSessionService != null) {
            return directLearningSessionService;
        }
        return learningSessionProvider == null ? null : learningSessionProvider.getIfAvailable();
    }

    private LearningSessionSnapshotDTO verifyLearningSessionBinding(String student,
                                                                    String learningSessionId,
                                                                    String publicationId,
                                                                    Long expectedStateVersion,
                                                                    QaContextAnchorDTO anchor,
                                                                    String resolvedVersionId,
                                                                    String resolvedBlockId) {
        LearningSessionQueryService query = resolveLearningSessions();
        if (query == null) {
            if (requireLearningSessionBinding) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "学习会话校验服务不可用，拒绝未绑定答疑请求");
            }
            return null;
        }
        LearningSessionSnapshotDTO ls = query.findSessionSnapshot(learningSessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.LEARNING_SESSION_NOT_FOUND, "学习会话不存在"));
        if (!Objects.equals(student, ls.studentId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权向其他学生的学习会话发起答疑");
        }
        if (StringUtils.hasText(publicationId) && !Objects.equals(publicationId, ls.publicationId())) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "答疑请求的发布课程与学习会话不一致");
        }
        if (StringUtils.hasText(resolvedVersionId) && !Objects.equals(resolvedVersionId, ls.versionId())) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "答疑请求的课件版本与学习会话不一致");
        }
        if (expectedStateVersion != null && expectedStateVersion != ls.stateVersion()) {
            throw new BusinessException(ErrorCode.LEARNING_STATE_CONFLICT, "学习会话状态已更新，请刷新后再提问");
        }
        if (anchor != null) {
            if (StringUtils.hasText(anchor.publicationId()) && !Objects.equals(anchor.publicationId(), ls.publicationId())) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "讲授锚点的发布 ID 与学习会话不一致");
            }
            if (StringUtils.hasText(anchor.projectId()) && !Objects.equals(anchor.projectId(), ls.projectId())) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "讲授锚点的项目 ID 与学习会话不一致");
            }
            if (StringUtils.hasText(anchor.versionId()) && !Objects.equals(anchor.versionId(), ls.versionId())) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "讲授锚点的版本 ID 与学习会话不一致");
            }
            if (StringUtils.hasText(anchor.scriptId()) && !Objects.equals(anchor.scriptId(), ls.scriptId())) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "讲授锚点的脚本 ID 与学习会话不一致");
            }
            String expectedBlockId = StringUtils.hasText(ls.resumeAnchorBlockId())
                    ? ls.resumeAnchorBlockId()
                    : ls.currentBlockId();
            if (StringUtils.hasText(anchor.blockId())
                    && StringUtils.hasText(expectedBlockId)
                    && !Objects.equals(anchor.blockId(), expectedBlockId)) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "讲授锚点块与当前学习位置或锁定锚点不一致");
            }
            Integer expectedSegIdx = ls.resumeAnchorSegmentIndex() != null
                    ? ls.resumeAnchorSegmentIndex()
                    : ls.currentSegmentIndex();
            if (anchor.segmentIndex() < 0) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "讲授分段索引非法");
            }
            boolean explicitSeg = anchor.segmentIndex() > 0 || StringUtils.hasText(anchor.blockId());
            if (explicitSeg && expectedSegIdx != null && anchor.segmentIndex() != expectedSegIdx) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT, "讲授分段索引与当前学习位置或锁定锚点不一致");
            }
        }
        String authoritativeBlockId = StringUtils.hasText(ls.resumeAnchorBlockId())
                ? ls.resumeAnchorBlockId()
                : ls.currentBlockId();
        if (StringUtils.hasText(resolvedBlockId)
                && StringUtils.hasText(authoritativeBlockId)
                && !Objects.equals(resolvedBlockId, authoritativeBlockId)) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "答疑目标课件块与当前学习锚点不一致");
        }
        return ls;
    }

    private Pending prepare(QaAskRequest req) {
        String student = currentStudent();
        if (req == null || !StringUtils.hasText(req.question())) {
            throw new BusinessException(ErrorCode.EMPTY_MESSAGE);
        }
        String session = req.learningSessionId();
        var conversation = ownedConversation(student, session);
        if (conversation.isPresent() && !Objects.equals(conversation.get().getPublicationId(), req.publicationId())) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT);
        }
        // 首次与多轮答疑均必须先核验学习会话归属、发布版本、状态版本与锚点一致性；
        // 即便旧客户端未传 expectedStateVersion，也捕获请求启动时的服务端真实版本，在落库前复核防止陈旧提交
        LearningSessionSnapshotDTO ls = verifyLearningSessionBinding(student, session, req.publicationId(),
                req.expectedStateVersion(), req.anchor(), null, null);
        Long baselineVersion = req.expectedStateVersion() != null
                ? req.expectedStateVersion()
                : (ls != null ? ls.stateVersion() : null);
        var context = assembler.assemble(req, history(student, session, 6), ls);
        verifyLearningSessionBinding(student, session, req.publicationId(), baselineVersion,
                req.anchor(), context.publication().versionId(), context.currentBlock().blockId());
        checkVersion(conversation, context);
        return new Pending(student, UUID.randomUUID().toString(), req, context, baselineVersion);
    }

    private Optional<QaConversationEntity> ownedConversation(String student, String session) {
        if (!StringUtils.hasText(session)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        var matches = conversations.findByLearningSessionId(session);
        if (matches.stream().anyMatch(c -> !Objects.equals(student, c.getStudentId()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权访问其他学生的答疑记录");
        }
        return matches.stream().findFirst();
    }

    private void checkVersion(Optional<QaConversationEntity> existing, AssembledQaContext ctx) {
        existing.ifPresent(c -> {
            if (!Objects.equals(c.getPublicationId(), ctx.publication().publicationId())
                    || !Objects.equals(c.getVersionId(), ctx.publication().versionId())) {
                throw new BusinessException(ErrorCode.VERSION_CONFLICT);
            }
        });
    }

    /**
     * 单次答疑请求生命周期协调器，明确取消与事务提交的原子边界：
     * <ul>
     *     <li>在进入提交门闩（beforeCommit）前任何时刻收到取消，均阻止提交并回滚事务；</li>
     *     <li>一旦跨过提交门闩并标记为 COMMITTED，后续迟到的取消回调不再修改提交结果。</li>
     * </ul>
     */
    private static final class RequestLifecycle {
        private enum State { ACTIVE, CANCELLED, COMMITTED, FAILED }

        private State state = State.ACTIVE;
        private final AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        private final AtomicReference<Thread> workerThread = new AtomicReference<>();

        void attachWorker(Thread thread) {
            workerThread.set(thread);
            if (isCancelled() && thread != null) {
                thread.interrupt();
            }
        }

        void detachWorker() {
            workerThread.set(null);
        }

        boolean isCancelled() {
            return cancelledFlag.get();
        }

        synchronized boolean isCommitted() {
            return state == State.COMMITTED;
        }

        synchronized boolean requestCancel() {
            if (state == State.COMMITTED || state == State.FAILED) {
                return false;
            }
            state = State.CANCELLED;
            cancelledFlag.set(true);
            Thread active = workerThread.get();
            if (active != null) {
                active.interrupt();
            }
            return true;
        }

        synchronized void markFailed() {
            if (state == State.ACTIVE) {
                state = State.FAILED;
            }
        }

        synchronized void enterCommitOrThrow() {
            if (state == State.CANCELLED || cancelledFlag.get()) {
                throw new CancellationException("答疑在事务提交前已取消，回滚落库");
            }
            state = State.COMMITTED;
            // 提交临界区之后忽略迟到取消，同时清除可能残余的中断标志以防破坏正常提交返回
            Thread.interrupted();
        }

        synchronized void rollbackCommittedIfNeeded() {
            if (state == State.COMMITTED) {
                state = State.FAILED;
            }
        }
    }

    public QaTurnDTO ask(QaAskRequest req) {
        return answer(prepare(req), delta -> {}, new RequestLifecycle());
    }

    public SseEmitter askStream(QaAskRequest req) {
        return askStream(req, new SseEmitter(120_000L));
    }

    public SseEmitter askStream(QaAskRequest req, SseEmitter emitter) {
        Pending pending = prepare(req);
        RequestLifecycle lifecycle = new RequestLifecycle();
        var emitterClosed = new AtomicBoolean(false);

        emitter.onCompletion(lifecycle::requestCancel);
        emitter.onTimeout(() -> {
            lifecycle.requestCancel();
            completeEmitterOnce(emitter, emitterClosed);
        });
        emitter.onError(err -> {
            lifecycle.requestCancel();
            emitterClosed.set(true);
        });
        try {
            executor.execute(() -> {
                lifecycle.attachWorker(Thread.currentThread());
                try {
                    stream(pending, emitter, lifecycle, emitterClosed);
                } finally {
                    lifecycle.detachWorker();
                    Thread.interrupted(); // clear interrupt status before returning pooled thread
                }
            });
        } catch (TaskRejectedException ex) {
            fail(emitter, pending.turnId(), ex, lifecycle, emitterClosed);
        }
        return emitter;
    }

    private record CitationEvent(String eventType, String turnId, List<QaCitationDTO> citations,
                                 boolean evidenceInsufficient, String evidenceNotice) {}

    private void stream(Pending pending,
                        SseEmitter emitter,
                        RequestLifecycle lifecycle,
                        AtomicBoolean emitterClosed) {
        String id = pending.turnId();
        var ctx = pending.context();
        try {
            sendEvent(emitter, "qa_start", new QaStreamEventDTO("qa_start", id, null, null, "开始生成回答"), lifecycle);
            sendEvent(emitter, "qa_citations", new CitationEvent("qa_citations", id, ctx.verifiedCitations(),
                    ctx.evidenceInsufficient(), ctx.evidenceNotice()), lifecycle);
            var turn = answer(pending, delta -> {
                if (lifecycle.isCancelled()) {
                    throw new CancellationException("SSE 流已取消");
                }
                sendEvent(emitter, "qa_delta", new QaStreamEventDTO("qa_delta", id, delta, null, null), lifecycle);
            }, lifecycle);
            if (turn != null && lifecycle.isCommitted()) {
                try {
                    if (!emitterClosed.get()) {
                        emitter.send(SseEmitter.event().name("qa_done").data(
                                new QaStreamEventDTO("qa_done", id, null, turn, null,
                                        turn.firstTokenLatencyMs(), turn.totalLatencyMs())));
                    }
                } catch (IOException | IllegalStateException disconnectedAfterCommit) {
                    log.debug("答疑已提交但推送 qa_done 时连接已断开 turnId={}", id);
                } finally {
                    completeEmitterOnce(emitter, emitterClosed);
                }
            }
        } catch (CancellationException ex) {
            lifecycle.requestCancel();
            log.debug("答疑流已取消且未持久化 turnId={}", id);
            completeEmitterOnce(emitter, emitterClosed);
        } catch (RuntimeException ex) {
            fail(emitter, id, ex, lifecycle, emitterClosed);
        }
    }

    private void fail(SseEmitter emitter,
                      String id,
                      RuntimeException ex,
                      RequestLifecycle lifecycle,
                      AtomicBoolean emitterClosed) {
        if (lifecycle.isCancelled() || ex instanceof UncheckedIOException) {
            lifecycle.requestCancel();
            log.debug("答疑流已被客户端取消或断开 turnId={}", id);
            completeEmitterOnce(emitter, emitterClosed);
            return;
        }
        lifecycle.markFailed();
        log.error("答疑流失败 turnId={}", id, ex);
        String msg = ex instanceof BusinessException be ? be.getMessage() : "回答生成失败，请稍后重试";
        try {
            if (!emitterClosed.get()) {
                sendEvent(emitter, "qa_error", new QaStreamEventDTO("qa_error", id, null, null, msg), lifecycle);
            }
        } catch (RuntimeException disconnected) {
            log.debug("答疑流已断开 turnId={}", id, disconnected);
        } finally {
            completeEmitterOnce(emitter, emitterClosed);
        }
    }

    private void completeEmitterOnce(SseEmitter emitter, AtomicBoolean emitterClosed) {
        if (emitterClosed.compareAndSet(false, true)) {
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void sendEvent(SseEmitter emitter, String name, Object data, RequestLifecycle lifecycle) {
        if (lifecycle.isCancelled()) {
            throw new CancellationException("SSE 流已取消");
        }
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
        } catch (IOException | IllegalStateException ex) {
            lifecycle.requestCancel();
            throw new UncheckedIOException(ex instanceof IOException io ? io : new IOException(ex));
        }
    }

    private QaTurnDTO answer(Pending pending, Consumer<String> onDelta, RequestLifecycle lifecycle) {
        if (lifecycle.isCancelled()) {
            throw new CancellationException("请求在调用模型前已取消");
        }
        long startNanos = System.nanoTime();
        AtomicLong firstTokenMs = new AtomicLong(-1L);
        Consumer<String> guardedDelta = delta -> {
            if (lifecycle.isCancelled()) {
                throw new CancellationException("答疑增量输出前已取消");
            }
            if (delta != null && !delta.isEmpty()) {
                firstTokenMs.compareAndSet(-1L, Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L));
            }
            if (onDelta != null) {
                onDelta.accept(delta);
            }
        };
        String answer = model.streamChat(pending.context().chatRequest(), guardedDelta, lifecycle::isCancelled);
        // 兼容仅实现/Mock 了旧版 2 参数 streamChat 的调用方（真实客户端永不返回 null）
        if (answer == null && !lifecycle.isCancelled() && firstTokenMs.get() < 0) {
            answer = model.streamChat(pending.context().chatRequest(), guardedDelta);
        }

        if (lifecycle.isCancelled()) {
            throw new CancellationException("答疑在模型返回后检测到已取消，放弃落库");
        }
        long totalMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        // 仅在观测到真实非空首字增量时记录 TTFT，未观测到首字输出时不伪造有效 TTFT
        Long ttftMs = firstTokenMs.get() >= 0 ? firstTokenMs.get() : null;
        log.info("学生实时答疑完成 turnId={}, mode={}, ttftMs={}, totalMs={}",
                pending.turnId(), pending.request().mode(), ttftMs, totalMs);
        if (!StringUtils.hasText(answer)) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED);
        }
        // Serialize only the short write transaction, including commit, for competing first turns.
        String session = pending.request().learningSessionId();
        final String finalAnswer = answer;
        synchronized (sessionLocks[Math.floorMod(session.hashCode(), sessionLocks.length)]) {
            if (lifecycle.isCancelled()) {
                throw new CancellationException("答疑在提交事务前已取消，放弃落库");
            }
            return transactions.execute(status -> {
                if (lifecycle.isCancelled()) {
                    status.setRollbackOnly();
                    throw new CancellationException("答疑在事务入口检测到已取消，回滚落库");
                }
                QaTurnDTO saved = persist(pending, finalAnswer, ttftMs, totalMs);
                if (lifecycle.isCancelled()) {
                    status.setRollbackOnly();
                    throw new CancellationException("答疑在事务写入期间检测到已取消，回滚落库");
                }
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void beforeCommit(boolean readOnly) {
                            lifecycle.enterCommitOrThrow();
                        }

                        @Override
                        public void afterCompletion(int txStatus) {
                            if (txStatus != STATUS_COMMITTED) {
                                lifecycle.rollbackCommittedIfNeeded();
                            }
                        }
                    });
                } else {
                    lifecycle.enterCommitOrThrow();
                }
                return saved;
            });
        }
    }

    private QaTurnDTO persist(Pending pending, String answer, Long ttftMs, Long totalMs) {
        var req = pending.request();
        var ctx = pending.context();
        var pub = ctx.publication();
        // 落库前再次复核学习会话归属、版本与状态版本（含缺省 expectedStateVersion 时捕获的基线版本），防止生成期间状态变化造成过期落库
        verifyLearningSessionBinding(pending.studentId(), req.learningSessionId(), req.publicationId(),
                pending.baselineStateVersion(), req.anchor(), pub.versionId(), ctx.currentBlock().blockId());
        var existing = ownedConversation(pending.studentId(), req.learningSessionId());
        checkVersion(existing, ctx);
        var conversation = existing.orElseGet(() -> {
            var created = new QaConversationEntity();
            created.setConversationId(UUID.randomUUID().toString());
            created.setLearningSessionId(req.learningSessionId());
            created.setStudentId(pending.studentId());
            created.setPublicationId(pub.publicationId());
            created.setProjectId(pub.projectId());
            created.setVersionId(pub.versionId());
            return created;
        });
        conversation.setTurnCount(conversation.getTurnCount() + 1);
        conversations.save(conversation);

        var turn = new QaTurnEntity();
        turn.setTurnId(pending.turnId());
        turn.setConversationId(conversation.getConversationId());
        turn.setStudentId(pending.studentId());
        turn.setLearningSessionId(req.learningSessionId());
        turn.setPublicationId(pub.publicationId());
        turn.setVersionId(pub.versionId());
        turn.setBlockId(ctx.currentBlock().blockId());
        turn.setKnowledgePoint(ctx.knowledgePoint());
        turn.setMode(Objects.requireNonNullElse(req.mode(), QaMode.QUESTION).name());
        turn.setQuestion(req.question());
        turn.setInputType(StringUtils.hasText(req.inputType()) ? req.inputType() : "TEXT");
        turn.setAnswer(answer);
        turn.setCitationsJson(mapper.writeValueAsString(ctx.verifiedCitations()));
        turn.setEvidenceInsufficient(ctx.evidenceInsufficient());
        turn.setEvidenceNotice(ctx.evidenceNotice());
        return toDto(turns.save(turn), ttftMs, totalMs);
    }

    private QaTurnDTO toDto(QaTurnEntity t) {
        return toDto(t, null, null);
    }

    private QaTurnDTO toDto(QaTurnEntity t, Long ttftMs, Long totalMs) {
        return new QaTurnDTO(t.getTurnId(), t.getConversationId(), t.getLearningSessionId(), t.getStudentId(),
                t.getPublicationId(), t.getVersionId(), t.getBlockId(), t.getKnowledgePoint(),
                QaMode.valueOf(t.getMode()), t.getQuestion(), t.getInputType(), t.getAnswer(),
                List.of(mapper.readValue(t.getCitationsJson(), QaCitationDTO[].class)),
                t.isEvidenceInsufficient(), t.getEvidenceNotice(), t.getCreatedAt(),
                SpeechTextNormalizer.toSpokenChinese(t.getAnswer()), ttftMs, totalMs);
    }

    private List<QaTurnDTO> history(String student, String session, int limit) {
        var all = turns.findByStudentIdAndLearningSessionIdOrderByCreatedAtAsc(student, session);
        int size = limit > 0 ? limit : 20;
        return all.subList(Math.max(0, all.size() - size), all.size()).stream().map(this::toDto).toList();
    }

    @Override
    public List<QaTurnDTO> listTurnsByLearningSession(String studentId, String learningSessionId, int limit) {
        ownedConversation(studentId, learningSessionId);
        return history(studentId, learningSessionId, limit);
    }

    @Override
    public Optional<QaTurnDTO> findTurn(String studentId, String turnId) {
        return turns.findByStudentIdAndTurnId(studentId, turnId).map(this::toDto);
    }

    @Override
    public long countTurnsByKnowledgePoint(String studentId, String learningSessionId, String knowledgePoint) {
        ownedConversation(studentId, learningSessionId);
        return turns.countByStudentIdAndLearningSessionIdAndKnowledgePoint(studentId, learningSessionId, knowledgePoint);
    }

    public List<QaTurnDTO> listMySessionTurns(String learningSessionId, int limit) {
        return listTurnsByLearningSession(currentStudent(), learningSessionId, limit);
    }

    public QaTurnDTO getMyTurn(String turnId) {
        String student = currentStudent();
        var turn = findTurn(student, turnId).orElseThrow(() -> new BusinessException(ErrorCode.FORBIDDEN,
                "无权访问其他学生的答疑记录"));
        ownedConversation(student, turn.learningSessionId());
        return turn;
    }
}
