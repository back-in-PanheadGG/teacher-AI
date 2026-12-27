package com.teacherai.block8.service;

import com.teacherai.block8.entity.*;
import com.teacherai.block8.repository.*;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.learning.LearningContracts.*;
import com.teacherai.contract.lecture.CoursePublicationDTO.PublicationStatus;
import com.teacherai.contract.lecture.LectureScriptDTO.LectureSegmentDTO;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.qa.StudentQaContracts.QaTurnDTO;
import com.teacherai.contract.qa.StudentQaQueryService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static com.teacherai.contract.common.ErrorCode.*;
import static com.teacherai.contract.learning.LearningContracts.LearningState.*;
import static com.teacherai.contract.learning.LearningContracts.MasteryStatus.*;
import static com.teacherai.contract.learning.LearningContracts.UnderstandingLevel.*;
import static org.springframework.util.StringUtils.hasText;

@Service
@Transactional
public class AdaptiveLearningService {
    public record StartSessionRequest(String publicationId, Boolean restart) {}
    public record PlaybackActionRequest(String action, PlaybackBookmarkDTO bookmark, Double playbackRate,
            String completedSegmentId, Long expectedStateVersion) {}
    public record InterruptRequest(PlaybackBookmarkDTO bookmark, String reason, Long expectedStateVersion) {}
    public record AssessRequest(String turnId, String studentFeedback, String explicitSignal, Long expectedStateVersion) {}
    public record QuizSubmitRequest(String quizId, String blockId, String selectedKey, Long expectedStateVersion) {}
    public record ResumeRequest(Boolean skipSupplement, Boolean replayCurrentSegment, Long expectedStateVersion) {}
    public record QuizSubmitResponse(String attemptId, boolean correct, String selectedKey, String correctKey,
            String explanation, boolean recommendedResume, LearningSessionDTO session) {}

    private final LearnSessionRepository sessions;
    private final LearnMasteryRepository mastery;
    private final LearnQuizAttemptRepository attempts;
    private final PublishedCourseQueryService courses;
    private final LessonSnapshotQueryService snapshots;
    private final StudentQaQueryService qa;
    private final ActorContextProvider actors;
    private final UnderstandingAssessmentEngine engine;
    private final ObjectMapper json;

    @PersistenceContext
    private EntityManager em;

    public AdaptiveLearningService(LearnSessionRepository sessions, LearnMasteryRepository mastery,
            LearnQuizAttemptRepository attempts, PublishedCourseQueryService courses, LessonSnapshotQueryService snapshots,
            StudentQaQueryService qa, ActorContextProvider actors, UnderstandingAssessmentEngine engine, ObjectMapper json) {
        this.sessions = sessions;
        this.mastery = mastery;
        this.attempts = attempts;
        this.courses = courses;
        this.snapshots = snapshots;
        this.qa = qa;
        this.actors = actors;
        this.engine = engine;
        this.json = json;
    }

    private String currentStudent() {
        String student = actors.currentStudentId();
        if (!actors.isStudentRole() || !hasText(student)) {
            throw new BusinessException(FORBIDDEN, "仅学生角色可访问学习会话");
        }
        return student;
    }

    private LearnSessionEntity owned(LearnSessionEntity s) {
        if (!s.getStudentId().equals(currentStudent())) throw new BusinessException(FORBIDDEN);
        return s;
    }

    private LearnSessionEntity session(String id) {
        return owned(sessions.findById(id).orElseThrow(() -> new BusinessException(LEARNING_SESSION_NOT_FOUND)));
    }

    private LearnSessionEntity edit(String id, Long expected) {
        var s = session(id);
        long version = s.getStateVersion();
        if (expected != null && expected != version) throw new BusinessException(LEARNING_STATE_CONFLICT);
        // stateVersion is a plain column. Claim this revision before mutating any managed entities.
        int rows = em.createQuery("""
                update LearnSessionEntity s set s.stateVersion = s.stateVersion + 1
                where s.sessionId = :id and s.studentId = :student and s.stateVersion = :version
                """).setParameter("id", id).setParameter("student", s.getStudentId())
                .setParameter("version", version).executeUpdate();
        if (rows != 1) throw new BusinessException(LEARNING_STATE_CONFLICT);
        s.setStateVersion(version + 1);
        s.setUpdatedAt(Instant.now());
        return s;
    }

