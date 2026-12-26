package com.teacherai.block4.render;

import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.CodeVariantDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.QualityGateItemDTO;

import com.teacherai.contract.lesson.TermGlossDTO;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The one and only lesson HTML renderer. Both
 * {@code /api/versions/{versionId}/preview} and
 * {@code exportLesson(versionId, ExportFormat.HTML)} call
 * {@link #render(LessonSnapshotDTO)} and share the cached bytes, which is what
 * makes preview and exported HTML byte-for-byte identical.
 *
 * <p>The output is fully self-contained: CSS and JS are inlined, fonts are
 * system fonts, and there is no external URL anywhere in the document.</p>
 */
@Component
public class LessonHtmlRenderer {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Z_]+)}}");
    private static final Pattern UNSAFE_LANGUAGE = Pattern.compile("[^A-Za-z0-9_+.#-]");

    private final String template;
    private final String css;
    private final String javascript;
    private final MarkdownRenderer markdownRenderer = new MarkdownRenderer();
    private final TermHighlighter termHighlighter = new TermHighlighter();

    public LessonHtmlRenderer() {
        this.template = readResource("templates/lesson.html");
        this.css = readResource("templates/lesson.css");
        this.javascript = readResource("templates/lesson.js");
    }

    public String render(LessonSnapshotDTO snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");

        List<QualityGateItemDTO> gate = snapshot.qualityGate() == null ? List.of() : snapshot.qualityGate();
        long failCount = gate.stream().filter(i -> "FAIL".equals(i.status())).count();
        long warnCount = gate.stream().filter(i -> "WARN".equals(i.status())).count();
        String gateStatus = failCount > 0 ? "FAIL" : warnCount > 0 ? "WARN" : "PASS";

        StringBuilder sections = new StringBuilder(8192);
        StringBuilder toc = new StringBuilder(1024);
        int sectionNumber = 0;
        List<LessonBlockDTO> blocks = snapshot.blocks() == null ? List.of() : snapshot.blocks();
        Map<String, TermGlossDTO> glossaryIndex = indexGlossary(snapshot.glossary(), blocks);
        for (int i = 0; i < blocks.size(); i++) {
            LessonBlockDTO block = blocks.get(i);
            if (block == null) {
                continue;
            }
            sectionNumber++;
            sections.append(renderSection(block, sectionNumber, glossaryIndex));
            toc.append(renderTocItem("sec-" + sectionNumber, sectionNumber, displayTitle(block)));
        }

        String glossary = renderGlossary(snapshot.glossary());
        if (!glossary.isEmpty()) {
            toc.append(renderTocItem("glossary", sectionNumber + 1, "本课术语"));
        }

        Map<String, String> values = new LinkedHashMap<>();
        values.put("TITLE", HtmlEscaper.escape(orDefault(snapshot.title(), "未命名课时")));
        values.put("EYEBROW", "AI 互动式教学讲义");
        values.put("META_CHIPS", renderMetaChips(snapshot, failCount, warnCount));
        values.put("OUTCOMES", renderOutcomes(snapshot.learningObjectives()));
        values.put("BLOCKS", sections.toString());
        values.put("TOC", toc.toString());
        values.put("GLOSSARY", glossary);
        values.put("STYLE", css);
        values.put("SCRIPT", javascript);
        values.put("GATE_STATUS", gateStatus);
        values.put("VERSION_ID", HtmlEscaper.escape(orEmpty(snapshot.versionId())));
        values.put("VERSION_LABEL", "第 " + snapshot.versionNo() + " 版");
        values.put("COMMIT_NOTE", HtmlEscaper.escape(orDefault(snapshot.commitNote(), "—")));
        return applyTemplate(template, values);
    }

    // ------------------------------------------------------------------
    // sections
    // ------------------------------------------------------------------

    private String renderSection(LessonBlockDTO block, int number, Map<String, TermGlossDTO> glossaryIndex) {
        String anchor = "sec-" + number;
        String type = block.blockType() == null ? "KNOWLEDGE" : block.blockType().name();
        String typeLabel = typeLabel(block.blockType());
        String eyebrow = !isBlank(block.sectionLabel()) ? block.sectionLabel() : typeLabel;

        StringBuilder out = new StringBuilder();
        out.append("<section class=\"block block--").append(type.toLowerCase(Locale.ROOT))
                .append("\" id=\"").append(anchor)
                .append("\" data-block-id=\"").append(HtmlEscaper.escapeAttribute(orEmpty(block.blockId())))
                .append("\">\n")
                .append("<p class=\"block__eyebrow\">")
                .append(HtmlEscaper.escape(orDefault(eyebrow, typeLabel)))
                .append(" <span class=\"block__type\">· ").append(HtmlEscaper.escape(type)).append("</span></p>\n")
                .append("<h2>").append(HtmlEscaper.escape(displayTitle(block))).append("</h2>\n");

        String body = renderBlockBody(block);
        body = termHighlighter.highlight(body, resolveBlockTerms(block.terms(), glossaryIndex));
        String callout = normalizeCallout(block.calloutType());
        if (callout != null) {
            body = "<div class=\"callout callout--" + callout + "\">\n" + body + "</div>\n";
        }
        out.append(body);
        out.append(renderCitations(block.citedChunkIds()));
        out.append("</section>\n");
        return out.toString();
    }

    /**
     * Builds a normalized lookup table of glossary definitions from the
     * snapshot-level glossary and all blocks so that block-local terms with
     * omitted definitions inherit the merged formal/plain explanations.
     */
    private static Map<String, TermGlossDTO> indexGlossary(List<TermGlossDTO> glossary,
                                                           List<LessonBlockDTO> blocks) {
        Map<String, TermGlossDTO> index = new LinkedHashMap<>();
        mergeTermsInto(index, glossary);
        if (blocks != null) {
            for (LessonBlockDTO block : blocks) {
                if (block != null) {
                    mergeTermsInto(index, block.terms());
                }
            }
        }
        return index;
    }

    private static void mergeTermsInto(Map<String, TermGlossDTO> index, List<TermGlossDTO> terms) {
        if (terms == null || terms.isEmpty()) {
            return;
        }
        for (TermGlossDTO term : terms) {
            if (term == null || isBlank(term.term())) {
                continue;
            }
            String key = term.term().trim();
            TermGlossDTO existing = index.get(key);
            if (existing == null) {
                index.put(key, new TermGlossDTO(key, term.formalDef(), term.plainAnalogy()));
            } else {
                String formal = isBlank(existing.formalDef()) ? term.formalDef() : existing.formalDef();
                String plain = isBlank(existing.plainAnalogy()) ? term.plainAnalogy() : existing.plainAnalogy();
                index.put(key, new TermGlossDTO(key, formal, plain));
            }
        }
    }

    private static List<TermGlossDTO> resolveBlockTerms(List<TermGlossDTO> blockTerms,
                                                        Map<String, TermGlossDTO> glossaryIndex) {
        if (blockTerms == null || blockTerms.isEmpty()) {
            return List.of();
        }
        List<TermGlossDTO> resolved = new ArrayList<>(blockTerms.size());
        for (TermGlossDTO term : blockTerms) {
            if (term == null || isBlank(term.term())) {
                continue;
            }
            String key = term.term().trim();
            TermGlossDTO merged = glossaryIndex.get(key);
            String formal = isBlank(term.formalDef()) && merged != null ? merged.formalDef() : term.formalDef();
            String plain = isBlank(term.plainAnalogy()) && merged != null ? merged.plainAnalogy() : term.plainAnalogy();
            resolved.add(new TermGlossDTO(key, formal, plain));
        }
        return resolved;
    }

    /**
     * Renders the evidence citations owned by this block as escaped, numbered
     * superscript badges. Citations are intentionally appended after term
     * highlighting so chunk IDs are never rewritten as glossary terms.
     */
    private String renderCitations(List<String> citedChunkIds) {
        if (citedChunkIds == null || citedChunkIds.isEmpty()) {
            return "";
        }
        List<String> citations = citedChunkIds.stream()
                .filter(Objects::nonNull)
                .filter(id -> !id.isBlank())
                .toList();
        if (citations.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        out.append("<footer class=\"citations\" aria-label=\"证据引用\">\n")
                .append("<span class=\"citations__label\">证据引用</span>\n");
        for (int i = 0; i < citations.size(); i++) {
            out.append("<span class=\"citation\"><sup class=\"citation__no\">")
                    .append(i + 1)
                    .append("</sup><code class=\"citation__id\">")
                    .append(HtmlEscaper.escape(citations.get(i)))
                    .append("</code></span>\n");
        }
        out.append("</footer>\n");
        return out.toString();
    }

    private String renderBlockBody(LessonBlockDTO block) {
        StringBuilder body = new StringBuilder();
        boolean isCode = block.blockType() == BlockType.CODE;
        boolean isExercise = block.blockType() == BlockType.EXERCISE;

        if (!isBlank(block.markdownContent())) {
            body.append(markdownRenderer.render(block.markdownContent()));
        } else if (!isCode && !isExercise) {
            body.append("<p class=\"empty\">（本段暂无正文）</p>\n");
        }

        if (isCode) {
            body.append(renderCode(block));
        }
        if (isExercise) {
            body.append(renderQuiz(block));
        }
        return body.toString();
    }

    private String renderTocItem(String anchor, int number, String text) {
        return "<li><a href=\"#" + anchor + "\">"
                + "<span class=\"toc__no\">" + String.format(Locale.ROOT, "%02d", number) + "</span>"
                + "<span class=\"toc__text\">" + HtmlEscaper.escape(orDefault(text, "未命名段落")) + "</span>"
                + "</a></li>\n";
    }

    private String displayTitle(LessonBlockDTO block) {
        if (!isBlank(block.title())) {
            return block.title();
        }
        if (!isBlank(block.sectionLabel())) {
            return block.sectionLabel();
        }
        return typeLabel(block.blockType());
    }

    // ------------------------------------------------------------------
    // code block: copy + variants
    // ------------------------------------------------------------------

    private String renderCode(LessonBlockDTO block) {
        CodePayloadDTO payload = block.codePayload();
        if (payload == null || (isBlank(payload.sourceCode()) && (payload.variants() == null || payload.variants().isEmpty()))) {
            return "<p class=\"empty\">（代码块内容为空）</p>\n";
        }
        List<CodeVariantDTO> variants = payload.variants() == null ? List.of() : payload.variants().stream().filter(Objects::nonNull).toList();
        String language = safeLanguage(payload.language());

        StringBuilder out = new StringBuilder();
        out.append("<div class=\"code-block\" data-code-block>\n")
                .append("<div class=\"code-block__toolbar\">\n")
                .append("<div class=\"code-tabs\" role=\"tablist\" aria-label=\"代码版本\">\n")
                .append("<button type=\"button\" class=\"code-tab is-active\" role=\"tab\" ")
                .append("aria-selected=\"true\" data-code-tab=\"base\">基础版本</button>\n");
        for (int v = 0; v < variants.size(); v++) {
            CodeVariantDTO variant = variants.get(v);
            out.append("<button type=\"button\" class=\"code-tab\" role=\"tab\" aria-selected=\"false\" ")
                    .append("data-code-tab=\"v").append(v).append("\">")
                    .append(HtmlEscaper.escape(orDefault(variant.label(), "对照 " + (v + 1))))
                    .append("</button>\n");
        }
        out.append("</div>\n")
                .append("<button type=\"button\" class=\"copy-btn\" data-copy-code>复制代码</button>\n")
                .append("</div>\n");

        out.append("<div class=\"code-panel is-active\" data-code-panel=\"base\">\n")
                .append("<pre><code class=\"language-").append(language).append("\">")
                .append(HtmlEscaper.escape(normalizeSource(payload.sourceCode())))
                .append("</code></pre>\n")
                .append("</div>\n");

        for (int v = 0; v < variants.size(); v++) {
            CodeVariantDTO variant = variants.get(v);
            Set<Integer> changed = new HashSet<>();
            List<Integer> modifiedLines = variant.modifiedLines() == null ? List.of() : variant.modifiedLines();
            for (Integer line : modifiedLines) {
                if (line != null) {
                    changed.add(line);
                }
            }
            out.append("<div class=\"code-panel\" data-code-panel=\"v").append(v).append("\" hidden>\n")
                    .append("<pre><code class=\"language-").append(language).append("\">");
            appendCodeLines(out, variant.sourceCode(), changed);
            out.append("</code></pre>\n");
            if (!isBlank(variant.changedSummary())) {
                out.append("<p class=\"code-diff\"><span class=\"code-diff__label\">这次改了什么</span>")
                        .append(HtmlEscaper.escape(variant.changedSummary())).append("</p>\n");
            }
            if (!isBlank(variant.expectedDiffNote())) {
                out.append("<p class=\"code-diff code-diff--note\"><span class=\"code-diff__label\">预期差异</span>")
                        .append(HtmlEscaper.escape(variant.expectedDiffNote())).append("</p>\n");
            }
            out.append("</div>\n");
        }

        if (!isBlank(payload.runCommandHint())) {
            out.append("<div class=\"run-hint\"><span class=\"run-hint__label\">运行提示</span>")
                    .append("<code>").append(HtmlEscaper.escape(payload.runCommandHint())).append("</code></div>\n");
        }
        out.append("</div>\n");
        return out.toString();
    }

    private void appendCodeLines(StringBuilder out, String source, Set<Integer> changedLines) {
        String normalized = normalizeSource(source);
        List<String> lines = splitSourceLines(normalized);
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                out.append('\n');
            }
            boolean changed = changedLines.contains(i + 1);
            if (changed) {
                out.append("<span class=\"code-line is-changed\">");
            }
            out.append(HtmlEscaper.escape(lines.get(i)));
            if (changed) {
                out.append("</span>");
            }
        }
    }

    // ------------------------------------------------------------------
    // exercise block
    // ------------------------------------------------------------------

    private String renderQuiz(LessonBlockDTO block) {
        ExercisePayloadDTO payload = block.exercisePayload();
        if (payload == null) {
            return "<p class=\"empty\">（自测题数据缺失）</p>\n";
        }
        StringBuilder out = new StringBuilder();
        out.append("<div class=\"quiz\" data-correct=\"")
                .append(HtmlEscaper.escapeAttribute(orEmpty(payload.correctKey()))).append("\">\n");
        if (!isBlank(payload.question())) {
            out.append("<p class=\"quiz__question\">")
                    .append(markdownRenderer.renderInline(payload.question())).append("</p>\n");
        }
        out.append("<div class=\"quiz__options\" role=\"group\" aria-label=\"自测选项\">\n");
        List<ExerciseOptionDTO> options = payload.options() == null ? List.of() : payload.options();
        for (int o = 0; o < options.size(); o++) {
            ExerciseOptionDTO option = options.get(o);
            if (option == null) {
                continue;
            }
            String key = orEmpty(option.key());
            String classes = "quiz-option";
            if (!key.isEmpty() && key.equals(payload.correctKey())) {
                classes += " is-answer";
            }
            String shownKey = key.isEmpty() ? String.valueOf((char) ('A' + o)) : key;
            out.append("<button type=\"button\" class=\"").append(classes)
                    .append("\" data-key=\"").append(HtmlEscaper.escapeAttribute(key)).append("\">")
                    .append("<span class=\"quiz-option__key\">").append(HtmlEscaper.escape(shownKey)).append("</span>")
                    .append("<span class=\"quiz-option__text\">")
                    .append(markdownRenderer.renderInline(orEmpty(option.text()))).append("</span>")
                    .append("<span class=\"quiz-option__mark\" aria-hidden=\"true\"></span>")
                    .append("</button>\n");
        }
        out.append("</div>\n")
                .append("<p class=\"quiz__feedback\" aria-live=\"polite\"></p>\n")
                .append("<div class=\"quiz__explanation\" hidden>\n")
                .append("<p><strong>正确答案：")
                .append(HtmlEscaper.escape(orEmpty(payload.correctKey()))).append("</strong></p>\n")
                .append("<p>").append(markdownRenderer.renderInline(orEmpty(payload.explanation()))).append("</p>\n")
                .append("</div>\n")
                .append("</div>\n");
        return out.toString();
    }

    // ------------------------------------------------------------------
    // glossary + header pieces
    // ------------------------------------------------------------------

    private String renderGlossary(List<TermGlossDTO> glossary) {
        List<TermGlossDTO> terms = glossary == null ? List.of() : glossary.stream()
                .filter(Objects::nonNull)
                .filter(t -> !isBlank(t.term()))
                .toList();
        if (terms.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        out.append("<section class=\"glossary\" id=\"glossary\" aria-labelledby=\"glossary-title\">\n")
                .append("<p class=\"block__eyebrow\">术语表 <span class=\"block__type\">· GLOSSARY</span></p>\n")
                .append("<h2 id=\"glossary-title\">本课术语</h2>\n")
                .append("<dl class=\"glossary__list\">\n");
        for (TermGlossDTO term : terms) {
            out.append("<div class=\"glossary__item\">\n")
                    .append("<dt>").append(HtmlEscaper.escape(term.term())).append("</dt>\n")
                    .append("<dd>\n")
                    .append("<p><span class=\"glossary__label\">专业定义</span>")
                    .append(markdownRenderer.renderInline(orDefault(term.formalDef(), "—"))).append("</p>\n")
                    .append("<p><span class=\"glossary__label\">大白话</span>")
                    .append(markdownRenderer.renderInline(orDefault(term.plainAnalogy(), "—"))).append("</p>\n")
                    .append("</dd>\n</div>\n");
        }
        out.append("</dl>\n</section>\n");
        return out.toString();
    }

    private String renderMetaChips(LessonSnapshotDTO snapshot, long failCount, long warnCount) {
        List<String> chips = new ArrayList<>();
        chips.add("第 " + snapshot.versionNo() + " 版");
        chips.add((snapshot.blocks() == null ? 0 : snapshot.blocks().size()) + " 个教学块");
        if (failCount > 0) {
            chips.add("质量闸门未通过 · " + failCount + " 项");
        } else if (warnCount > 0) {
            chips.add("质量闸门通过 · " + warnCount + " 项提醒");
        } else {
            chips.add("质量闸门通过");
        }
        return chips.stream()
                .map(chip -> "<span class=\"chip\">" + HtmlEscaper.escape(chip) + "</span>")
                .collect(Collectors.joining("\n"));
    }

    private String renderOutcomes(List<String> objectives) {
        List<String> items = objectives == null ? List.of() : objectives.stream()
                .filter(Objects::nonNull)
                .filter(s -> !s.isBlank())
                .toList();
        if (items.isEmpty()) {
            return "<li>暂无学习目标</li>";
        }
        return items.stream()
                .map(objective -> "<li>" + markdownRenderer.renderInline(objective) + "</li>")
                .collect(Collectors.joining("\n"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private String applyTemplate(String source, Map<String, String> values) {
        Matcher matcher = PLACEHOLDER.matcher(source);
        StringBuffer out = new StringBuffer(source.length() + 8192);
        while (matcher.find()) {
            String replacement = values.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement == null ? "" : replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String readResource(String path) {
        InputStream in = LessonHtmlRenderer.class.getClassLoader().getResourceAsStream(path);
        if (in == null) {
            throw new IllegalStateException("读取渲染资源失败：找不到 " + path);
        }
        try (InputStream stream = in) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取渲染资源失败：" + path, e);
        }
    }

    private static String safeLanguage(String language) {
        if (isBlank(language)) {
            return "text";
        }
        String safe = UNSAFE_LANGUAGE.matcher(language).replaceAll("");
        return safe.isEmpty() ? "text" : safe;
    }

    private static String normalizeSource(String source) {
        return source == null ? "" : source.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static List<String> splitSourceLines(String normalized) {
        if (normalized.isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>(Arrays.asList(normalized.split("\n", -1)));
        if (normalized.endsWith("\n") && !lines.isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    private static String normalizeCallout(String calloutType) {
        if (isBlank(calloutType)) {
            return null;
        }
        return switch (calloutType.trim().toLowerCase(Locale.ROOT)) {
            case "tip" -> "tip";
            case "gotcha", "warning", "pitfall" -> "gotcha";
            default -> null;
        };
    }

    private static String typeLabel(BlockType type) {
        if (type == null) {
            return "教学内容";
        }
        return switch (type) {
            case INTRO -> "引入";
            case KNOWLEDGE -> "知识讲解";
            case CODE -> "代码演示";
            case EXERCISE -> "预测自测";
            case SUMMARY -> "本课小结";
        };
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String orDefault(String value, String fallback) {
        return isBlank(value) ? fallback : value;
    }
}

