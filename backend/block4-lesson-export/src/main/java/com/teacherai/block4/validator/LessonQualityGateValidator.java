package com.teacherai.block4.validator;

import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.CodeVariantDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.QualityGateItemDTO;
import com.teacherai.contract.sandbox.CodePreflightResultDTO;
import com.teacherai.contract.sandbox.CodePreflightService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Mechanical quality gate for candidate lessons.
 *
 * <p>The order of {@link #validate(LessonCandidateDTO)} is part of the contract:
 * TITLE_AND_OBJECTIVES, BLOCK_ID_UNIQUE, CONTENT_NON_EMPTY,
 * CODE_AND_BREAKPOINT_VALID, EXERCISE_COMPLETE, CITATION_COVERAGE.
 * Every call returns exactly one deterministic item per rule; FAIL rejects the
 * commit, WARN lets it through and is persisted in the immutable snapshot.</p>
 */
@Component
public class LessonQualityGateValidator {

    public static final String TITLE_AND_OBJECTIVES = "TITLE_AND_OBJECTIVES";
    public static final String BLOCK_ID_UNIQUE = "BLOCK_ID_UNIQUE";
    public static final String CONTENT_NON_EMPTY = "CONTENT_NON_EMPTY";
    public static final String CODE_AND_BREAKPOINT_VALID = "CODE_AND_BREAKPOINT_VALID";
    public static final String EXERCISE_COMPLETE = "EXERCISE_COMPLETE";
    public static final String CITATION_COVERAGE = "CITATION_COVERAGE";

    public static final String NO_CITATION_SUGGESTION =
            "当前课时未引用知识库证据，建议绑定课件重新生成";

    private final CodePreflightService codePreflightService;

    public LessonQualityGateValidator() {
        this((CodePreflightService) null);
    }

    @Autowired
    public LessonQualityGateValidator(ObjectProvider<CodePreflightService> codePreflightServiceProvider) {
        this(codePreflightServiceProvider == null ? null : codePreflightServiceProvider.getIfAvailable());
    }

    public LessonQualityGateValidator(CodePreflightService codePreflightService) {
        this.codePreflightService = codePreflightService;
    }

    /** Six rules, always evaluated and always returned in this exact order. */
    public List<QualityGateItemDTO> validate(LessonCandidateDTO candidate) {
        List<QualityGateItemDTO> items = new ArrayList<>(6);
        items.add(validateTitleAndObjectives(candidate));
        items.add(validateBlockIds(candidate));
        items.add(validateContent(candidate));
        items.add(validateCode(candidate));
        items.add(validateExercise(candidate));
        items.add(validateCitations(candidate));
        return List.copyOf(items);
    }

    /**
     * Evaluates all six rules and rejects the candidate with a clear
     * {@link BusinessException} when any rule is FAIL. WARN items are returned
     * and persisted in the immutable snapshot instead of blocking the commit.
     */
    public List<QualityGateItemDTO> validateOrThrow(LessonCandidateDTO candidate) {
        List<QualityGateItemDTO> items = validate(candidate);
        List<QualityGateItemDTO> failures = items.stream()
                .filter(item -> "FAIL".equals(item.status()))
                .toList();
        if (!failures.isEmpty()) {
            String summary = failures.stream()
                    .map(item -> item.ruleId() + ": " + item.message()
                            + (isBlank(item.fixHint()) ? "" : "；修复建议：" + item.fixHint()))
                    .collect(Collectors.joining("；"));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("failedRules", failures.stream().map(QualityGateItemDTO::ruleId).toList());
            detail.put("qualityGate", items);
            throw new BusinessException(ErrorCode.BAD_REQUEST, "课时质量闸门未通过：" + summary, detail);
        }
        return items;
    }

    public boolean hasFailure(List<QualityGateItemDTO> items) {
        return items.stream().anyMatch(item -> "FAIL".equals(item.status()));
    }

    // ------------------------------------------------------------------
    // 1. TITLE_AND_OBJECTIVES
    // ------------------------------------------------------------------

    private QualityGateItemDTO validateTitleAndObjectives(LessonCandidateDTO candidate) {
        String title = candidate == null ? null : candidate.title();
        List<String> objectives = candidate == null || candidate.learningObjectives() == null
                ? List.of()
                : candidate.learningObjectives();
        long objectiveCount = objectives.stream().filter(Objects::nonNull).filter(s -> !isBlank(s)).count();

        if (isBlank(title)) {
            String message = "课时标题为空";
            String fixHint = "补充非空的课时标题（title）";
            if (objectiveCount < 2) {
                message += "；学习目标至少 2 条（当前 " + objectiveCount + " 条）";
                fixHint += "；补充至少 2 条可观察、可评估的学习目标";
            }
            return fail(TITLE_AND_OBJECTIVES, message, fixHint);
        }
        if (objectiveCount == 0) {
            return fail(TITLE_AND_OBJECTIVES,
                    "学习目标为空，至少需要 2 条有效学习目标",
                    "补充至少 2 条非空、可观察、可评估的学习目标");
        }
        if (objectiveCount == 1) {
            // 单条目标允许以 WARN 留痕放行：兼容历史课时，并让组长看到改进建议。
            return new QualityGateItemDTO(TITLE_AND_OBJECTIVES, "WARN",
                    "学习目标至少 2 条（当前 1 条）",
                    "补充至少 2 条可观察、可评估的学习目标");
        }
        return pass(TITLE_AND_OBJECTIVES,
                "课时标题非空，学习目标 " + objectiveCount + " 条");
    }

    // ------------------------------------------------------------------
    // 2. BLOCK_ID_UNIQUE
    // ------------------------------------------------------------------

    private QualityGateItemDTO validateBlockIds(LessonCandidateDTO candidate) {
        List<LessonBlockDTO> blocks = blocks(candidate);
        if (blocks.isEmpty()) {
            return fail(BLOCK_ID_UNIQUE,
                    "块列表为空，无法生成课时",
                    "至少提供一个含非空唯一 blockId 的教学块");
        }

        List<String> problems = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < blocks.size(); i++) {
            LessonBlockDTO block = blocks.get(i);
            int position = i + 1;
            if (block == null) {
                problems.add("第 " + position + " 个块为空");
                continue;
            }
            if (isBlank(block.blockId())) {
                problems.add("第 " + position + " 个块缺少 blockId");
            } else if (!seen.add(block.blockId())) {
                problems.add("第 " + position + " 个块的 blockId 重复：\"" + block.blockId() + "\"");
            }
        }

        if (!problems.isEmpty()) {
            return fail(BLOCK_ID_UNIQUE, join(problems),
                    "为每个教学块提供非空且在该课时内唯一的 blockId（例如 blk_intro_01），"
                            + "以保证 40901 块级修订稳定");
        }
        return pass(BLOCK_ID_UNIQUE, blocks.size() + " 个块的 blockId 均非空且唯一");
    }

    // ------------------------------------------------------------------
    // 3. CONTENT_NON_EMPTY
    // ------------------------------------------------------------------

    private QualityGateItemDTO validateContent(LessonCandidateDTO candidate) {
        List<LessonBlockDTO> blocks = blocks(candidate);
        List<String> emptyBlocks = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        boolean hasKnowledge = false;
        int checked = 0;
        for (int i = 0; i < blocks.size(); i++) {
            LessonBlockDTO block = blocks.get(i);
            if (block == null) {
                continue;
            }
            if (block.blockType() == BlockType.KNOWLEDGE) {
                hasKnowledge = true;
            }
            if (block.blockType() == BlockType.CODE) {
                continue;
            }
            checked++;
            if (isBlank(block.markdownContent())) {
                emptyBlocks.add(label(block, i));
            }
        }

        if (!emptyBlocks.isEmpty()) {
            problems.add("以下非 CODE 块缺少 markdownContent：" + join(emptyBlocks));
            hints.add("为 INTRO / KNOWLEDGE / EXERCISE / SUMMARY 块补充 Markdown 正文内容");
        }
        if (!hasKnowledge) {
            problems.add("至少需要包含一个 KNOWLEDGE 知识点块");
            hints.add("至少提供一个 blockType=KNOWLEDGE 且 markdownContent 非空的知识点块");
        }
        if (!problems.isEmpty()) {
            return fail(CONTENT_NON_EMPTY, join(problems), join(hints));
        }
        return pass(CONTENT_NON_EMPTY,
                checked + " 个非 CODE 块均含 Markdown 正文，且包含 KNOWLEDGE 知识点块");
    }

    // ------------------------------------------------------------------
    // 4. CODE_AND_BREAKPOINT_VALID
    // ------------------------------------------------------------------

    private QualityGateItemDTO validateCode(LessonCandidateDTO candidate) {
        List<LessonBlockDTO> codeBlocks = blocks(candidate).stream()
                .filter(Objects::nonNull)
                .filter(block -> block.blockType() == BlockType.CODE)
                .toList();
        if (codeBlocks.isEmpty()) {
            return pass(CODE_AND_BREAKPOINT_VALID, "未包含 CODE 块");
        }

        List<String> problems = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        for (int i = 0; i < codeBlocks.size(); i++) {
            LessonBlockDTO block = codeBlocks.get(i);
            String label = label(block, i);
            CodePayloadDTO payload = block.codePayload();
            if (payload == null) {
                problems.add(label + " 缺少 codePayload（language 与 sourceCode 不可为空）");
                hints.add(label + " 需提供非空 language 与 sourceCode");
                continue;
            }
            if (isBlank(payload.language())) {
                problems.add(label + " 缺少非空 language");
                hints.add(label + " 需提供非空 language（如 python、java）");
            }
            if (isBlank(payload.sourceCode())) {
                problems.add(label + " 缺少非空 sourceCode");
                hints.add(label + " 需提供非空 sourceCode");
                continue;
            }

            int totalLines = lineCount(payload.sourceCode());
            List<Integer> breakpoints = payload.suggestedBreakpoints();
            List<String> badBreakpoints = invalidLineNumbers(breakpoints, totalLines);
            if (!badBreakpoints.isEmpty()) {
                problems.add(label + " 的 suggestedBreakpoints 越界：[" + join(badBreakpoints)
                        + "]（源码共 " + totalLines + " 行，合法范围 1.." + totalLines + "）");
                hints.add(label + " 的源码共 " + totalLines + " 行，请将 suggestedBreakpoints 的行号调整到 1.."
                        + totalLines + " 之间（越界值：[" + join(badBreakpoints) + "]）");
            }
            if (codePreflightService != null && isPythonLanguage(payload.language())) {
                CodePreflightResultDTO preflight = codePreflightService.preflight(payload.language(), payload.sourceCode());
                if (preflight != null && !preflight.valid()) {
                    problems.add(label + " 的基准代码未通过沙箱兼容预检：" + preflight.message());
                    hints.add("请修正 " + label + " 中不被沙箱支持的语法或受限标识符，确保可直接运行调试");
                }
            }

            List<CodeVariantDTO> variants = payload.variants() == null ? List.of() : payload.variants();
            for (int v = 0; v < variants.size(); v++) {
                CodeVariantDTO variant = variants.get(v);
                String variantLabel = label + " 的变体「"
                        + (variant != null && !isBlank(variant.label()) ? variant.label() : "变体" + (v + 1))
                        + "」";
                if (variant == null) {
                    problems.add(label + " 的第 " + (v + 1) + " 个变体为空");
                    hints.add(label + " 的第 " + (v + 1) + " 个变体需提供源码与 modifiedLines");
                    continue;
                }
                if (isBlank(variant.sourceCode())) {
                    problems.add(variantLabel + " 缺少非空 sourceCode");
                    hints.add(variantLabel + " 需提供非空 sourceCode");
                    continue;
                }
                int variantLines = lineCount(variant.sourceCode());
                List<String> badModifiedLines = invalidLineNumbers(variant.modifiedLines(), variantLines);
                if (!badModifiedLines.isEmpty()) {
                    problems.add(variantLabel + " 的 modifiedLines 越界：[" + join(badModifiedLines)
                            + "]（源码共 " + variantLines + " 行，合法范围 1.." + variantLines + "）");
                    hints.add(variantLabel + " 的源码共 " + variantLines + " 行，请将 modifiedLines 调整到 1.."
                            + variantLines + " 之间（行号上限 " + variantLines + "，越界值：["
                            + join(badModifiedLines) + "]）");
                }
                if (codePreflightService != null && isPythonLanguage(payload.language())) {
                    CodePreflightResultDTO variantPreflight = codePreflightService.preflight(payload.language(), variant.sourceCode());
                    if (variantPreflight != null && !variantPreflight.valid()) {
                        problems.add(variantLabel + " 未通过沙箱兼容预检：" + variantPreflight.message());
                        hints.add("请修正 " + variantLabel + " 中不被沙箱支持的语法或受限标识符");
                    }
                }
            }
        }

        if (!problems.isEmpty()) {
            return fail(CODE_AND_BREAKPOINT_VALID, join(problems), join(hints));
        }
        return pass(CODE_AND_BREAKPOINT_VALID,
                codeBlocks.size() + " 个 CODE 块的源码、断点与变体行号均合法");
    }

    private List<String> invalidLineNumbers(List<Integer> lineNumbers, int totalLines) {
        List<String> bad = new ArrayList<>();
        if (lineNumbers == null) {
            return bad;
        }
        for (Integer line : lineNumbers) {
            if (line == null) {
                bad.add("null");
            } else if (line < 1 || line > totalLines) {
                bad.add(String.valueOf(line));
            }
        }
        return bad;
    }

    /**
     * 1-based line count matching the renderer and {@code String.lines()}:
     * a single trailing newline does not add an extra line.
     */
    public static int lineCount(String source) {
        if (source == null || source.isEmpty()) {
            return 0;
        }
        String normalized = source.replace("\r\n", "\n").replace('\r', '\n');
        int newlines = 0;
        for (int i = 0; i < normalized.length(); i++) {
            if (normalized.charAt(i) == '\n') {
                newlines++;
            }
        }
        if (normalized.endsWith("\n")) {
            return Math.max(1, newlines);
        }
        return newlines + 1;
    }

    // ------------------------------------------------------------------
    // 5. EXERCISE_COMPLETE
    // ------------------------------------------------------------------

    private QualityGateItemDTO validateExercise(LessonCandidateDTO candidate) {
        List<LessonBlockDTO> exerciseBlocks = blocks(candidate).stream()
                .filter(Objects::nonNull)
                .filter(block -> block.blockType() == BlockType.EXERCISE)
                .toList();
        if (exerciseBlocks.isEmpty()) {
            return pass(EXERCISE_COMPLETE, "未包含 EXERCISE 块");
        }

        List<String> problems = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        for (int i = 0; i < exerciseBlocks.size(); i++) {
            LessonBlockDTO block = exerciseBlocks.get(i);
            String label = label(block, i);
            ExercisePayloadDTO payload = block.exercisePayload();
            if (payload == null) {
                problems.add(label + " 缺少 exercisePayload");
                hints.add(label + " 需补全 options（至少 2 个）、correctKey 与 explanation");
                continue;
            }
            if (isBlank(payload.question())) {
                problems.add(label + " 缺少非空题干 question");
                hints.add(label + " 需提供清晰的随堂测验题干");
            }

            List<ExerciseOptionDTO> options = payload.options() == null ? List.of() : payload.options();
            if (options.size() < 2) {
                problems.add(label + " 的选项不足 2 个（当前 " + options.size() + " 个）");
                hints.add(label + " 至少提供 2 个选项");
            }
            Set<String> optionKeys = new LinkedHashSet<>();
            for (int o = 0; o < options.size(); o++) {
                ExerciseOptionDTO option = options.get(o);
                if (option == null) {
                    problems.add(label + " 的第 " + (o + 1) + " 个选项为空");
                    hints.add(label + " 的每个选项都需包含 key 与 text");
                    continue;
                }
                String optionKey = option.key();
                if (isBlank(optionKey)) {
                    problems.add(label + " 的第 " + (o + 1) + " 个选项缺少 key");
                    hints.add(label + " 的第 " + (o + 1) + " 个选项需提供非空 key");
                } else if (!optionKeys.add(optionKey)) {
                    problems.add(label + " 的选项 key 重复：\"" + optionKey + "\"");
                    hints.add(label + " 的每个选项 key 必须唯一（重复值：\"" + optionKey + "\"）");
                }
                if (isBlank(option.text())) {
                    problems.add(label + " 的第 " + (o + 1) + " 个选项缺少 text");
                    hints.add(label + " 的第 " + (o + 1) + " 个选项需提供非空 text");
                }
            }

            String correctKey = payload.correctKey();
            if (isBlank(correctKey)) {
                problems.add(label + " 缺少 correctKey");
                hints.add(label + " 需指定正确答案的 key");
            } else if (!optionKeys.contains(correctKey)) {
                problems.add(label + " 的 correctKey=\"" + correctKey + "\" 不在选项中（可用："
                        + optionKeys + "）");
                hints.add(label + " 的 correctKey 必须是选项 key 之一（可用：" + optionKeys + "）");
            }
            if (isBlank(payload.explanation())) {
                problems.add(label + " 缺少 explanation 解析");
                hints.add(label + " 需提供非空的 explanation 解析，帮助学生理解为什么");
            }
        }

        if (!problems.isEmpty()) {
            return fail(EXERCISE_COMPLETE, join(problems), join(hints));
        }
        return pass(EXERCISE_COMPLETE,
                exerciseBlocks.size() + " 个 EXERCISE 块的选项、正确答案与解析完整");
    }

    // ------------------------------------------------------------------
    // 6. CITATION_COVERAGE
    // ------------------------------------------------------------------

    private QualityGateItemDTO validateCitations(LessonCandidateDTO candidate) {
        List<LessonBlockDTO> blocks = blocks(candidate);
        long cited = blocks.stream()
                .filter(Objects::nonNull)
                .filter(block -> block.citedChunkIds() != null && block.citedChunkIds().stream()
                        .anyMatch(chunkId -> chunkId != null && !chunkId.isBlank()))
                .count();
        if (cited == 0) {
            return new QualityGateItemDTO(CITATION_COVERAGE, "WARN",
                    NO_CITATION_SUGGESTION, NO_CITATION_SUGGESTION);
        }
        return pass(CITATION_COVERAGE,
                cited + " / " + blocks.size() + " 个块引用了知识库证据");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static List<LessonBlockDTO> blocks(LessonCandidateDTO candidate) {
        return candidate == null || candidate.blocks() == null ? List.of() : candidate.blocks();
    }

    private static String label(LessonBlockDTO block, int index) {
        String id = block == null || isBlank(block.blockId()) ? "第" + (index + 1) + "个块" : block.blockId();
        String type = block == null || block.blockType() == null ? "" : "(" + block.blockType() + ")";
        return id + type;
    }

    private static QualityGateItemDTO pass(String rule, String message) {
        return new QualityGateItemDTO(rule, "PASS", message, "");
    }

    private static QualityGateItemDTO fail(String rule, String message, String fixHint) {
        return new QualityGateItemDTO(rule, "FAIL", message, fixHint);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean isPythonLanguage(String language) {
        return language == null || language.isBlank() || "python".equalsIgnoreCase(language.trim());
    }

    private static String join(List<String> parts) {
        return parts.stream().collect(Collectors.joining("；"));
    }

}