    private void transition(LearnSessionEntity s, LearningState target) {
        if (!LearningState.valueOf(s.getState()).canTransitionTo(target))
            throw new BusinessException(INVALID_LEARNING_TRANSITION);
        s.setState(target.name());
    }

    private void requireState(LearnSessionEntity s, LearningState... allowed) {
        if (!List.of(allowed).contains(LearningState.valueOf(s.getState())))
            throw new BusinessException(INVALID_LEARNING_TRANSITION);
    }

    private List<LectureSegmentDTO> segments(LearnSessionEntity s) {
        return courses.findScript(s.getScriptId())
                .filter(script -> s.getVersionId().equals(script.versionId()) && !script.segments().isEmpty())
                .orElseThrow(() -> new BusinessException(SCRIPT_NOT_FOUND)).segments();
    }

    private List<LessonBlockDTO> blocks(LearnSessionEntity s) {
        return snapshots.findVersionSnapshot(s.getVersionId())
                .orElseThrow(() -> new BusinessException(VERSION_NOT_FOUND)).blocks();
    }

    private LessonBlockDTO block(LearnSessionEntity s, String id) {
        return blocks(s).stream().filter(b -> b.blockId().equals(id)).findFirst()
                .orElseThrow(() -> new BusinessException(BLOCK_NOT_FOUND));
    }

    public LearningSessionDTO startOrResume(StartSessionRequest request) {
        if (!hasText(request.publicationId())) throw new BusinessException(BAD_REQUEST);
        String student = currentStudent();
        var course = courses.findPublishedCourse(request.publicationId())
                .filter(c -> c.status() == PublicationStatus.PUBLISHED)
                .orElseThrow(() -> new BusinessException(COURSE_NOT_PUBLISHED));
        if (!hasText(course.activeScriptId())) throw new BusinessException(SCRIPT_NOT_FOUND);
        if (!Boolean.TRUE.equals(request.restart())) {
            var existing = sessions.findByStudentIdAndPublicationIdOrderByUpdatedAtDesc(student, course.publicationId())
                    .stream().filter(s -> course.versionId().equals(s.getVersionId())
                            && course.activeScriptId().equals(s.getScriptId())).findFirst();
            if (existing.isPresent()) return dto(owned(existing.get()));
        }
        var s = new LearnSessionEntity();
        s.setSessionId(UUID.randomUUID().toString());
        s.setStudentId(student);
        s.setProjectId(course.projectId());
        s.setPublicationId(course.publicationId());
        s.setVersionId(course.versionId());
        s.setVersionNo(course.versionNo());
        s.setCourseTitle(course.courseTitle());
        s.setScriptId(course.activeScriptId());
        var script = segments(s);
        s.setTotalSegments(script.size());
        s.setCompletedSegmentIdsJson("[]");
        s.setMaxSupplementRounds(2);
        s.setState(IDLE.name());
        s.setStartedAt(Instant.now());
        s.setUpdatedAt(s.getStartedAt());
        s.setCurrentBookmarkJson(json.writeValueAsString(position(s, script, 0, 0, 0, 1)));
        sessions.save(s);
        for (var b : blocks(s)) {
            var m = new LearnMasteryEntity();
            m.setSessionId(s.getSessionId());
            m.setStudentId(student);
            m.setPublicationId(s.getPublicationId());
            m.setVersionId(s.getVersionId());
            m.setBlockId(b.blockId());
            m.setKnowledgePoint(script.stream().filter(seg -> b.blockId().equals(seg.blockId()))
                    .map(LectureSegmentDTO::knowledgePoint).filter(k -> hasText(k)).findFirst()
                    .orElse(hasText(b.title()) ? b.title() : b.blockId()));
            score(m, NOT_STARTED, 0);
            mastery.save(m);
        }
        return dto(s);
    }

