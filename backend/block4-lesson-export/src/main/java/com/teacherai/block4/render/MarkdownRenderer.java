package com.teacherai.block4.render;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, dependency-free Markdown subset renderer for lesson blocks.
 *
 * <p>Security order is non-negotiable: the full input is HTML-escaped first,
 * then Markdown constructs are expanded into semantic tags. Raw HTML can
 * therefore never pass through. Supported constructs: ATX headings, bold,
 * inline code, fenced code blocks, unordered/ordered lists, blockquotes,
 * horizontal rules and paragraphs. Single line breaks become {@code <br>} so
 * teaching text keeps its authored line structure without pre-wrap styling.</p>
 */
public final class MarkdownRenderer {

    private static final Pattern FENCE = Pattern.compile("^\\s*(```|~~~)\\s*([^\\s`]*).*$");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern UNORDERED = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern ORDERED = Pattern.compile("^\\s*\\d+[.)]\\s+(.*)$");
    private static final Pattern HORIZONTAL_RULE = Pattern.compile("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?\\s*$");
    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*|__(.+?)__");
    private static final Pattern STRIKE = Pattern.compile("~~(.+?)~~");
    private static final Pattern ITALIC = Pattern.compile("(?<!\\*)\\*(?!\\s)([^\\*\\n]+?)(?<!\\s)\\*(?!\\*)");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)");
    private static final Pattern BLOCK_MATH_BRACKET = Pattern.compile("\\\\\\[([\\s\\S]*?)\\\\]");
    private static final Pattern BLOCK_MATH_DOLLAR = Pattern.compile("\\$\\$([\\s\\S]*?)\\$\\$");
    private static final Pattern INLINE_MATH_PAREN = Pattern.compile("\\\\\\(([\\s\\S]*?)\\\\\\)");
    private static final Pattern INLINE_MATH_DOLLAR = Pattern.compile("(?<!\\\\)\\$([^$\\n]+?)(?<!\\\\)\\$(?!\\d)");
    private static final Pattern SAFE_LANGUAGE = Pattern.compile("[^A-Za-z0-9_+.#-]");

    public String render(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = Arrays.asList(normalized.split("\n", -1));
        StringBuilder out = new StringBuilder(normalized.length() * 2);
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);

            Matcher fence = FENCE.matcher(line);
            if (fence.matches()) {
                String marker = fence.group(1);
                String language = fence.group(2);
                i++;
                List<String> codeLines = new ArrayList<>();
                while (i < lines.size() && !lines.get(i).trim().startsWith(marker)) {
                    codeLines.add(lines.get(i));
                    i++;
                }
                if (i < lines.size()) {
                    i++; // closing fence
                }
                out.append("<pre><code");
                if (!language.isBlank()) {
                    String safeLanguage = SAFE_LANGUAGE.matcher(language).replaceAll("");
                    if (!safeLanguage.isEmpty()) {
                        out.append(" class=\"language-").append(safeLanguage).append("\"");
                    }
                }
                out.append('>')
                        .append(HtmlEscaper.escape(String.join("\n", codeLines)))
                        .append("</code></pre>\n");
                continue;
            }

            if (line.isBlank()) {
                i++;
                continue;
            }

            // Markdown table: header row + separator row
            if (i + 1 < lines.size() && isTableRow(line) && TABLE_SEPARATOR.matcher(lines.get(i + 1)).matches()) {
                List<String> headers = splitTableCells(line);
                i += 2;
                List<List<String>> rows = new ArrayList<>();
                while (i < lines.size() && !lines.get(i).isBlank() && isTableRow(lines.get(i))) {
                    rows.add(splitTableCells(lines.get(i)));
                    i++;
                }
                out.append("<div class=\"md-table-wrap\"><table class=\"md-table\"><thead><tr>");
                for (String header : headers) {
                    out.append("<th>").append(parseInline(header)).append("</th>");
                }
                out.append("</tr></thead><tbody>\n");
                for (List<String> row : rows) {
                    out.append("<tr>");
                    int cols = Math.max(headers.size(), row.size());
                    for (int c = 0; c < cols; c++) {
                        String cell = c < row.size() ? row.get(c) : "";
                        out.append("<td>").append(parseInline(cell)).append("</td>");
                    }
                    out.append("</tr>\n");
                }
                out.append("</tbody></table></div>\n");
                continue;
            }

            // Standalone multi-line display math: \[ ... \] or $$ ... $$
            String trimmedLine = line.trim();
            if ((trimmedLine.equals("\\[") || trimmedLine.equals("$$")) && i + 1 < lines.size()) {
                String closer = trimmedLine.equals("\\[") ? "\\]" : "$$";
                int j = i + 1;
                List<String> mathLines = new ArrayList<>();
                while (j < lines.size() && !lines.get(j).trim().equals(closer)) {
                    mathLines.add(lines.get(j));
                    j++;
                }
                if (j < lines.size()) {
                    out.append(MathFormatHelper.renderHtmlMath(String.join(" ", mathLines), true)).append('\n');
                    i = j + 1;
                    continue;
                }
            }

            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                int markdownLevel = heading.group(1).length();
                // Lesson page already owns h1; Markdown headings start at h3.
                int htmlLevel = Math.min(6, Math.max(3, markdownLevel + 2));
                out.append("<h").append(htmlLevel).append('>')
                        .append(parseInline(heading.group(2).trim()))
                        .append("</h").append(htmlLevel).append(">\n");
                i++;
                continue;
            }

            if (HORIZONTAL_RULE.matcher(line).matches()) {
                out.append("<hr>\n");
                i++;
                continue;
            }

            if (line.trim().startsWith(">")) {
                List<String> quoted = new ArrayList<>();
                while (i < lines.size() && lines.get(i).trim().startsWith(">")) {
                    String content = lines.get(i).trim().substring(1);
                    if (content.startsWith(" ")) {
                        content = content.substring(1);
                    }
                    quoted.add(content);
                    i++;
                }
                out.append("<blockquote>\n")
                        .append(render(String.join("\n", quoted)))
                        .append("</blockquote>\n");
                continue;
            }

            if (UNORDERED.matcher(line).matches()) {
                out.append("<ul>\n");
                while (i < lines.size()) {
                    Matcher item = UNORDERED.matcher(lines.get(i));
                    if (!item.matches()) {
                        break;
                    }
                    out.append("<li>").append(parseInline(item.group(1).trim())).append("</li>\n");
                    i++;
                }
                out.append("</ul>\n");
                continue;
            }

            if (ORDERED.matcher(line).matches()) {
                out.append("<ol>\n");
                while (i < lines.size()) {
                    Matcher item = ORDERED.matcher(lines.get(i));
                    if (!item.matches()) {
                        break;
                    }
                    out.append("<li>").append(parseInline(item.group(1).trim())).append("</li>\n");
                    i++;
                }
                out.append("</ol>\n");
                continue;
            }

            // Paragraph: collect until a blank line or another block construct.
            List<String> paragraph = new ArrayList<>();
            while (i < lines.size()) {
                String current = lines.get(i);
                if (current.isBlank()
                        || FENCE.matcher(current).matches()
                        || HEADING.matcher(current).matches()
                        || HORIZONTAL_RULE.matcher(current).matches()
                        || current.trim().startsWith(">")
                        || UNORDERED.matcher(current).matches()
                        || ORDERED.matcher(current).matches()
                        || (i + 1 < lines.size() && isTableRow(current) && TABLE_SEPARATOR.matcher(lines.get(i + 1)).matches())) {
                    break;
                }
                paragraph.add(current);
                i++;
            }
            if (!paragraph.isEmpty()) {
                out.append("<p>");
                for (int p = 0; p < paragraph.size(); p++) {
                    if (p > 0) {
                        out.append("<br>");
                    }
                    out.append(parseInline(paragraph.get(p)));
                }
                out.append("</p>\n");
            } else {
                // Defensive progress guarantee: never loop forever on an
                // unexpected construct.
                i++;
            }
        }
        return out.toString();
    }

    /** 供标题、目标、测验题干、选项、解析、术语释义等行内区域复用 Markdown 与公式渲染。 */
    public String renderInline(String raw) {
        return parseInline(raw);
    }

    /**
     * Escapes raw text first (except code & math placeholders extracted safely),
     * then expands inline code, math formulas, links, bold, italic, and strikethrough.
     */
    private String parseInline(String raw) {
        String source = raw == null ? "" : raw;
        List<String> protectedHtml = new ArrayList<>();
        StringBuilder staged = new StringBuilder(source.length() + 16);

        // 1. Protect inline code first so math/markdown inside `...` is never parsed
        int index = 0;
        while (index < source.length()) {
            int open = source.indexOf('`', index);
            if (open < 0) {
                staged.append(source.substring(index));
                break;
            }
            int close = source.indexOf('`', open + 1);
            if (close < 0) {
                staged.append(source.substring(index));
                break;
            }
            staged.append(source, index, open);
            String code = source.substring(open + 1, close);
            if (code.isEmpty()) {
                staged.append("``");
            } else {
                String token = "\u0000CODE" + protectedHtml.size() + "\u0000";
                protectedHtml.add("<code>" + HtmlEscaper.escape(code) + "</code>");
                staged.append(token);
            }
            index = close + 1;
        }

        // 2. Protect safe Markdown links [label](https://...) BEFORE math so URLs never get math HTML injected
        String withLinksProtected = protectLinks(staged.toString(), protectedHtml);

        // 3. Extract and render LaTeX math expressions safely before HTML escaping/emphasis
        String withMathTokens = extractMathTokens(withLinksProtected, protectedHtml);

        // 4. Escape remaining prose and expand Markdown inline formatting
        String formatted = applyInlineFormatting(HtmlEscaper.escape(withMathTokens));

        // 5. Restore protected code, link, and math HTML fragments
        for (int i = 0; i < protectedHtml.size(); i++) {
            formatted = formatted.replace("\u0000CODE" + i + "\u0000", protectedHtml.get(i));
            formatted = formatted.replace("\u0000LINK" + i + "\u0000", protectedHtml.get(i));
            formatted = formatted.replace("\u0000MATH" + i + "\u0000", protectedHtml.get(i));
        }
        return formatted;
    }

    private String protectLinks(String text, List<String> protectedHtml) {
        if (text.indexOf('[') < 0 || !text.contains("](")) {
            return text;
        }
        Matcher matcher = LINK.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String label = matcher.group(1);
            String url = matcher.group(2);
            int idx = protectedHtml.size();
            String renderedLabel = parseInline(label);
            protectedHtml.add("<a href=\"" + HtmlEscaper.escape(url)
                    + "\" target=\"_blank\" rel=\"noopener noreferrer\">" + renderedLabel + "</a>");
            matcher.appendReplacement(sb, Matcher.quoteReplacement("\u0000LINK" + idx + "\u0000"));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String extractMathTokens(String text, List<String> protectedHtml) {
        String current = replaceMath(text, BLOCK_MATH_BRACKET, true, protectedHtml, false);
        current = replaceMath(current, BLOCK_MATH_DOLLAR, true, protectedHtml, false);
        current = replaceMath(current, INLINE_MATH_PAREN, false, protectedHtml, false);
        current = replaceMath(current, INLINE_MATH_DOLLAR, false, protectedHtml, true);
        return current;
    }

    private static String replaceMath(String text, Pattern pattern, boolean displayMode,
                                      List<String> protectedHtml, boolean rejectEdgeWhitespace) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String inner = matcher.group(1);
            if (rejectEdgeWhitespace && (inner.isBlank()
                    || Character.isWhitespace(inner.charAt(0))
                    || Character.isWhitespace(inner.charAt(inner.length() - 1)))) {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group(0)));
                continue;
            }
            int idx = protectedHtml.size();
            protectedHtml.add(MathFormatHelper.renderHtmlMath(inner, displayMode));
            matcher.appendReplacement(sb, Matcher.quoteReplacement("\u0000MATH" + idx + "\u0000"));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String applyInlineFormatting(String text) {
        String result = text;
        if (result.indexOf('[') >= 0 && result.contains("](")) {
            Matcher linkMatcher = LINK.matcher(result);
            StringBuilder sb = new StringBuilder();
            while (linkMatcher.find()) {
                String label = linkMatcher.group(1);
                String url = linkMatcher.group(2);
                linkMatcher.appendReplacement(sb, Matcher.quoteReplacement(
                        "<a href=\"" + url + "\" target=\"_blank\" rel=\"noopener noreferrer\">" + label + "</a>"));
            }
            linkMatcher.appendTail(sb);
            result = sb.toString();
        }
        if (result.contains("**") || result.contains("__")) {
            Matcher boldMatcher = BOLD.matcher(result);
            StringBuilder sb = new StringBuilder();
            while (boldMatcher.find()) {
                String content = boldMatcher.group(1) != null ? boldMatcher.group(1) : boldMatcher.group(2);
                boldMatcher.appendReplacement(sb, Matcher.quoteReplacement("<strong>" + content + "</strong>"));
            }
            boldMatcher.appendTail(sb);
            result = sb.toString();
        }
        if (result.contains("~~")) {
            result = STRIKE.matcher(result).replaceAll("<del>$1</del>");
        }
        if (result.indexOf('*') >= 0) {
            result = ITALIC.matcher(result).replaceAll("<em>$1</em>");
        }
        return result;
    }

    private static boolean isTableRow(String line) {
        String trimmed = line.trim();
        return trimmed.contains("|") && splitTableCells(trimmed).size() >= 2;
    }

    static List<String> splitTableCells(String line) {
        String s = line == null ? "" : line.trim();
        if (s.startsWith("|")) {
            s = s.substring(1);
        }
        if (s.endsWith("|") && !s.endsWith("\\|")) {
            s = s.substring(0, s.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inCode = false;
        String mathCloser = null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            char next = i + 1 < s.length() ? s.charAt(i + 1) : '\0';
            if (inCode) {
                if (ch == '`') {
                    inCode = false;
                }
                current.append(ch);
                continue;
            }
            if (mathCloser != null) {
                if ("$$".equals(mathCloser) && ch == '$' && next == '$') {
                    current.append("$$");
                    i++;
                    mathCloser = null;
                    continue;
                }
                if ("\\)".equals(mathCloser) && ch == '\\' && next == ')') {
                    current.append("\\)");
                    i++;
                    mathCloser = null;
                    continue;
                }
                if ("\\]".equals(mathCloser) && ch == '\\' && next == ']') {
                    current.append("\\]");
                    i++;
                    mathCloser = null;
                    continue;
                }
                if ("$".equals(mathCloser) && ch == '$' && (i == 0 || s.charAt(i - 1) != '\\')) {
                    current.append('$');
                    mathCloser = null;
                    continue;
                }
                current.append(ch);
                continue;
            }
            if (ch == '\\' && next == '|') {
                current.append('|');
                i++;
                continue;
            }
            if (ch == '`' && s.indexOf('`', i + 1) > i) {
                inCode = true;
                current.append(ch);
                continue;
            }
            if (ch == '\\' && next == '(' && s.indexOf("\\)", i + 2) > i + 1) {
                mathCloser = "\\)";
                current.append("\\(");
                i++;
                continue;
            }
            if (ch == '\\' && next == '[' && s.indexOf("\\]", i + 2) > i + 1) {
                mathCloser = "\\]";
                current.append("\\[");
                i++;
                continue;
            }
            if (ch == '$' && next == '$' && s.indexOf("$$", i + 2) > i + 1) {
                mathCloser = "$$";
                current.append("$$");
                i++;
                continue;
            }
            if (ch == '$' && (i == 0 || s.charAt(i - 1) != '\\') && next != '$') {
                int close = s.indexOf('$', i + 1);
                if (close > i + 1) {
                    String inner = s.substring(i + 1, close);
                    if (!inner.isBlank() && !Character.isWhitespace(inner.charAt(0))
                            && !Character.isWhitespace(inner.charAt(inner.length() - 1))) {
                        mathCloser = "$";
                        current.append('$');
                        continue;
                    }
                }
            }
            if (ch == '|') {
                cells.add(current.toString().trim());
                current.setLength(0);
                continue;
            }
            current.append(ch);
        }
        cells.add(current.toString().trim());
        return cells;
    }
}
