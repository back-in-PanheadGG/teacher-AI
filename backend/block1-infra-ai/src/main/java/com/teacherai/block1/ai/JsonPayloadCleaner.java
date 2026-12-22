package com.teacherai.block1.ai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 大模型结构化输出 JSON 清洗工具。
 *
 * <p>处理三类常见脏输出并规避误截取：</p>
 * <ol>
 *   <li>仅当 Markdown 代码围栏位于 JSON 根节点外层时剥离（绝不误截取 JSON 字符串字段内部嵌套的
 *       {@code ```python ... ```} 等代码围栏）；</li>
 *   <li>通过括号深度 + JSON 字符串转义感知扫描，从前后夹杂说明文字的回复中精准截取首个完整 JSON 结构；</li>
 *   <li>当期望对象根节点时，区分“模型确实返回了顶层 JSON 数组”与“前置自然语言里出现方括号标注（如 [说明]）”：
 *       前置非 JSON 方括号不会误判为 JSON 数组，而真正的顶层 JSON 数组会如实保留给调用方校验报错并触发重试，
 *       绝不静默取数组首个元素。</li>
 * </ol>
 */
public final class JsonPayloadCleaner {

    private static final Pattern OPENING_FENCE = Pattern.compile("```(?:json|JSON)?\\s*\\R?");

    private JsonPayloadCleaner() {
    }

    public static String cleanToJson(String raw) {
        return cleanToJson(raw, false);
    }

    public static String cleanToJson(String raw, boolean expectObject) {
        if (raw == null) {
            return "";
        }
        String trimmed = stripOuterCodeFence(raw.trim());
        int firstObj = trimmed.indexOf('{');
        int firstArr = trimmed.indexOf('[');

        int start = -1;
        char openChar = 0;
        char closeChar = 0;

        if (firstObj >= 0 && (firstArr < 0 || firstObj < firstArr)) {
            start = firstObj;
            openChar = '{';
            closeChar = '}';
        } else if (firstArr >= 0) {
            // 如果期望对象且 '[' 只是自然语言里的前置方括号（例如 "[提示] 以下是 JSON：{...}"），
            // 检查 '[' 后首个非空白字符是否像 JSON 数组元素；若不像且后面有 '{'，则定位到 '{'。
            if (expectObject && firstObj > firstArr && !looksLikeJsonArrayStart(trimmed, firstArr)) {
                start = firstObj;
                openChar = '{';
                closeChar = '}';
            } else {
                start = firstArr;
                openChar = '[';
                closeChar = ']';
            }
        }

        if (start < 0) {
            return trimmed;
        }
        int balancedEnd = findBalancedEnd(trimmed, start, openChar, closeChar);
        if (balancedEnd > start) {
            return trimmed.substring(start, balancedEnd + 1).trim();
        }
        // 未能闭合（疑似输出截断），保留从起始符到末尾的完整文本供解析器报出清晰的截断错误
        return trimmed.substring(start).trim();
    }

    /**
     * 仅剥离包裹在 JSON 外层的 Markdown 代码围栏，绝不触碰位于 JSON 对象/数组内部字符串中的 ``` 标记。
     */
    private static String stripOuterCodeFence(String text) {
        if (text.isEmpty()) {
            return text;
        }
        int firstObj = text.indexOf('{');
        int firstArr = text.indexOf('[');
        int firstJsonStart = firstObj < 0 ? firstArr : (firstArr < 0 ? firstObj : Math.min(firstObj, firstArr));

        Matcher openMatcher = OPENING_FENCE.matcher(text);
        if (!openMatcher.find()) {
            return text;
        }
        int fenceStart = openMatcher.start();
        // 关键保护：如果第一个 JSON 起始符出现在围栏之前，说明围栏位于 JSON 内部（如 markdownContent 中的代码块），禁止剥离！
        if (firstJsonStart >= 0 && firstJsonStart < fenceStart) {
            return text;
        }
        int contentStart = openMatcher.end();
        int closingFence = text.lastIndexOf("```");
        if (closingFence >= contentStart) {
            return text.substring(contentStart, closingFence).trim();
        }
        return text.substring(contentStart).trim();
    }

    private static boolean looksLikeJsonArrayStart(String text, int arrayIdx) {
        int i = arrayIdx + 1;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        if (i >= text.length()) {
            return false;
        }
        char next = text.charAt(i);
        return next == '{' || next == '[' || next == '"' || next == ']'
                || next == '-' || Character.isDigit(next)
                || text.startsWith("true", i) || text.startsWith("false", i) || text.startsWith("null", i);
    }

    private static int findBalancedEnd(String text, int start, char openChar, char closeChar) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
            } else if (ch == openChar) {
                depth++;
            } else if (ch == closeChar) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}