    @Transactional(readOnly = true)
    public List<LearningSessionDTO> list(String publicationId) {
        String student = currentStudent();
        var all = hasText(publicationId)
                ? sessions.findByStudentIdAndPublicationIdOrderByUpdatedAtDesc(student, publicationId)
                : sessions.findByStudentIdOrderByUpdatedAtDesc(student);
        return all.stream().map(this::owned).map(this::dto).toList();
    }

    @Transactional(readOnly = true)
    public LearningSessionDTO get(String id) {
        return dto(session(id));
    }

    @Transactional(readOnly = true)
    public List<KnowledgeMasteryDTO> mastery(String id) {
        return masteryList(session(id));
    }

    private PlaybackBookmarkDTO position(LearnSessionEntity s, List<LectureSegmentDTO> script,
            int index, int sentence, int offset, double rate) {
        if (index < 0 || index >= script.size() || sentence < 0 || offset < 0 || !Double.isFinite(rate) || rate <= 0)
            throw new BusinessException(BAD_REQUEST);
        var seg = script.get(index);
        if (sentence >= Math.max(1, seg.sentences().size())) throw new BusinessException(BAD_REQUEST);
        return new PlaybackBookmarkDTO(s.getVersionId(), s.getScriptId(), seg.blockId(), seg.knowledgePoint(),
                index, sentence, offset, rate);
    }

    private PlaybackBookmarkDTO bookmark(LearnSessionEntity s, List<LectureSegmentDTO> script,
            PlaybackBookmarkDTO supplied, Double rate) {
        var b = supplied == null ? current(s) : supplied;
        if (!s.getVersionId().equals(b.versionId()) || !s.getScriptId().equals(b.scriptId()))
            throw new BusinessException(BAD_REQUEST);
        var result = position(s, script, b.segmentIndex(), b.sentenceIndex(), b.offsetMs(),
                rate == null ? b.playbackRate() : rate);
        if (!Objects.equals(result.blockId(), b.blockId())) throw new BusinessException(BAD_REQUEST);
        return result;
    }

    public LearningSessionDTO playback(String id, PlaybackActionRequest r) {
        var s = edit(id, r.expectedStateVersion());
        requireState(s, IDLE, PLAYING, PAUSED, COMPLETED);
        var script = segments(s);
        var b = bookmark(s, script, r.bookmark(), r.playbackRate());
        var reportedSegment = script.get(b.segmentIndex());
        var target = LearningState.valueOf(s.getState());
        String action = Objects.toString(r.action(), "").strip().toUpperCase(Locale.ROOT);
        switch (action) {
            case "PLAY" -> target = PLAYING;
            case "PAUSE" -> target = PAUSED;
            case "PROGRESS" -> requireState(s, PLAYING, PAUSED);
            case "SEEK" -> {
                if (r.bookmark() == null) throw new BusinessException(BAD_REQUEST);
                if (target != PLAYING) target = PAUSED;
            }
            case "NEXT", "PREV", "REPLAY" -> {
                int delta = action.equals("NEXT") ? 1 : action.equals("PREV") ? -1 : 0;
                b = position(s, script, b.segmentIndex() + delta, 0, 0, b.playbackRate());
                target = PLAYING;
            }
            case "COMPLETE_SEGMENT" -> requireState(s, PLAYING, PAUSED);
            default -> throw new BusinessException(BAD_REQUEST);
        }
        if (action.equals("COMPLETE_SEGMENT") || hasText(r.completedSegmentId())) {
            requireState(s, PLAYING, PAUSED);
            if (!reportedSegment.segmentId().equals(r.completedSegmentId())) throw new BusinessException(BAD_REQUEST);
            var done = new LinkedHashSet<>(completed(s));
            if (done.add(reportedSegment.segmentId())) {
                var m = point(s, reportedSegment.blockId());
                if (m.getStatus().equals(NOT_STARTED.name())) score(m, IN_PROGRESS, 50);
            }
            s.setCompletedSegmentIdsJson(json.writeValueAsString(done));
            s.setProgressPercent(done.size() * 100 / script.size());
            if (done.size() == script.size() && (s.getState().equals(PLAYING.name()) || s.getState().equals(PAUSED.name()))) {
                target = COMPLETED;
            }
        }
        transition(s, target);
        s.setCurrentBookmarkJson(json.writeValueAsString(b));
        return dto(s);
    }

