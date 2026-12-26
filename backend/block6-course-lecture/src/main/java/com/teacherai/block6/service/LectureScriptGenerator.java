package com.teacherai.block6.service;

import com.teacherai.contract.common.SpeechTextNormalizer;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.lecture.LectureScriptDTO;
import com.teacherai.contract.lecture.LectureScriptDTO.*;
import com.teacherai.contract.lesson.*;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class LectureScriptGenerator {
    private static final Logger log = LoggerFactory.getLogger(LectureScriptGenerator.class);
    private final ModelAdapterClient model;
    private final KnowledgeRetrievalService knowledge;
    private final ObjectMapper mapper;

    public LectureScriptGenerator(ModelAdapterClient model, KnowledgeRetrievalService knowledge, ObjectMapper mapper) {
        this.model = model;
        this.knowledge = knowledge;
        this.mapper = mapper;
    }

    public LectureScriptDTO generate(LessonSnapshotDTO snapshot, String subject) {
        var segments = new ArrayList<LectureSegmentDTO>();
        Set<String> allowed = snapshotIds(snapshot);
        var evidence = evidence(snapshot);
        evidence.forEach(chunk -> allowed.add(chunk.chunkId()));
        int targetDurationMinutes = resolveTargetDurationMinutes(snapshot);
        try {
            String prompt = new ClassPathResource("prompts/lecture_script_generate.txt")
                    .getContentAsString(StandardCharsets.UTF_8);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("snapshot", snapshot);
            payload.put("subject", text(subject, ""));
            payload.put("targetDurationMinutes", targetDurationMinutes);
            payload.put("targetAudience", text(snapshot.targetAudience(), ""));
            payload.put("evidence", evidence);
            String input = mapper.writeValueAsString(payload);
            var request = StructuredPrompt.of(snapshot.projectId(), "LECTURE_SCRIPT_GENERATE", prompt,
                    input, "{\"segments\":[{\"blockId\":\"...\",\"role\":\"EXPLANATION\",\"spokenText\":\"...\"}]}");
            JsonNode result = model.generateStructured(request, JsonNode.class);
            if (result != null && result.path("segments").isArray()) {
                Map<String, LessonBlockDTO> blocks = new HashMap<>();
                snapshot.blocks().forEach(b -> blocks.put(b.blockId(), b));
                for (var node : result.path("segments")) {
                    if (!node.path("blockId").isString() || !node.path("spokenText").isString()
                            || !node.path("role").isString()) continue;
                    var block = blocks.get(node.get("blockId").asString());
                    if (block == null || node.get("spokenText").asString().isBlank()) continue;
                    try {
                        var draft = mapper.treeToValue(node, Draft.class);
                        if (draft.role() == null) continue;
                        var ids = list(draft.citedChunkIds()).stream().filter(allowed::contains).distinct().toList();
                        segments.add(segment(null, segments.size(), block, draft.knowledgePoint(), draft.role(),
                                draft.title(), draft.spokenText(), draft.interactivePrompt(), draft.focusCodeLines(), ids));
                    } catch (RuntimeException invalidSegment) {
                        log.debug("Invalid lecture segment for {}", block.blockId(), invalidSegment);
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Lecture generation failed for {}, using snapshot", snapshot.versionId(), ex);
            segments.clear();
        }
        if (segments.isEmpty()) {
            for (var block : snapshot.blocks()) fallback(snapshot, block, segments);
        }
        Instant now = Instant.now();
        int narrationSeconds = seconds(segments);
        TimeAllocationDTO allocation = buildTimeAllocation(targetDurationMinutes, narrationSeconds, segments);
        return new LectureScriptDTO(UUID.randomUUID().toString(), snapshot.projectId(), snapshot.versionId(),
                snapshot.versionNo(), snapshot.title(), subject, "DRAFT", narrationSeconds, segments, now, now,
                targetDurationMinutes, allocation);
    }

    static int resolveTargetDurationMinutes(LessonSnapshotDTO snapshot) {
        if (snapshot != null && snapshot.durationMinutes() != null && snapshot.durationMinutes() > 0) {
            return snapshot.durationMinutes();
        }
        return 45;
    }

    static TimeAllocationDTO buildTimeAllocation(int targetDurationMinutes, int narrationSeconds,
                                                 List<LectureSegmentDTO> segments) {
        int totalMinutes = Math.max(5, targetDurationMinutes > 0 ? targetDurationMinutes : 45);
        int safeNarrationSec = Math.max(0, narrationSeconds);
        int actualNarrationMin = Math.max(1, Math.ceilDiv(safeNarrationSec, 60));
        boolean hasPractice = segments.stream().anyMatch(s ->
                "EXERCISE".equals(s.blockType()) || "CODE".equals(s.blockType()));

        // 按教学节奏为目标课时规划建议分配（四项之和严格等于 totalMinutes，不删除任何教学内容）
        int maxSuggestedNarration = Math.max(1, totalMinutes - Math.max(3, (int) Math.round(totalMinutes * 0.25)));
        int minSuggestedNarration = Math.max(1, (int) Math.round(totalMinutes * 0.35));
        int suggestedNarrationMin = Math.min(Math.max(actualNarrationMin, minSuggestedNarration), maxSuggestedNarration);

        int remaining = Math.max(0, totalMinutes - suggestedNarrationMin);
        int practiceMin = remaining == 0 ? 0
                : (hasPractice ? Math.max(1, (int) Math.round(remaining * 0.45))
                        : Math.max(1, (int) Math.round(remaining * 0.30)));
        int interactionMin = remaining <= practiceMin ? 0
                : Math.max(1, (int) Math.round((remaining - practiceMin) * 0.55));
        int selfStudyMin = Math.max(0, remaining - practiceMin - interactionMin);
        // 兜底确保四项之和精确等于 totalMinutes
        int sum = suggestedNarrationMin + interactionMin + practiceMin + selfStudyMin;
        if (sum != totalMinutes) {
            selfStudyMin = Math.max(0, selfStudyMin + (totalMinutes - sum));
        }

        boolean exceedsTotal = safeNarrationSec > totalMinutes * 60;
        boolean exceedsSuggested = actualNarrationMin > suggestedNarrationMin;
        int overtimeMinutes = exceedsTotal ? Math.max(1, actualNarrationMin - totalMinutes) : 0;
        String adjustmentAdvice;
        String summary;
        if (exceedsTotal) {
            adjustmentAdvice = String.format(
                    "超时预警：当前脚本实际估算讲授约 %d 分钟（%d 秒），已超出目标课时 %d 分钟（超时 %d 分钟）。建议精简冗余口语、将拓展例题转为课后自主练习，或调整目标课时至 %d 分钟以上（系统未自动删除教学内容）。",
                    actualNarrationMin, safeNarrationSec, totalMinutes, overtimeMinutes, actualNarrationMin + 10);
            summary = String.format(
                    "目标课时 %d 分钟 | 实际估算讲授 %d 分钟（%d 秒，超时 %d 分钟）| 建议分配：讲授 %d 分钟 + 互动 %d 分钟 + 练习/实验 %d 分钟 + 自主消化 %d 分钟",
                    totalMinutes, actualNarrationMin, safeNarrationSec, overtimeMinutes,
                    suggestedNarrationMin, interactionMin, practiceMin, selfStudyMin);
        } else if (exceedsSuggested) {
            int overSuggested = actualNarrationMin - suggestedNarrationMin;
            adjustmentAdvice = String.format(
                    "节奏提示：当前脚本实际估算讲授约 %d 分钟（%d 秒），虽未超过总课时 %d 分钟，但较建议讲授时长（%d 分钟）多出 %d 分钟，可能压缩互动与练习时间；建议适度精简部分讲解或调整倍速（系统未自动删除教学内容）。",
                    actualNarrationMin, safeNarrationSec, totalMinutes, suggestedNarrationMin, overSuggested);
            summary = String.format(
                    "目标课时 %d 分钟 | 实际估算讲授 %d 分钟（%d 秒，略高于建议讲授 %d 分钟）| 建议分配：讲授 %d 分钟 + 互动 %d 分钟 + 练习/实验 %d 分钟 + 自主消化 %d 分钟",
                    totalMinutes, actualNarrationMin, safeNarrationSec, suggestedNarrationMin,
                    suggestedNarrationMin, interactionMin, practiceMin, selfStudyMin);
        } else {
            adjustmentAdvice = "讲授节奏合理，建议结合课堂互动与随堂练习稳步推进。";
            summary = String.format(
                    "目标课时 %d 分钟 | 实际估算讲授 %d 分钟（%d 秒）| 建议分配：讲授 %d 分钟 + 互动 %d 分钟 + 练习/实验 %d 分钟 + 自主消化 %d 分钟",
                    totalMinutes, actualNarrationMin, safeNarrationSec,
                    suggestedNarrationMin, interactionMin, practiceMin, selfStudyMin);
        }
        return new TimeAllocationDTO(totalMinutes, suggestedNarrationMin, interactionMin, practiceMin, selfStudyMin,
                summary, safeNarrationSec, actualNarrationMin, exceedsTotal, overtimeMinutes, adjustmentAdvice);
    }

    private record Draft(String blockId, String knowledgePoint, SegmentRole role, String title,
                         String spokenText, List<String> citedChunkIds, String interactivePrompt,
                         List<Integer> focusCodeLines) {}

    private List<EvidenceChunkDTO> evidence(LessonSnapshotDTO snapshot) {
        try {
            var chunks = list(knowledge.searchEvidence(snapshot.projectId(), snapshot.title(), null, 6));
            var ids = chunks.stream().map(EvidenceChunkDTO::chunkId).filter(LectureScriptGenerator::present)
                    .distinct().toList();
            if (ids.isEmpty()) return List.of();
            var verified = knowledge.verifyChunkIds(snapshot.projectId(), ids);
            return chunks.stream().filter(c -> present(c.chunkId()) && Boolean.TRUE.equals(verified.get(c.chunkId())))
                    .toList();
        } catch (RuntimeException ex) {
            log.warn("Evidence unavailable for {}", snapshot.versionId(), ex);
            return List.of();
        }
    }

    static Set<String> snapshotIds(LessonSnapshotDTO snapshot) {
        Set<String> ids = new HashSet<>();
        snapshot.blocks().forEach(b -> list(b.citedChunkIds()).stream()
                .filter(LectureScriptGenerator::present).forEach(ids::add));
        return ids;
    }

    private static <T> List<T> list(List<T> values) {
        return values == null ? List.of() : values;
    }

    static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    static String text(String value, String fallback) {
        return present(value) ? value : fallback;
    }

    public static List<LectureSentenceDTO> splitSentences(String segmentId, String spokenText) {
        var sentences = new ArrayList<LectureSentenceDTO>();
        for (String part : text(spokenText, "").split("(?<=[。！？!?])(?![。！？!?])|\\R+")) {
            String sentence = part.strip();
            if (sentence.isEmpty()) continue;
            int i = sentences.size();
            String speech = SpeechTextNormalizer.toSpokenChinese(sentence);
            if (speech.isBlank()) {
                speech = sentence;
            }
            sentences.add(new LectureSentenceDTO(segmentId + "-" + i, i, sentence,
                    Math.max(1500, sentence.length() * 230), speech));
        }
        return sentences;
    }

    private static String source(LessonBlockDTO block) {
        return block.blockType() == BlockType.CODE && block.codePayload() != null
                ? text(block.codePayload().sourceCode(), "") : "";
    }

    public static boolean hasRunnableCode(LessonSnapshotDTO snapshot) {
        return list(snapshot.blocks()).stream().anyMatch(block -> present(source(block)));
    }

    static int seconds(List<LectureSegmentDTO> segments) {
        return Math.toIntExact(Math.ceilDiv(segments.stream().mapToLong(LectureSegmentDTO::estimatedDurationMs).sum(), 1000));
    }

    static LectureSegmentDTO segment(String id, int index, LessonBlockDTO block, String point, SegmentRole role,
                                     String title, String speech, String question, List<Integer> lines, List<String> ids) {
        String key = text(id, "seg-" + (index + 1));
        var sentences = splitSentences(key, speech);
        long count = source(block).lines().count();
        var focus = list(lines).stream().filter(n -> n != null && n > 0 && n <= count).distinct().toList();
        String normalizedSpeech = SpeechTextNormalizer.toSpokenChinese(speech);
        if (normalizedSpeech.isBlank()) {
            normalizedSpeech = speech.strip();
        }
        int activitySeconds = estimateActivitySeconds(block, role, question);
        return new LectureSegmentDTO(key, index, block.blockId(), block.blockType().name(),
                text(point, block.title()), role, text(title, block.title()), speech.strip(), sentences,
                list(ids).stream().filter(LectureScriptGenerator::present).distinct().toList(), question, focus,
                sentences.stream().mapToInt(LectureSentenceDTO::estimatedDurationMs).sum(),
                normalizedSpeech, activitySeconds);
    }

    private static int estimateActivitySeconds(LessonBlockDTO block, SegmentRole role, String question) {
        if (block.blockType() == BlockType.CODE) {
            return 300;
        }
        if (block.blockType() == BlockType.EXERCISE || role == SegmentRole.INTERACTIVE_QUESTION) {
            return 180;
        }
        if (present(question)) {
            return 90;
        }
        if (role == SegmentRole.SUMMARY) {
            return 120;
        }
        return 0;
    }

    private static void fallback(LessonSnapshotDTO snapshot, LessonBlockDTO b, List<LectureSegmentDTO> out) {
        String title = text(b.title(), snapshot.title());
        String body = text(b.markdownContent(), title).replaceAll("(?m)^\\s*#+\\s*|\\*\\*", "").strip();
        if (!body.matches("(?s).*[。！？!?]$")) body += "。";
        switch (b.blockType()) {
            case INTRO -> add(out, b, SegmentRole.OPENING, "同学们好！今天我们一起学习《" + snapshot.title()
                    + "》。" + body + "听的时候，想一想它和你已经学过的内容有什么联系。");
            case KNOWLEDGE -> {
                var explanation = new StringBuilder("我们先看“" + title + "”。").append(body);
                for (var term : list(b.terms())) {
                    if (present(term.formalDef())) explanation.append(term.term()).append("指的是").append(term.formalDef()).append("。");
                }
                add(out, b, SegmentRole.EXPLANATION, explanation.toString());
                String example = list(b.terms()).stream().filter(t -> present(t.plainAnalogy())).findFirst()
                        .map(t -> "怎么理解“" + t.term() + "”呢？" + t.plainAnalogy()
                                + "。请找一找，这个比喻和定义中哪些地方能对应起来？")
                        .orElse("假设有位同学说，只要记住“" + title + "”的定义就会用了。"
                                + "请你给他出一道判断题，改变一个关键条件，看看他的判断会不会跟着变。");
                add(out, b, SegmentRole.EXAMPLE, example);
                add(out, b, SegmentRole.TRANSITION, "先停一下。试着用自己的话说说“" + title
                        + "”。接下来，带着你的理解往下看。");
            }
            case CODE -> {
                add(out, b, SegmentRole.EXPLANATION, "看这段程序。" + body + "先预测结果，再逐步执行。");
                var code = source(b).lines().toList();
                if (code.isEmpty()) break;
                var focus = new LinkedHashSet<>(list(b.codePayload().suggestedBreakpoints()));
                boolean binary = false;
                for (int i = 0; i < code.size(); i++) {
                    String line = code.get(i);
                    boolean advance = line.matches(".*\\bleft\\s*=\\s*mid\\s*\\+\\s*1\\b.*");
                    binary |= advance;
                    if (advance || line.matches(".*\\b(if|while|for|return|mid)\\b.*")) focus.add(i + 1);
                }
                focus.removeIf(n -> n == null || n < 1 || n > code.size());
                if (focus.isEmpty()) focus.add(1);
                String speech = binary ? "假设中点下标是三，目标值比中点的值大。执行 left = mid + 1 后，左边界变成四，已经排除的中点就不会再参与下一轮查找了。"
                        : "我们在第" + focus.iterator().next() + "行停一下。记下此时的变量值，单步执行后，哪些值变了？为什么？";
                out.add(segment(null, out.size(), b, title, SegmentRole.EXAMPLE, title, speech, null,
                        List.copyOf(focus), b.citedChunkIds()));
            }
            case EXERCISE -> {
                String question = b.exercisePayload() == null ? body : text(b.exercisePayload().question(), body);
                out.add(segment(null, out.size(), b, title, SegmentRole.INTERACTIVE_QUESTION, title,
                        "现在请大家独立想一想。" + question + "\n请先作答，再和同桌说说你的依据。",
                        question, null, b.citedChunkIds()));
            }
            case SUMMARY -> add(out, b, SegmentRole.SUMMARY, "最后，我们一起回顾一下。" + body
                    + "课后请举一个新例子，向同学解释今天学到的方法。");
        }
    }

    private static void add(List<LectureSegmentDTO> out, LessonBlockDTO b, SegmentRole role, String speech) {
        out.add(segment(null, out.size(), b, b.title(), role, b.title(), speech, null, null, b.citedChunkIds()));
    }
}
