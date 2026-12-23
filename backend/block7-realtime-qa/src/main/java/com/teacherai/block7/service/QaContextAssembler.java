package com.teacherai.block7.service;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.lecture.CoursePublicationDTO;
import com.teacherai.contract.lecture.PublishedCourseQueryService;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.qa.StudentQaContracts.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class QaContextAssembler {
    private static final Logger log = LoggerFactory.getLogger(QaContextAssembler.class);
    private static final String INSUFFICIENT = "当前课程资料及知识库证据不足，以下回答结合通用教学原理给出，请以教材与教师讲解为准（无伪造来源引用）。";
    private static final String LESSON_ONLY = "回答基于当前已发布课件内容，未检索到额外扩展资料切片。";
    private static final double MIN_SCORE = 0.2;
    private static final Pattern TERM = Pattern.compile("[a-z_][a-z_0-9]*|(?=(\\p{IsHan}{2}))");
    private static final Pattern FILLER = Pattern.compile(
            "为什么|是什么|怎么|如何|什么|请问|请解释|解释|一下|这个|这里|当前|代码|举例|能否|可以|讲解|例子|的|了|吗"
                    + "|(?<![a-z_0-9])(what|why|how|is|are|the|a|an|does|do|can|you|explain|in|of|to)(?![a-z_0-9])");

    private final PublishedCourseQueryService courses;
    private final LessonSnapshotQueryService lessons;
    private final KnowledgeRetrievalService retrieval;
    private final String prompt;

    public QaContextAssembler(PublishedCourseQueryService courses, LessonSnapshotQueryService lessons,
                              KnowledgeRetrievalService retrieval) throws IOException {
        this.courses = courses;
        this.lessons = lessons;
        this.retrieval = retrieval;
        this.prompt = new ClassPathResource("prompts/student_qa_answer.txt").getContentAsString(StandardCharsets.UTF_8);
    }

    public record AssembledQaContext(CoursePublicationDTO publication, LessonSnapshotDTO snapshot,
            LessonBlockDTO currentBlock, String knowledgePoint, ChatRequest chatRequest,
            List<QaCitationDTO> verifiedCitations, boolean evidenceInsufficient, String evidenceNotice) {
        public AssembledQaContext {
            verifiedCitations = List.copyOf(verifiedCitations);
        }
    }

    public AssembledQaContext assemble(QaAskRequest req, List<QaTurnDTO> recentTurns) {
        if (!StringUtils.hasText(req.publicationId())) {
            throw new BusinessException(ErrorCode.COURSE_NOT_PUBLISHED);
        }
        var pub = courses.findPublishedCourse(req.publicationId())
                .filter(p -> p.status() == CoursePublicationDTO.PublicationStatus.PUBLISHED)
                .orElseThrow(() -> new BusinessException(ErrorCode.COURSE_NOT_PUBLISHED));
        var snapshot = lessons.findVersionSnapshot(pub.versionId())
                .filter(s -> Objects.equals(pub.versionId(), s.versionId()) && Objects.equals(pub.projectId(), s.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.VERSION_NOT_FOUND));
        var anchor = req.anchor();
        String point = anchor == null ? null : anchor.knowledgePoint();
        var block = selectBlock(snapshot.blocks(), anchor == null ? null : anchor.blockId(), point);
        if (!StringUtils.hasText(point)) {
            point = block.title();
        }
        String code = block.codePayload() == null ? "" : text(block.codePayload().sourceCode());
        String body = text(block.markdownContent()) + "\n" + code;
        var terms = terms(req.question());
        if (terms.isEmpty() && req.mode() != null && req.mode() != QaMode.QUESTION) {
            terms = terms(text(point));
        }
        var citations = new ArrayList<QaCitationDTO>();
        for (var chunk : search(pub.projectId(), buildSearchQuery(req, block))) {
            if (chunk == null || !StringUtils.hasText(chunk.chunkId()) || !StringUtils.hasText(chunk.content())
                    || !Double.isFinite(chunk.score()) || chunk.score() < MIN_SCORE) {
                continue;
            }
            String snippet = excerpt(chunk.content(), terms);
            if (snippet != null) {
                citations.add(new QaCitationDTO("KB_CHUNK", chunk.chunkId(), chunk.materialId(), chunk.materialName(),
                        chunk.sourceLocator(), null, null, snippet, chunk.score()));
            }
        }
        boolean hasKnowledge = !citations.isEmpty();
        String excerpt = excerpt(body, terms);
        if (excerpt != null && StringUtils.hasText(block.blockId())) {
            citations.add(new QaCitationDTO("LESSON_BLOCK", null, null, null, null,
                    block.blockId(), block.title(), excerpt, 1.0));
        }
        String notice = hasKnowledge ? null : citations.isEmpty() ? INSUFFICIENT : LESSON_ONLY;
        var messages = new ArrayList<ChatMessageInput>();
        for (var turn : recentTurns.subList(Math.max(0, recentTurns.size() - 6), recentTurns.size())) {
            messages.add(new ChatMessageInput("user", turn.question()));
            messages.add(new ChatMessageInput("assistant", turn.answer()));
        }
        String context = """
                课程：%s，版本：%s，知识点：%s
                课件块：%s（%s）
                正文：%s
                代码：%s
                学生提供的讲授片段：%s
                已核实证据：%s
                证据提示：%s
                模式：%s
                当前问题：%s
                """.formatted(pub.courseTitle(), pub.versionId(), point, block.title(), block.blockId(),
                text(block.markdownContent()), code, anchor == null ? "" : text(anchor.spokenSnippet()),
                citations, text(notice), Objects.requireNonNullElse(req.mode(), QaMode.QUESTION), req.question());
        messages.add(new ChatMessageInput("user", context));
        var chat = ChatRequest.of(pub.projectId(), "STUDENT_QA", prompt, List.copyOf(messages));
        return new AssembledQaContext(pub, snapshot, block, point, chat, citations, citations.isEmpty(), notice);
    }

    private LessonBlockDTO selectBlock(List<LessonBlockDTO> blocks, String id, String point) {
        if (blocks == null || blocks.isEmpty()) {
            throw new BusinessException(ErrorCode.BLOCK_NOT_FOUND);
        }
        if (StringUtils.hasText(id)) {
            return blocks.stream().filter(b -> id.equals(b.blockId())).findFirst()
                    .orElseThrow(() -> new BusinessException(ErrorCode.BLOCK_NOT_FOUND));
        }
        if (StringUtils.hasText(point)) {
            for (var block : blocks) {
                if (text(block.title()).contains(point) || text(block.sectionLabel()).contains(point)
                        || text(block.markdownContent()).contains(point)) {
                    return block;
                }
            }
        }
        return blocks.getFirst();
    }

    private String buildSearchQuery(QaAskRequest req, LessonBlockDTO block) {
        return req.question() + "\n" + text(block.title()) + "\n"
                + (req.anchor() == null ? "" : text(req.anchor().knowledgePoint()));
    }

    private List<EvidenceChunkDTO> search(String project, String query) {
        try {
            var chunks = retrieval.searchEvidence(project, query, null, 6);
            return chunks == null ? List.of() : chunks;
        } catch (RuntimeException ex) {
            log.warn("答疑检索失败，降级使用课件 projectId={}", project, ex);
            return List.of();
        }
    }

    // Match whole identifiers and overlapping Chinese bigrams, excluding question boilerplate.
    private static Set<String> terms(String question) {
        return TERM.matcher(FILLER.matcher(question.toLowerCase(Locale.ROOT)).replaceAll(" ")).results()
                .map(m -> m.group(1) == null ? m.group() : m.group(1)).collect(Collectors.toSet());
    }

    private static String excerpt(String content, Set<String> terms) {
        if (terms.isEmpty()) {
            return null;
        }
        var matcher = TERM.matcher(content.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String token = matcher.group(1) == null ? matcher.group() : matcher.group(1);
            if (terms.contains(token)) {
                int start = Math.max(0, matcher.start() - 100);
                return content.substring(start, Math.min(content.length(), start + 400)).strip();
            }
        }
        return null;
    }

    private static String text(String value) {
        return Objects.toString(value, "");
    }
}