    public LearningSessionDTO interrupt(String id, InterruptRequest r) {
        var s = edit(id, r.expectedStateVersion());
        requireState(s, PLAYING, PAUSED, ANSWERING, SUPPLEMENTING, ASSESSING, RESUMING, COMPLETED);
        transition(s, ANSWERING);
        if (s.getResumeAnchorJson() == null) {
            var b = bookmark(s, segments(s), r.bookmark(), null);
            s.setCurrentBookmarkJson(json.writeValueAsString(b));
            s.setResumeAnchorJson(s.getCurrentBookmarkJson());
        }
        s.setResumeBridgeText(null);
        s.setActiveSupplementJson(null);
        var m = point(s, anchor(s).blockId());
        m.setInterruptCount(m.getInterruptCount() + 1);
        score(m, m.getStatus().equals(NEEDS_REVIEW.name()) ? NEEDS_REVIEW : IN_PROGRESS,
                Math.min(60, m.getMasteryScore()));
        return dto(s);
    }

    private List<QaTurnDTO> recent(LearnSessionEntity s, String turnId, String blockId) {
        var turns = new ArrayList<QaTurnDTO>();
        for (var t : qa.listTurnsByLearningSession(s.getStudentId(), s.getSessionId(), 6)) {
            if (s.getStudentId().equals(t.studentId()) && s.getSessionId().equals(t.learningSessionId())
                    && blockId.equals(t.blockId())) turns.add(t);
        }
        if (hasText(turnId)) {
            var turn = qa.findTurn(s.getStudentId(), turnId).orElseThrow(() -> new BusinessException(BAD_REQUEST));
            if (!s.getStudentId().equals(turn.studentId()) || !s.getSessionId().equals(turn.learningSessionId()))
                throw new BusinessException(FORBIDDEN);
            if (!blockId.equals(turn.blockId())) throw new BusinessException(BAD_REQUEST);
            turns.removeIf(t -> turnId.equals(t.turnId()));
            turns.add(turn);
        }
        return turns;
    }

    public LearningSessionDTO assess(String id, AssessRequest r) {
        var s = edit(id, r.expectedStateVersion());
        transition(s, ASSESSING);
        var b = anchor(s);
        var seg = segments(s).get(b.segmentIndex());
        var turns = recent(s, r.turnId(), b.blockId());
        var last = turns.isEmpty() ? null : turns.getLast();
        var outcome = engine.assess(s.getCourseTitle(), b.knowledgePoint(), seg.spokenText(), turns,
                r.studentFeedback(), r.explicitSignal());
        var level = outcome.level();
        s.setLastAssessmentLevel(level.name());
        s.setLastAssessmentReason(outcome.reason());
        var m = point(s, b.blockId());
        boolean skipped = "SKIP".equalsIgnoreCase(Objects.toString(r.explicitSignal(), "").strip());
        if (level == UNDERSTOOD) {
            score(m, skipped ? NEEDS_REVIEW : MASTERED, skipped ? m.getMasteryScore() : 90);
            s.setActiveSupplementJson(null);
            transition(s, RESUMING);
            s.setResumeBridgeText(engine.buildResumeBridge(b.knowledgePoint(), b, seg.title(), level, skipped));
        } else {
            var code = block(s, b.blockId()).codePayload();
            var previousExtra = supplement(s);
            var extra = engine.buildSupplement(level, s.getSupplementRound() + 1, s.getMaxSupplementRounds(),
                    s.getCourseTitle(), b.knowledgePoint(), code == null ? null : code.sourceCode(),
                    last == null ? r.studentFeedback() : last.question(), last == null ? null : last.answer(),
                    seg.spokenText(), previousExtra == null ? null : previousExtra.explanationMarkdown());
            s.setActiveSupplementJson(json.writeValueAsString(extra));
            score(m, level == PARTIAL && !extra.guardReached() ? IN_PROGRESS : NEEDS_REVIEW,
                    level == PARTIAL ? 60 : 25);
            if (extra.guardReached()) {
                transition(s, RESUMING);
                s.setResumeBridgeText(engine.buildResumeBridge(b.knowledgePoint(), b, seg.title(), level, true));
            } else {
                transition(s, SUPPLEMENTING);
                s.setSupplementRound(extra.round());
                m.setSupplementCount(m.getSupplementCount() + 1);
            }
        }
        return dto(s);
    }

