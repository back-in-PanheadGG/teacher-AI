package com.teacherai.block2.parser;

import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 解析器（Apache POI XWPFDocument）：按段落与标题层级抽取正文。
 *
 * <p>DOCX 是流式文档，本身没有稳定“页”的概念（分页由排版决定），
 * 所以证据锚点采用 <b>“第 X 段”</b>（连续段落合并时用 <b>“第 X-Y 段”</b>）
 * 并附带 <b>所属章节标题</b>，同样能让教师一眼定位到原文。</p>
 *
 * <p>为什么要合并连续段落？DOCX 的一行正文往往只有几十字，如果一段一片，
 * 会切出大量 50~120 字的碎屑切片，既破坏语义又拉低检索精度。
 * 因此这里把同章节的连续段落累加到约 350 字再输出，
 * 交给下游滑动窗口切片器时正好落在任务书要求的 300~500 字窗口内。</p>
 *
 * <p>标题层级识别：优先读段落样式名（{@code Heading 1} / {@code 标题 1}），
 * 兼容 Word 中文版把样式 ID 存成纯数字 {@code "1"} 的情况。</p>
 */
@Component
public class DocxMaterialParser implements MaterialParser {

    private static final Set<String> EXTENSIONS = Set.of("docx");

    private static final Pattern HEADING_PATTERN =
            Pattern.compile("^(?:heading|标题)\\s*([1-6])$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_STYLE_PATTERN = Pattern.compile("^([1-6])$");

    /** 连续段落累积到该字数就输出一个解析段落。 */
    private static final int PARAGRAPH_PACK_TARGET_CHARS = 350;

    /** 与 kb_chunk.section_title 列宽一致（VARCHAR(255)）。 */
    private static final int MAX_SECTION_TITLE_LENGTH = 255;

    @Override
    public Set<String> supportedExtensions() {
        return EXTENSIONS;
    }

    @Override
    public ParsedDocument parse(Path file, String extension) {
        List<ParsedSegment> segments = new ArrayList<>();
        String docTitle = null;
        try (InputStream in = Files.newInputStream(file);
             XWPFDocument document = new XWPFDocument(in)) {
            String currentSection = null;
            int paragraphIndex = 0;
            int tableIndex = 0;

            // 段落累积缓冲
            StringBuilder buffer = new StringBuilder();
            int bufferStartParagraph = 0;
            int bufferEndParagraph = 0;
            String bufferSection = null;

            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    paragraphIndex++;
                    String text = TextNormalizer.normalize(paragraph.getText());
                    boolean heading = headingLevel(paragraph) > 0 && !text.isEmpty();
                    if (heading) {
                        // 进入新章节：先把上一章节的缓冲输出
                        if (flush(segments, buffer, bufferStartParagraph, bufferEndParagraph, bufferSection)) {
                            buffer = new StringBuilder();
                        }
                        // kb_chunk.section_title 是 VARCHAR(255)，章节标题在源头就截断
                        currentSection = TextNormalizer.truncate(
                                TextNormalizer.singleLine(text), MAX_SECTION_TITLE_LENGTH);
                        if (docTitle == null) {
                            docTitle = TextNormalizer.truncate(currentSection, 255);
                        }
                    }
                    if (text.isEmpty()) {
                        continue;
                    }
                    if (buffer.isEmpty()) {
                        bufferStartParagraph = paragraphIndex;
                        bufferSection = currentSection;
                    }
                    buffer.append(text).append('\n');
                    bufferEndParagraph = paragraphIndex;
                    if (buffer.length() >= PARAGRAPH_PACK_TARGET_CHARS) {
                        if (flush(segments, buffer, bufferStartParagraph, bufferEndParagraph, bufferSection)) {
                            buffer = new StringBuilder();
                        }
                    }
                } else if (element instanceof XWPFTable table) {
                    if (flush(segments, buffer, bufferStartParagraph, bufferEndParagraph, bufferSection)) {
                        buffer = new StringBuilder();
                    }
                    tableIndex++;
                    String text = extractTableText(table);
                    if (!text.isEmpty()) {
                        segments.add(new ParsedSegment(text, "表格 " + tableIndex, currentSection));
                    }
                }
            }
            flush(segments, buffer, bufferStartParagraph, bufferEndParagraph, bufferSection);
        } catch (Exception ex) {
            throw new MaterialParseException("DOCX 解析失败: " + ex.getMessage(), ex);
        }
        if (segments.isEmpty()) {
            throw new MaterialParseException("DOCX 未抽取到任何文字内容");
        }
        return new ParsedDocument(docTitle, "docx", segments);
    }

    /**
     * 输出累积缓冲为一个解析段落，返回是否真的输出了内容。
     */
    private boolean flush(List<ParsedSegment> segments, StringBuilder buffer,
                          int startParagraph, int endParagraph, String sectionTitle) {
        if (buffer.isEmpty()) {
            return false;
        }
        String text = TextNormalizer.normalize(buffer.toString());
        buffer.setLength(0);
        if (text.isEmpty()) {
            return false;
        }
        String locator = (startParagraph == endParagraph)
                ? "第 " + startParagraph + " 段"
                : "第 " + startParagraph + "-" + endParagraph + " 段";
        segments.add(new ParsedSegment(text, locator, sectionTitle));
        return true;
    }

    private int headingLevel(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if (style == null || style.isBlank()) {
            return 0;
        }
        String normalized = style.trim();
        Matcher matcher = HEADING_PATTERN.matcher(normalized);
        if (matcher.matches()) {
            return Integer.parseInt(matcher.group(1));
        }
        Matcher numeric = NUMERIC_STYLE_PATTERN.matcher(normalized);
        if (numeric.matches()) {
            return Integer.parseInt(numeric.group(1));
        }
        return 0;
    }

    private String extractTableText(XWPFTable table) {
        StringBuilder sb = new StringBuilder();
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XWPFTableCell cell : row.getTableCells()) {
                String cellText = TextNormalizer.singleLine(cell.getText());
                if (!cellText.isEmpty()) {
                    cells.add(cellText);
                }
            }
            if (!cells.isEmpty()) {
                sb.append(String.join(" | ", cells)).append('\n');
            }
        }
        return TextNormalizer.normalize(sb.toString());
    }
}
