package com.teacherai.block2.parser;

import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * PPTX 解析器（Apache POI XMLSlideShow）：<b>按幻灯片编号</b>抽取标题 / 正文 / 表格 / 备注。
 *
 * <p>为什么备注也要抽？教师常在备注里写讲解要点、例题答案与课堂互动设计，
 * 这些恰恰是 AI 备课时最有价值的“教学意图”来源。</p>
 *
 * <p>注意 POI 的 {@code XMLSlideShow} 与 {@code InputStream} 都需要关闭：
 * 用 try-with-resources 同时包裹两者，否则底层 zip 流不会释放。</p>
 */
@Component
public class PptxMaterialParser implements MaterialParser {

    private static final Logger log = LoggerFactory.getLogger(PptxMaterialParser.class);

    private static final Set<String> EXTENSIONS = Set.of("pptx");

    @Override
    public Set<String> supportedExtensions() {
        return EXTENSIONS;
    }

    @Override
    public ParsedDocument parse(Path file, String extension) {
        List<ParsedSegment> segments = new ArrayList<>();
        String docTitle = null;
        try (InputStream in = Files.newInputStream(file);
             XMLSlideShow slideShow = new XMLSlideShow(in)) {
            List<XSLFSlide> slides = slideShow.getSlides();
            if (slides.isEmpty()) {
                throw new MaterialParseException("PPTX 中没有幻灯片");
            }
            int page = 0;
            for (XSLFSlide slide : slides) {
                page++;
                String slideTitle = extractSlideTitle(slide);
                if (docTitle == null && slideTitle != null) {
                    docTitle = TextNormalizer.truncate(slideTitle, 255);
                }
                StringBuilder body = new StringBuilder();
                if (slideTitle != null) {
                    body.append(slideTitle).append('\n');
                }
                appendShapeText(slide.getShapes(), body);

                String notes = extractNotes(slide);
                if (!notes.isEmpty()) {
                    body.append("[备注] ").append(notes);
                }

                String text = TextNormalizer.normalize(body.toString());
                if (!text.isEmpty()) {
                    segments.add(new ParsedSegment(text, "第 " + page + " 页", slideTitle));
                }
            }
        } catch (MaterialParseException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new MaterialParseException("PPTX 解析失败: " + ex.getMessage(), ex);
        }
        if (segments.isEmpty()) {
            throw new MaterialParseException("PPTX 未抽取到任何文字内容");
        }
        return new ParsedDocument(docTitle, "pptx", segments);
    }

    /** 优先取占位符为标题的形状，退化时取首个非空文本形状。 */
    private String extractSlideTitle(XSLFSlide slide) {
        String fallback = null;
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape textShape) {
                String text = TextNormalizer.singleLine(textShape.getText());
                if (text.isEmpty()) {
                    continue;
                }
                Placeholder placeholder = textShape.getPlaceholder();
                if (placeholder == Placeholder.TITLE || placeholder == Placeholder.CENTERED_TITLE) {
                    return text;
                }
                if (fallback == null && placeholder == null) {
                    fallback = text;
                }
            }
        }
        return fallback;
    }

    private void appendShapeText(List<XSLFShape> shapes, StringBuilder sb) {
        for (XSLFShape shape : shapes) {
            if (shape instanceof XSLFTable table) {
                for (XSLFTableRow row : table.getRows()) {
                    List<String> cells = new ArrayList<>();
                    for (XSLFTableCell cell : row.getCells()) {
                        String cellText = TextNormalizer.singleLine(cell.getText());
                        if (!cellText.isEmpty()) {
                            cells.add(cellText);
                        }
                    }
                    if (!cells.isEmpty()) {
                        sb.append(String.join(" | ", cells)).append('\n');
                    }
                }
            } else if (shape instanceof XSLFTextShape textShape) {
                String text = TextNormalizer.normalize(textShape.getText());
                if (!text.isEmpty()) {
                    sb.append(text).append('\n');
                }
            }
        }
    }

    private String extractNotes(XSLFSlide slide) {
        XSLFNotes notes;
        try {
            notes = slide.getNotes();
        } catch (Exception ex) {
            return "";
        }
        if (notes == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (XSLFShape shape : notes.getShapes()) {
            if (!(shape instanceof XSLFTextShape textShape)) {
                continue;
            }
            String text = TextNormalizer.normalize(textShape.getText());
            if (text.isEmpty() || text.matches("\\d+")) {
                continue;
            }
            if (text.startsWith("单击此处") || text.startsWith("Click to add")) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(text);
        }
        log.trace("幻灯片备注长度={}", sb.length());
        return sb.toString();
    }
}
