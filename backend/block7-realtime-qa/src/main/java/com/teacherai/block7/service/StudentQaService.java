package com.teacherai.block7.service;

import com.teacherai.block7.entity.QaConversationEntity;
import com.teacherai.block7.entity.QaTurnEntity;
import com.teacherai.block7.repository.QaConversationRepository;
import com.teacherai.block7.repository.QaTurnRepository;
import com.teacherai.block7.service.QaContextAssembler.AssembledQaContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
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
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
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
    private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    private final Object[] sessionLocks = IntStream.range(0, 128).mapToObj(i -> new Object()).toArray();

    public StudentQaService(QaConversationRepository conversations, QaTurnRepository turns,
                            QaContextAssembler assembler, ModelAdapterClient model, ActorContextProvider actors,
                            ObjectMapper mapper, TransactionOperations transactions) {
        this.conversations = conversations;
        this.turns = turns;
        this.assembler = assembler;
        this.model = model;
        this.actors = actors;
        this.mapper = mapper;
        this.transactions = transactions;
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

    private record Pending(String studentId, String turnId, QaAskRequest request, AssembledQaContext context) {}

    private String currentStudent() {
        String student = actors.currentStudentId();
        if (!actors.isStudentRole() || !StringUtils.hasText(student)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return student;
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
        var context = assembler.assemble(req, history(student, session, 6));
        checkVersion(conversation, context);
        return new Pending(student, UUID.randomUUID().toString(), req, context);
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

    public QaTurnDTO ask(QaAskRequest req) {
        return answer(prepare(req), delta -> {});
    }

    public SseEmitter askStream(QaAskRequest req) {
        Pending pending = prepare(req);
        var emitter = new SseEmitter(90_000L);
        try {
            executor.execute(() -> stream(pending, emitter));
        } catch (TaskRejectedException ex) {
            fail(emitter, pending.turnId(), ex);
        }
        return emitter;
    }

    private record CitationEvent(String eventType, String turnId, List<QaCitationDTO> citations,
                                 boolean evidenceInsufficient, String evidenceNotice) {}

    private void stream(Pending pending, SseEmitter emitter) {
        String id = pending.turnId();
        var ctx = pending.context();
        try {
            sendEvent(emitter, "qa_start", new QaStreamEventDTO("qa_start", id, null, null, "开始生成回答"));
            sendEvent(emitter, "qa_citations", new CitationEvent("qa_citations", id, ctx.verifiedCitations(),
                    ctx.evidenceInsufficient(), ctx.evidenceNotice()));
            var turn = answer(pending, delta -> sendEvent(emitter, "qa_delta",
                    new QaStreamEventDTO("qa_delta", id, delta, null, null)));
            sendEvent(emitter, "qa_done", new QaStreamEventDTO("qa_done", id, null, turn, null));
            emitter.complete();
        } catch (RuntimeException ex) {
            fail(emitter, id, ex);
        }
    }

    private void fail(SseEmitter emitter, String id, RuntimeException ex) {
        log.error("答疑流失败 turnId={}", id, ex);
        try {
            sendEvent(emitter, "qa_error", new QaStreamEventDTO("qa_error", id, null, null, "回答生成失败，请稍后重试"));
        } catch (RuntimeException disconnected) {
            log.debug("答疑流已断开 turnId={}", id, disconnected);
        } finally {
            emitter.complete();
        }
    }

    private void sendEvent(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private QaTurnDTO answer(Pending pending, Consumer<String> onDelta) {
        String answer = model.streamChat(pending.context().chatRequest(), onDelta);
        if (!StringUtils.hasText(answer)) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED);
        }
        // Serialize only the short write transaction, including commit, for competing first turns.
        String session = pending.request().learningSessionId();
        synchronized (sessionLocks[Math.floorMod(session.hashCode(), sessionLocks.length)]) {
            return transactions.execute(status -> persist(pending, answer));
        }
    }

    private QaTurnDTO persist(Pending pending, String answer) {
        var req = pending.request();
        var ctx = pending.context();
        var pub = ctx.publication();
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
        return toDto(turns.save(turn));
    }

    private QaTurnDTO toDto(QaTurnEntity t) {
        return new QaTurnDTO(t.getTurnId(), t.getConversationId(), t.getLearningSessionId(), t.getStudentId(),
                t.getPublicationId(), t.getVersionId(), t.getBlockId(), t.getKnowledgePoint(),
                QaMode.valueOf(t.getMode()), t.getQuestion(), t.getInputType(), t.getAnswer(),
                List.of(mapper.readValue(t.getCitationsJson(), QaCitationDTO[].class)),
                t.isEvidenceInsufficient(), t.getEvidenceNotice(), t.getCreatedAt());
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
