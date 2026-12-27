package com.teacherai.block2.parser;

import com.teacherai.block2.config.ConditionalOnRealKnowledgeRag;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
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

/** PPTX 解析器（Apache POI）：逐页抽取标题、正文、表格与讲者备注，锚点为 Slide 页号。 */
@Component
@ConditionalOnRealKnowledgeRag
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
                SlideTitle slideTitle = extractSlideTitle(slide);
                if (docTitle == null && slideTitle.text() != null) {
                    docTitle = TextNormalizer.truncate(slideTitle.text(), TextNormalizer.MAX_TITLE_LENGTH);
                }
                StringBuilder body = new StringBuilder();
                if (slideTitle.text() != null) {
                    body.append(TextNormalizer.normalize(slideTitle.shape().getText())).append('\n');
                }
                // 跳过标题形状，避免标题被拼两次（会让切片开头的标题重复、污染关键词权重）
                appendShapeText(slide.getShapes(), body, slideTitle.shape());

                String notes = extractNotes(slide);
                if (!notes.isEmpty()) {
                    body.append("[备注] ").append(notes);
                }

                String text = TextNormalizer.normalize(body.toString());
                if (!text.isEmpty()) {
                    segments.add(new ParsedSegment(
                            text,
                            SourceLocator.slide(page),
                            TextNormalizer.truncate(slideTitle.text(), TextNormalizer.MAX_TITLE_LENGTH)));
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

    /**
     * 幻灯片标题及其来源形状。
     *
     * @param text  标题文本（可能为 null）
     * @param shape 标题所在的形状；{@code appendShapeText} 靠它跳过重复拼接
     */
    private record SlideTitle(String text, XSLFTextShape shape) {
    }

    /** 优先取占位符为标题的形状，退化时取首个非占位符文本形状。 */
    private SlideTitle extractSlideTitle(XSLFSlide slide) {
        XSLFTextShape fallback = null;
        for (XSLFShape shape : slide.getShapes()) {
            if (!(shape instanceof XSLFTextShape textShape)) {
                continue;
            }
            String text = TextNormalizer.singleLine(textShape.getText());
            if (text.isEmpty()) {
                continue;
            }
            Placeholder placeholder = textShape.getPlaceholder();
            if (placeholder == Placeholder.TITLE || placeholder == Placeholder.CENTERED_TITLE) {
                return new SlideTitle(text, textShape);
            }
            if (fallback == null && placeholder == null) {
                fallback = textShape;
            }
        }
        if (fallback != null) {
            // A free-form text box can hold both a heading and the slide body.
            String heading = TextNormalizer.normalize(fallback.getText()).lines().findFirst().orElseThrow();
            return new SlideTitle(heading, fallback);
        }
        return new SlideTitle(null, null);
    }

    /**
     * 把幻灯片上的文字按形状顺序追加到正文。
     *
     * @param skip 已作为标题单独处理的形状，这里跳过，避免同一段文字被拼两次
     */
    private void appendShapeText(List<XSLFShape> shapes, StringBuilder sb, XSLFShape skip) {
        for (XSLFShape shape : shapes) {
            if (shape == skip) {
                continue;
            }
            if (shape instanceof XSLFGroupShape group) {
                appendShapeText(group.getShapes(), sb, skip);
            } else if (shape instanceof XSLFTable table) {
                for (XSLFTableRow row : table.getRows()) {
                    String rowText = TextNormalizer.joinTableRow(
                            row.getCells().stream().map(XSLFTableCell::getText).toList());
                    if (!rowText.isEmpty()) {
                        sb.append(rowText).append('\n');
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
