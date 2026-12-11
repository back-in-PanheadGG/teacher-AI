package com.teacherai.block2.parser;

/**
 * 证据锚点（sourceLocator）的唯一格式化入口。
 *
 * <p>为什么要集中在这里？因为 {@code EvidenceChunkDTO.sourceLocator} 会被前端直接展示在
 * <b>引用角标</b>与<b>证据抽屉</b>里，格式必须<b>简洁、统一、可辨识</b>。如果让每个解析器各自
 * 拼字符串，很容易出现「PDF 和 PPTX 都叫第 N 页、前端分不清是页还是幻灯片」这类问题。</p>
 *
 * <p>统一格式约定（长度均远小于 kb_chunk.source_locator 的 VARCHAR(64)）：</p>
 * <table border="1">
 *   <caption>锚点格式对照</caption>
 *   <tr><th>资料类型</th><th>格式</th><th>示例</th></tr>
 *   <tr><td>PDF</td><td>{@code P.{页码}}</td><td>{@code P.12}</td></tr>
 *   <tr><td>PPTX</td><td>{@code Slide {幻灯片号}}</td><td>{@code Slide 5}</td></tr>
 *   <tr><td>DOCX 段落</td><td>{@code ¶{段号}} / {@code ¶{起}-{止}}</td><td>{@code ¶18}、{@code ¶12-15}</td></tr>
 *   <tr><td>DOCX 表格</td><td>{@code Tbl.{表号}}</td><td>{@code Tbl.2}</td></tr>
 *   <tr><td>文本 / 源码</td><td>{@code L.{起}-{止}}</td><td>{@code L.61-120}</td></tr>
 *   <tr><td>音频 / 视频</td><td>{@code 分:秒} 或 {@code 起-止}</td><td>{@code 03:20}、{@code 03:20-05:40}</td></tr>
 *   <tr><td>视频关键帧</td><td>{@code 分:秒}（sectionTitle 标注为「视频关键帧」）</td><td>{@code 03:20}</td></tr>
 * </table>
 *
 * <p>改动格式只需要改这一个类，解析器、检索、前端展示会同时生效。</p>
 */
public final class SourceLocator {

    /** 无法确定位置时的兜底值（与整体英文短格式保持一致，实际极少触发）。 */
    public static final String UNKNOWN = "N/A";

    /** 时:分:秒（关键帧标签常见形式）。 */
    private static final java.util.regex.Pattern HOUR_FORMAT =
            java.util.regex.Pattern.compile("^\\d{1,2}:\\d{2}:\\d{2}$");

    /** 分:秒。 */
    private static final java.util.regex.Pattern MINUTE_FORMAT =
            java.util.regex.Pattern.compile("^\\d{1,2}:\\d{2}$");

    private SourceLocator() {
    }

    /** PDF：{@code P.12} */
    public static String page(int page) {
        return "P." + page;
    }

    /** PPTX：{@code Slide 5} */
    public static String slide(int slide) {
        return "Slide " + slide;
    }

    /** DOCX 段落：单段 {@code ¶18}，跨段 {@code ¶12-15} */
    public static String paragraph(int startParagraph, int endParagraph) {
        return (startParagraph == endParagraph)
                ? "¶" + startParagraph
                : "¶" + startParagraph + "-" + endParagraph;
    }

    /** DOCX 表格：{@code Tbl.2} */
    public static String table(int tableIndex) {
        return "Tbl." + tableIndex;
    }

    /** 文本 / 源码行号区间：单行 {@code L.5}，多行 {@code L.61-120} */
    public static String lines(int startLine, int endLine) {
        return (startLine == endLine)
                ? "L." + startLine
                : "L." + startLine + "-" + endLine;
    }

    /** 音视频时间段：起止相同则只显示一个时间点，如 {@code 03:20} */
    public static String timeRange(double startSec, double endSec) {
        String start = TextNormalizer.formatTimestamp(startSec);
        if (startSec >= endSec) {
            return start;
        }
        return start + "-" + TextNormalizer.formatTimestamp(endSec);
    }

    /**
     * 视频关键帧时间点，统一成与转写片段相同的 {@code mm:ss} / {@code hh:mm:ss} 形式。
     *
     * <p>多模态适配层返回的时间标签可能是 {@code 00:00:15}（时:分:秒）也可能是 {@code 03:20}
     * （分:秒），前端角标需要统一口径，所以这里做一次归一化：
     * 三段式按「时:分:秒」换算后重新格式化，两段式直接沿用。</p>
     */
    public static String keyframe(String timestampLabel) {
        if (timestampLabel == null || timestampLabel.isBlank()) {
            return UNKNOWN;
        }
        String label = timestampLabel.strip();
        if (HOUR_FORMAT.matcher(label).matches()) {
            String[] parts = label.split(":");
            double seconds = Integer.parseInt(parts[0]) * 3600.0
                    + Integer.parseInt(parts[1]) * 60.0
                    + Integer.parseInt(parts[2]);
            return TextNormalizer.formatTimestamp(seconds);
        }
        if (MINUTE_FORMAT.matcher(label).matches()) {
            return label;
        }
        return label;
    }

    /** 兜底：拿不到具体位置时统一返回 {@link #UNKNOWN}。 */
    public static String unknown() {
        return UNKNOWN;
    }
}
