package com.teacherai.block4.render;

import com.teacherai.contract.common.LatexMathParser;

/**
 * 零外部依赖的 LaTeX 数学公式格式化器（委托共享递归解析器 {@link LatexMathParser}）：
 * - HTML 导出输出带分数上下排版（.math-frac）、上标（sup）、下标（sub）与安全转义的离线 HTML；
 * - DOCX/PPTX 导出输出清晰可读的 Unicode 数学排版，消除原始 LaTeX 定界符与命令残留。
 */
public final class MathFormatHelper {

    private MathFormatHelper() {
    }

    /** 将一段原始 LaTeX（不含定界符）转换为安全 HTML。 */
    public static String renderHtmlMath(String rawExpr, boolean displayMode) {
        String body = LatexMathParser.toHtml(rawExpr == null ? "" : rawExpr.trim());
        if (displayMode) {
            return "<div class=\"math-block\" role=\"math\">" + body + "</div>";
        }
        return "<span class=\"math-inline\" role=\"math\">" + body + "</span>";
    }

    /** 将一段原始 LaTeX（不含定界符）转换为适合 Word/PPT 阅读的 Unicode 数学表达。 */
    public static String toReadableUnicodeMath(String rawExpr) {
        return LatexMathParser.toReadableUnicode(rawExpr);
    }
}