    private MiniQuizDTO exercise(LearnSessionEntity s, QuizSubmitRequest r) {
        var block = block(s, r.blockId());
        var ex = block.exercisePayload();
        if (block.blockType() != BlockType.EXERCISE || ex == null || ex.options() == null
                || (hasText(r.quizId()) && !block.blockId().equals(r.quizId())))
            throw new BusinessException(BAD_REQUEST);
        return new MiniQuizDTO(block.blockId(), block.title(), ex.question(),
                ex.options().stream().map(o -> new MiniQuizOptionDTO(o.key(), o.text())).toList(),
                ex.correctKey(), ex.explanation());
    }

    public QuizSubmitResponse submitQuiz(String id, QuizSubmitRequest r) {
        var s = edit(id, r.expectedStateVersion());
        var extra = supplement(s);
        boolean supplemental = extra != null && extra.miniQuiz() != null && extra.miniQuiz().quizId().equals(r.quizId());
        String blockId = r.blockId();
        MiniQuizDTO quiz;
        if (supplemental) {
            requireState(s, SUPPLEMENTING);
            String original = anchor(s).blockId();
            if (hasText(blockId) && !original.equals(blockId)) throw new BusinessException(BAD_REQUEST);
            blockId = original;
            quiz = extra.miniQuiz();
        } else {
            requireState(s, PLAYING, PAUSED);
            quiz = exercise(s, r);
        }
        if (!hasText(r.selectedKey()) || r.selectedKey().length() > 32 || !hasText(quiz.correctKey())
                || quiz.options().stream().noneMatch(o -> r.selectedKey().equals(o.key()))
                || quiz.options().stream().noneMatch(o -> quiz.correctKey().equals(o.key())))
            throw new BusinessException(BAD_REQUEST);
        boolean correct = quiz.correctKey().equals(r.selectedKey());
        var m = point(s, blockId);
        var attempt = new LearnQuizAttemptEntity();
        attempt.setAttemptId(UUID.randomUUID().toString());
        attempt.setSessionId(id);
        attempt.setStudentId(s.getStudentId());
        attempt.setPublicationId(s.getPublicationId());
        attempt.setVersionId(s.getVersionId());
        attempt.setBlockId(blockId);
        attempt.setKnowledgePoint(m.getKnowledgePoint());
        attempt.setQuizId(quiz.quizId());
        attempt.setSelectedKey(r.selectedKey());
        attempt.setCorrectKey(quiz.correctKey());
        attempt.setCorrect(correct);
        attempt.setCreatedAt(Instant.now());
        attempts.save(attempt);
        m.setQuizAttempts(m.getQuizAttempts() + 1);
        if (correct) m.setQuizCorrect(m.getQuizCorrect() + 1);
        score(m, correct ? MASTERED : NEEDS_REVIEW, correct ? 100 : 30);
        if (correct && supplemental) {
            transition(s, RESUMING);
            s.setLastAssessmentLevel(UNDERSTOOD.name());
            s.setLastAssessmentReason("补讲小测回答正确");
            s.setResumeBridgeText(bridge(s, anchor(s), false));
            s.setActiveSupplementJson(null);
        }
        return new QuizSubmitResponse(attempt.getAttemptId(), correct, r.selectedKey(), quiz.correctKey(),
                quiz.explanation(), correct, dto(s));
    }

    private String bridge(LearnSessionEntity s, PlaybackBookmarkDTO b, boolean skipped) {
        var level = s.getLastAssessmentLevel() == null ? null : UnderstandingLevel.valueOf(s.getLastAssessmentLevel());
        return engine.buildResumeBridge(b.knowledgePoint(), b, segments(s).get(b.segmentIndex()).title(), level, skipped);
    }

