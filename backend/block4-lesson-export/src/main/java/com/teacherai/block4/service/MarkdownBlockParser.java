package com.teacherai.block4.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性、零外部依赖的 Markdown 块级与行内结构解析器，专为 DOCX / PPTX 富文本导出设计。
 *
 * <p>保留代码块与行内代码的原始字符内容（不通过正则粗暴删除符号），
 * 正确识别标题层级、有序/无序列表、引用块、围栏代码块、Markdown 表格、分割线、
 * 粗体、斜体、粗斜体、行内代码与链接，并兼容数学公式与特殊字符。</p>
 */
final class MarkdownBlockParser {

    private static final Pattern FENCE = Pattern.compile("^\\s*(```|~~~)\\s*([^\\s`]*).*$");
    private static final Pattern HEADING = Pattern.compile("^\\s*(#{1,6})\\s+(.*?)\\s*#*$");
    private static final Pattern UNORDERED = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern ORDERED = Pattern.compile("^(\\s*)(\\d+[.)])\\s+(.*)$");
    private static final Pattern HR = Pattern.compile("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?\\s*$");

    private MarkdownBlockParser() {
    }

    enum InlineStyle {
        PLAIN,
        BOLD,
        ITALIC,
        BOLD_ITALIC,
        CODE
    }

    record InlineSpan(String text, InlineStyle style) {
    }

    sealed interface MdBlock permits HeadingBlock, ParagraphBlock, BulletItemBlock,
            OrderedItemBlock, QuoteBlock, CodeBlock, TableBlock, RuleBlock {
    }

    record HeadingBlock(int level, List<InlineSpan> spans) implements MdBlock {
    }

    record ParagraphBlock(List<InlineSpan> spans) implements MdBlock {
    }

    record BulletItemBlock(int indentLevel, List<InlineSpan> spans) implements MdBlock {
    }

    record OrderedItemBlock(String marker, int indentLevel, List<InlineSpan> spans) implements MdBlock {
    }

    record QuoteBlock(List<InlineSpan> spans) implements MdBlock {
    }

    record CodeBlock(String language, List<String> lines) implements MdBlock {
    }

    record TableBlock(List<List<InlineSpan>> headers, List<List<List<InlineSpan>>> rows) implements MdBlock {
    }

    record RuleBlock() implements MdBlock {
    }

    static List<MdBlock> parse(String markdown) {
        List<MdBlock> blocks = new ArrayList<>();
        if (markdown == null || markdown.isBlank()) {
            return blocks;
        }
        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];

            Matcher fence = FENCE.matcher(line);
            if (fence.matches()) {
                String marker = fence.group(1);
                String lang = fence.group(2) == null ? "" : fence.group(2).trim();
                i++;
                List<String> codeLines = new ArrayList<>();
                while (i < lines.length && !lines[i].trim().startsWith(marker)) {
                    codeLines.add(lines[i]);
                    i++;
                }
                if (i < lines.length) {
                    i++; // skip closing fence
                }
                blocks.add(new CodeBlock(lang, List.copyOf(codeLines)));
                continue;
            }

            if (line.isBlank()) {
                i++;
                continue;
            }

