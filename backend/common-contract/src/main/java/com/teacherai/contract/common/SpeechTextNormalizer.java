package com.teacherai.contract.common;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 将包含 Markdown 语法与 LaTeX 数学公式的展示文本转换为自然流畅的中文朗读文本，
 * 供云端 TTS 与浏览器语音合成朗读，避免直接读出反斜杠、花括号、\frac 等原始符号。
 */
public final class SpeechTextNormalizer {

    private static final Pattern FENCED_CODE = Pattern.compile("```[\\s\\S]*?```");
    private static final Pattern INLINE_CODE = Pattern.compile("`([^`]+)`");
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]]+)]\\([^)]+\\)");
    private static final Pattern BLOCK_MATH_BRACKET = Pattern.compile("\\\\\\[([\\s\\S]*?)\\\\]");
    private static final Pattern BLOCK_MATH_DOLLAR = Pattern.compile("\\$\\$([\\s\\S]*?)\\$\\$");
    private static final Pattern INLINE_MATH_PAREN = Pattern.compile("\\\\\\(([\\s\\S]*?)\\\\\\)");
    private static final Pattern INLINE_MATH_DOLLAR = Pattern.compile("(?<!\\\\)\\$([^$\\n]+?)(?<!\\\\)\\$(?!\\d)");
    private static final Pattern PLAIN_FRACTION = Pattern.compile("(?<![0-9a-zA-Z/.-])(\\d{1,3})/(\\d{1,3})(?![0-9a-zA-Z/.-])");
    private static final Pattern RAW_LATEX_HINT = Pattern.compile(
            "\\\\(?:d?frac|tfrac|times|div|sqrt|rightarrow|Rightarrow|alpha|beta|pi|sum|leq|geq|neq)\\b");

    private SpeechTextNormalizer() {
    }

    public static String toSpokenChinese(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');

        // 1. 保护围栏代码块与行内代码，不参与普通数学公式转换
        text = FENCED_CODE.matcher(text).replaceAll("，请结合屏幕上的代码示例来看，");
        List<String> inlineCodes = new ArrayList<>();
        text = replacePattern(text, INLINE_CODE, m -> {
            int idx = inlineCodes.size();
            inlineCodes.add(m.group(1));
            return "\u0000CODE" + idx + "\u0000";
        });

        // 2. 先解析链接，保留可见文字并丢弃 URL，避免 URL 片段被误判为公式
        text = MARKDOWN_LINK.matcher(text).replaceAll("$1");

        // 3. 转换 LaTeX 块级与行内公式（通过递归平衡括号解析器，确保嵌套表达式语义完整）
        text = replacePattern(text, BLOCK_MATH_BRACKET, m -> "，" + mathToChinese(m.group(1)) + "，");
        text = replacePattern(text, BLOCK_MATH_DOLLAR, m -> "，" + mathToChinese(m.group(1)) + "，");
        text = replacePattern(text, INLINE_MATH_PAREN, m -> mathToChinese(m.group(1)));
        text = replacePattern(text, INLINE_MATH_DOLLAR, m -> {
            String inner = m.group(1);
            if (inner.startsWith(" ") || inner.endsWith(" ")) {
                return m.group(0);
            }
            return mathToChinese(inner);
        });

        // 4. 兜底：若文本中直接出现未包裹定界符的常见 LaTeX 数学命令，一并转换
        if (RAW_LATEX_HINT.matcher(text).find()) {
            text = mathToChinese(text);
        }

        // 5. 清理 Markdown 语法
        text = text.replaceAll("(?m)^\\s{0,3}#{1,6}\\s+", "");
        text = text.replaceAll("(?m)^\\s*>\\s?", "");
        text = text.replaceAll("(?m)^\\s*[-*+]\\s+", "");
        text = text.replaceAll("(?m)^\\s*\\|[-:\\s|]+\\|\\s*$", "");
        text = text.replace("|", "，");
        text = text.replace("**", "").replace("__", "").replace("~~", "");
        text = text.replaceAll("(?<!\\*)\\*(?!\\*)", "");

        // 6. 独立简单分数如 1/2、5/6 转为“二分之一”“六分之五”（排除日期 2026/12/25 与路径）
        text = replacePattern(text, PLAIN_FRACTION, m -> LatexMathParser.formatFractionSpeech(m.group(1), m.group(2)));

        // 7. 还原受保护的行内代码文本
        for (int i = 0; i < inlineCodes.size(); i++) {
            text = text.replace("\u0000CODE" + i + "\u0000", inlineCodes.get(i));
        }

        // 8. 规整空白与标点
        text = text.replaceAll("[ \\t\\n]+", " ")
                .replaceAll("，\\s*，+", "，")
                .replaceAll("^[,，\\s]+", "")
                .replaceAll("[,，\\s]+$", "")
                .trim();
        return text;
    }

    public static String mathToChinese(String expr) {
        return LatexMathParser.toSpokenChinese(expr);
    }

    private static String replacePattern(String input, Pattern pattern, java.util.function.Function<Matcher, String> fn) {
        Matcher matcher = pattern.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement(fn.apply(matcher)));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