    public LearningSessionDTO resume(String id, ResumeRequest r) {
        var s = edit(id, r.expectedStateVersion());
        requireState(s, ANSWERING, SUPPLEMENTING, RESUMING, ASSESSING);
        var b = anchor(s);
        if (Boolean.TRUE.equals(r.replayCurrentSegment()))
            b = position(s, segments(s), b.segmentIndex(), 0, 0, b.playbackRate());
        var m = point(s, b.blockId());
        boolean skipped = Boolean.TRUE.equals(r.skipSupplement()) || !s.getState().equals(RESUMING.name())
                || m.getStatus().equals(NEEDS_REVIEW.name());
        if (skipped) score(m, NEEDS_REVIEW, Math.min(60, m.getMasteryScore()));
        if (!s.getState().equals(RESUMING.name())) transition(s, RESUMING);
        s.setResumeBridgeText(bridge(s, b, skipped));
        s.setCurrentBookmarkJson(json.writeValueAsString(b));
        s.setResumeAnchorJson(null);
        s.setActiveSupplementJson(null);
        s.setSupplementRound(0);
        transition(s, PLAYING);
        return dto(s);
    }

    private LearnMasteryEntity point(LearnSessionEntity s, String blockId) {
        return mastery.findBySessionIdAndBlockId(s.getSessionId(), blockId)
                .orElseThrow(() -> new BusinessException(BLOCK_NOT_FOUND));
    }

    private void score(LearnMasteryEntity m, MasteryStatus status, int value) {
        m.setStatus(status.name());
        m.setMasteryScore(value);
        m.setUpdatedAt(Instant.now());
    }

    private List<KnowledgeMasteryDTO> masteryList(LearnSessionEntity s) {
        return mastery.findBySessionIdOrderByIdAsc(s.getSessionId()).stream()
                .map(m -> new KnowledgeMasteryDTO(m.getBlockId(), m.getKnowledgePoint(),
                        MasteryStatus.valueOf(m.getStatus()), m.getMasteryScore(), m.getInterruptCount(),
                        m.getSupplementCount(), m.getQuizAttempts(), m.getQuizCorrect(), m.getUpdatedAt())).toList();
    }

    private PlaybackBookmarkDTO current(LearnSessionEntity s) {
        return json.readValue(s.getCurrentBookmarkJson(), PlaybackBookmarkDTO.class);
    }

    private PlaybackBookmarkDTO anchor(LearnSessionEntity s) {
        return s.getResumeAnchorJson() == null ? null : json.readValue(s.getResumeAnchorJson(), PlaybackBookmarkDTO.class);
    }

    private SupplementPayloadDTO supplement(LearnSessionEntity s) {
        return s.getActiveSupplementJson() == null ? null
                : json.readValue(s.getActiveSupplementJson(), SupplementPayloadDTO.class);
    }

    private List<String> completed(LearnSessionEntity s) {
        return Arrays.asList(json.readValue(s.getCompletedSegmentIdsJson(), String[].class));
    }

    // Keep the full quiz in persisted state for grading only, including after a refresh.
    private SupplementPayloadDTO studentSupplement(LearnSessionEntity s) {
        var extra = supplement(s);
        if (extra == null || extra.miniQuiz() == null) return extra;
        var q = extra.miniQuiz();
        var question = new MiniQuizDTO(q.quizId(), q.knowledgePoint(), q.question(), q.options(), null, null);
        return new SupplementPayloadDTO(extra.supplementId(), extra.round(), extra.maxRounds(), extra.strategy(),
                extra.knowledgePoint(), extra.title(), extra.explanationMarkdown(), extra.concreteExample(),
                extra.prerequisiteNote(), question, extra.guardReached());
    }

    private LearningSessionDTO dto(LearnSessionEntity s) {
        return new LearningSessionDTO(s.getSessionId(), s.getStudentId(), s.getPublicationId(), s.getProjectId(),
                s.getVersionId(), s.getVersionNo(), s.getScriptId(), s.getCourseTitle(), LearningState.valueOf(s.getState()),
                s.getStateVersion(), current(s), anchor(s), s.getSupplementRound(), s.getMaxSupplementRounds(),
                s.getLastAssessmentLevel(), s.getLastAssessmentReason(), s.getResumeBridgeText(), studentSupplement(s),
                completed(s), s.getTotalSegments(), s.getProgressPercent(), masteryList(s), s.getStartedAt(), s.getUpdatedAt());
    }
}