            // Markdown table: header row + separator row
            if (i + 1 < lines.length && isTableRow(line) && TABLE_SEPARATOR.matcher(lines[i + 1]).matches()) {
                List<List<InlineSpan>> headers = parseTableCells(line);
                i += 2;
                List<List<List<InlineSpan>>> rows = new ArrayList<>();
                while (i < lines.length && !lines[i].isBlank() && isTableRow(lines[i])) {
                    rows.add(parseTableCells(lines[i]));
                    i++;
                }
                blocks.add(new TableBlock(headers, rows));
                continue;
            }

            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                int level = heading.group(1).length();
                blocks.add(new HeadingBlock(level, parseInline(heading.group(2).trim())));
                i++;
                continue;
            }

            if (HR.matcher(line).matches()) {
                blocks.add(new RuleBlock());
                i++;
                continue;
            }

            if (line.trim().startsWith(">")) {
                List<String> quoteLines = new ArrayList<>();
                while (i < lines.length && lines[i].trim().startsWith(">")) {
                    String content = lines[i].trim().substring(1);
                    if (content.startsWith(" ")) {
                        content = content.substring(1);
                    }
                    if (!content.isBlank()) {
                        quoteLines.add(content.trim());
                    }
                    i++;
                }
                if (!quoteLines.isEmpty()) {
                    blocks.add(new QuoteBlock(parseInline(String.join("\n", quoteLines))));
                }
                continue;
            }

            Matcher ul = UNORDERED.matcher(line);
            if (ul.matches()) {
                int indent = ul.group(1).length() / 2;
                blocks.add(new BulletItemBlock(indent, parseInline(ul.group(2).trim())));
                i++;
                continue;
            }

            Matcher ol = ORDERED.matcher(line);
            if (ol.matches()) {
                int indent = ol.group(1).length() / 2;
                String marker = ol.group(2);
                blocks.add(new OrderedItemBlock(marker, indent, parseInline(ol.group(3).trim())));
                i++;
                continue;
            }

            // Collect regular paragraph lines until blank line or another block marker
            StringBuilder para = new StringBuilder();
            while (i < lines.length) {
                String cur = lines[i];
                if (cur.isBlank()
                        || FENCE.matcher(cur).matches()
                        || HEADING.matcher(cur).matches()
                        || HR.matcher(cur).matches()
                        || cur.trim().startsWith(">")
                        || UNORDERED.matcher(cur).matches()
                        || ORDERED.matcher(cur).matches()
                        || (i + 1 < lines.length && isTableRow(cur) && TABLE_SEPARATOR.matcher(lines[i + 1]).matches())) {
                    break;
                }
                if (!para.isEmpty()) {
                    para.append('\n');
                }
                para.append(cur.trim());
                i++;
            }
            if (!para.isEmpty()) {
                blocks.add(new ParagraphBlock(parseInline(para.toString())));
            } else {
                i++;
            }
        }
        return blocks;
    }

    static List<InlineSpan> parseInline(String raw) {
        List<InlineSpan> spans = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return spans;
        }
        StringBuilder buf = new StringBuilder();
        int n = raw.length();
        int i = 0;

        while (i < n) {
            char ch = raw.charAt(i);

            // Escaped markdown punctuation: \* \` \_ \[ \]
            if (ch == '\\' && i + 1 < n && "\\`*_{}[]()#+-.!|".indexOf(raw.charAt(i + 1)) >= 0) {
                buf.append(raw.charAt(i + 1));
                i += 2;
                continue;
            }

            // Inline code: `...` (highest precedence; inner characters kept verbatim)
            if (ch == '`') {
                int close = raw.indexOf('`', i + 1);
                if (close > i + 1) {
                    flushPlain(spans, buf);
                    spans.add(new InlineSpan(raw.substring(i + 1, close), InlineStyle.CODE));
                    i = close + 1;
                    continue;
                }
            }

            // Markdown link: [text](url) -> keep readable text
            if (ch == '[') {
                int closeBracket = raw.indexOf(']', i + 1);
                if (closeBracket > i + 1 && closeBracket + 1 < n && raw.charAt(closeBracket + 1) == '(') {
                    int closeParen = raw.indexOf(')', closeBracket + 2);
                    if (closeParen > closeBracket + 2) {
                        String label = raw.substring(i + 1, closeBracket);
                        String url = raw.substring(closeBracket + 2, closeParen).trim();
                        buf.append(label);
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            buf.append(" (").append(url).append(')');
                        }
                        i = closeParen + 1;
                        continue;
                    }
                }
            }

            // Bold + Italic: ***...***
            if (raw.startsWith("***", i)) {
                int close = raw.indexOf("***", i + 3);
                if (close > i + 3) {
                    flushPlain(spans, buf);
                    spans.add(new InlineSpan(raw.substring(i + 3, close), InlineStyle.BOLD_ITALIC));
                    i = close + 3;
                    continue;
                }
            }

            // Bold: **...**
            if (raw.startsWith("**", i)) {
                int close = findClosingMarker(raw, "**", i + 2);
                if (close > i + 2) {
                    flushPlain(spans, buf);
                    spans.add(new InlineSpan(raw.substring(i + 2, close), InlineStyle.BOLD));
                    i = close + 2;
                    continue;
                }
            }

            // Italic: *...* (must not have space immediately after opening * or before closing *, preserving math 2 * 3)
            if (ch == '*' && i + 1 < n && !Character.isWhitespace(raw.charAt(i + 1)) && raw.charAt(i + 1) != '*') {
                int close = findItalicClose(raw, i + 1);
                if (close > i + 1) {
                    flushPlain(spans, buf);
                    spans.add(new InlineSpan(raw.substring(i + 1, close), InlineStyle.ITALIC));
                    i = close + 1;
                    continue;
                }
            }

            buf.append(ch);
            i++;
        }
        flushPlain(spans, buf);
        return spans;
    }

    static String toPlainText(List<InlineSpan> spans) {
        StringBuilder sb = new StringBuilder();
        for (InlineSpan span : spans) {
            sb.append(span.text());
        }
        return sb.toString();
    }

    private static void flushPlain(List<InlineSpan> spans, StringBuilder buf) {
        if (!buf.isEmpty()) {
            spans.add(new InlineSpan(buf.toString(), InlineStyle.PLAIN));
            buf.setLength(0);
        }
    }

    private static int findClosingMarker(String raw, String marker, int fromIndex) {
        int idx = raw.indexOf(marker, fromIndex);
        while (idx >= 0) {
            // Do not cross backtick-enclosed spans without matching properly: simple check
            if (idx > fromIndex) {
                return idx;
            }
            idx = raw.indexOf(marker, idx + marker.length());
        }
        return -1;
    }

    private static int findItalicClose(String raw, int fromIndex) {
        for (int j = fromIndex; j < raw.length(); j++) {
            char c = raw.charAt(j);
            if (c == '\n') {
                return -1;
            }
            if (c == '*' && !Character.isWhitespace(raw.charAt(j - 1))) {
                if (j + 1 >= raw.length() || raw.charAt(j + 1) != '*') {
                    return j;
                }
            }
        }
        return -1;
    }

    private static boolean isTableRow(String line) {
        String trimmed = line.trim();
        return trimmed.contains("|") && trimmed.split("\\|", -1).length >= 2;
    }

    private static List<List<InlineSpan>> parseTableCells(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("|")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("|")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String[] parts = trimmed.split("\\|", -1);
        List<List<InlineSpan>> cells = new ArrayList<>(parts.length);
        for (String part : parts) {
            cells.add(parseInline(part.trim()));
        }
        return cells;
    }
}
