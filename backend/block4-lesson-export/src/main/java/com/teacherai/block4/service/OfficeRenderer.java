package com.teacherai.block4.service;

import com.teacherai.block4.service.MarkdownBlockParser.BulletItemBlock;
import com.teacherai.block4.service.MarkdownBlockParser.CodeBlock;
import com.teacherai.block4.service.MarkdownBlockParser.HeadingBlock;
import com.teacherai.block4.service.MarkdownBlockParser.InlineSpan;
import com.teacherai.block4.service.MarkdownBlockParser.InlineStyle;
import com.teacherai.block4.service.MarkdownBlockParser.MdBlock;
import com.teacherai.block4.service.MarkdownBlockParser.OrderedItemBlock;
import com.teacherai.block4.service.MarkdownBlockParser.ParagraphBlock;
import com.teacherai.block4.service.MarkdownBlockParser.QuoteBlock;
import com.teacherai.block4.service.MarkdownBlockParser.RuleBlock;
import com.teacherai.block4.service.MarkdownBlockParser.TableBlock;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.CodeVariantDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.TermGlossDTO;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xwpf.usermodel.Borders;
import org.apache.poi.xwpf.usermodel.BreakType;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTableCell;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTShd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STShd;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 富文本 DOCX / PPTX 课件导出渲染器：
 * 将 Markdown 转换为原生 Office 标题层级、粗斜体、列表、引用、行内代码、代码块与表格，
 * 保持源码逐字完整，且对无代码课程不输出任何无关代码占位区块。
 */
final class OfficeRenderer {

    private static final String FONT_BODY = "Microsoft YaHei";
    private static final String FONT_CODE = "Consolas";

    private static final String HEX_TEAL = "15594F";
    private static final String HEX_SUBHEADING = "1D4E48";
    private static final String HEX_INK = "213449";
    private static final String HEX_MUTED = "4C6275";
    private static final String HEX_CODE_TEXT = "0F4C5C";
    private static final String HEX_CODE_BG = "ECF3F5";
    private static final String HEX_QUOTE_BG = "F3F8F6";
    private static final String HEX_TABLE_HEADER_BG = "E1EFEA";

    private static final Color COLOR_TEAL = new Color(0x15594F);
    private static final Color COLOR_SUBHEADING = new Color(0x1D4E48);
    private static final Color COLOR_INK = new Color(0x213449);
    private static final Color COLOR_MUTED = new Color(0x4C6275);
    private static final Color COLOR_CODE_TEXT = new Color(0x0F4C5C);
    private static final Color COLOR_CODE_BG = new Color(0xECF3F5);
    private static final Color COLOR_TABLE_HEADER = new Color(0xDCECE6);
    private static final Color COLOR_TABLE_ALT = new Color(0xF6FAF8);

    private static final int SLIDE_WIDTH = 960;
    private static final int SLIDE_HEIGHT = 540;
    private static final int PPT_MAX_WEIGHT_UNITS = 15;
    private static final int PPT_CHARS_PER_LINE = 68; // half-width units (CJK=2, ASCII=1)
    private static final int PPT_CODE_LINES_PER_SLIDE = 18;

    private OfficeRenderer() {
    }

    static byte[] render(LessonSnapshotDTO lesson, ExportFormat format) throws IOException {
        return format == ExportFormat.DOCX ? renderDocx(lesson) : renderPptx(lesson);
    }

    // =========================================================================
    // DOCX 渲染
    // =========================================================================

    private static byte[] renderDocx(LessonSnapshotDTO lesson) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var doc = new XWPFDocument()) {
            // 1. 封面：主标题 + 版本 + 学习目标 + 目录 + 分页
            XWPFParagraph coverTitle = doc.createParagraph();
            coverTitle.setSpacingAfter(120);
            setKeepNext(coverTitle);
            XWPFRun titleRun = coverTitle.createRun();
            titleRun.setText(sanitizeXmlText(orDefault(lesson.title(), "未命名课时")));
            titleRun.setBold(true);
            titleRun.setFontFamily(FONT_BODY);
            titleRun.setFontSize(24);
            titleRun.setColor(HEX_TEAL);

            XWPFParagraph versionPara = doc.createParagraph();
            versionPara.setSpacingAfter(200);
            XWPFRun versionRun = versionPara.createRun();
            versionRun.setText(sanitizeXmlText("第 " + lesson.versionNo() + " 版"));
            versionRun.setFontFamily(FONT_BODY);
            versionRun.setFontSize(11);
            versionRun.setColor(HEX_MUTED);

            List<String> objectives = lesson.learningObjectives() == null ? List.of() : lesson.learningObjectives();
            if (!objectives.isEmpty()) {
                addDocxSubheading(doc, "学习目标", 14);
                for (String obj : objectives) {
                    if (obj == null || obj.isBlank()) {
                        continue;
                    }
                    XWPFParagraph p = doc.createParagraph();
                    p.setIndentationLeft(360);
                    p.setIndentationHanging(180);
                    p.setSpacingAfter(80);
                    addPlainRun(p, "•  ", FONT_BODY, 11, HEX_TEAL, true, false);
                    addDocxInlineSpans(p, MarkdownBlockParser.parseInline(obj.trim()), 11, HEX_INK, false);
                }
            }

            List<LessonBlockDTO> blocks = lesson.blocks() == null ? List.of() : lesson.blocks();
            if (!blocks.isEmpty()) {
                addDocxSubheading(doc, "目录", 14);
                for (int i = 0; i < blocks.size(); i++) {
                    LessonBlockDTO b = blocks.get(i);
                    XWPFParagraph p = doc.createParagraph();
                    p.setIndentationLeft(360);
                    p.setSpacingAfter(60);
                    addPlainRun(p, (i + 1) + ". " + blockTitle(b), FONT_BODY, 11, HEX_INK, false, false);
                }
            }

            XWPFParagraph pageBreak = doc.createParagraph();
            pageBreak.createRun().addBreak(BreakType.PAGE);

            // 2. 各教学块正文、自测与代码（仅 CODE 块有源码时渲染代码）
            var citedSources = new LinkedHashSet<String>();
            for (int idx = 0; idx < blocks.size(); idx++) {
                LessonBlockDTO block = blocks.get(idx);
                if (block == null) {
                    continue;
                }
                if (block.citedChunkIds() != null) {
                    block.citedChunkIds().stream().filter(s -> s != null && !s.isBlank()).forEach(citedSources::add);
                }
                addDocxSectionHeading(doc, blockTitle(block));

                if (block.markdownContent() != null && !block.markdownContent().isBlank()) {
                    renderDocxMarkdownBlocks(doc, MarkdownBlockParser.parse(block.markdownContent()));
                }

                ExercisePayloadDTO quiz = block.exercisePayload();
                if (block.blockType() == BlockType.EXERCISE && quiz != null) {
                    renderDocxExercise(doc, quiz);
                }

                if (hasRunnableCode(block)) {
                    renderDocxCodePayload(doc, blockTitle(block), block.codePayload());
                }
            }

            // 3. 术语表与参考来源
            List<TermGlossDTO> glossary = lesson.glossary() == null ? List.of() : lesson.glossary();
            if (!glossary.isEmpty()) {
                addDocxSectionHeading(doc, "术语表");
                for (TermGlossDTO term : glossary) {
                    if (term == null || term.term() == null || term.term().isBlank()) {
                        continue;
                    }
                    XWPFParagraph p = doc.createParagraph();
                    p.setSpacingAfter(80);
                    addPlainRun(p, term.term().trim() + "：", FONT_BODY, 11, HEX_TEAL, true, false);
                    String def = orDefault(term.formalDef(), "—");
                    addDocxInlineSpans(p, MarkdownBlockParser.parseInline(def), 11, HEX_INK, false);
                    if (term.plainAnalogy() != null && !term.plainAnalogy().isBlank()) {
                        addPlainRun(p, "（通俗理解：", FONT_BODY, 10.5, HEX_MUTED, false, false);
                        addDocxInlineSpans(p, MarkdownBlockParser.parseInline(term.plainAnalogy().trim()), 10.5, HEX_MUTED, false);
                        addPlainRun(p, "）", FONT_BODY, 10.5, HEX_MUTED, false, false);
                    }
                }
            }

            if (!citedSources.isEmpty()) {
                addDocxSectionHeading(doc, "参考来源");
                for (String src : citedSources) {
                    XWPFParagraph p = doc.createParagraph();
                    p.setIndentationLeft(360);
                    p.setSpacingAfter(60);
                    addPlainRun(p, "• " + src, FONT_CODE, 10, HEX_MUTED, false, false);
                }
            }

            doc.write(bytes);
        }
        return bytes.toByteArray();
    }

    private static void renderDocxMarkdownBlocks(XWPFDocument doc, List<MdBlock> mdBlocks) {
        for (MdBlock md : mdBlocks) {
            if (md instanceof HeadingBlock h) {
                int fontSize = h.level() <= 2 ? 13 : 12;
                XWPFParagraph p = doc.createParagraph();
                p.setSpacingBefore(180);
                p.setSpacingAfter(80);
                setKeepNext(p);
                addDocxInlineSpans(p, h.spans(), fontSize, HEX_SUBHEADING, true);
            } else if (md instanceof ParagraphBlock para) {
                XWPFParagraph p = doc.createParagraph();
                p.setSpacingAfter(120);
                addDocxInlineSpans(p, para.spans(), 11, HEX_INK, false);
            } else if (md instanceof BulletItemBlock item) {
                XWPFParagraph p = doc.createParagraph();
                p.setIndentationLeft(360 + item.indentLevel() * 240);
                p.setIndentationHanging(180);
                p.setSpacingAfter(70);
                addPlainRun(p, "•  ", FONT_BODY, 11, HEX_TEAL, true, false);
                addDocxInlineSpans(p, item.spans(), 11, HEX_INK, false);
            } else if (md instanceof OrderedItemBlock item) {
                XWPFParagraph p = doc.createParagraph();
                p.setIndentationLeft(360 + item.indentLevel() * 240);
                p.setIndentationHanging(220);
                p.setSpacingAfter(70);
                addPlainRun(p, item.marker() + " ", FONT_BODY, 11, HEX_TEAL, true, false);
                addDocxInlineSpans(p, item.spans(), 11, HEX_INK, false);
            } else if (md instanceof QuoteBlock quote) {
                XWPFParagraph p = doc.createParagraph();
                p.setIndentationLeft(360);
                p.setIndentationRight(200);
                p.setSpacingBefore(80);
                p.setSpacingAfter(120);
                p.setBorderLeft(Borders.SINGLE);
                if (p.getCTP().getPPr() != null && p.getCTP().getPPr().isSetPBdr()
                        && p.getCTP().getPPr().getPBdr().isSetLeft()) {
                    p.getCTP().getPPr().getPBdr().getLeft().setColor(HEX_TEAL);
                    p.getCTP().getPPr().getPBdr().getLeft().setSz(java.math.BigInteger.valueOf(18));
                    p.getCTP().getPPr().getPBdr().getLeft().setSpace(java.math.BigInteger.valueOf(8));
                }
                setParagraphShading(p, HEX_QUOTE_BG);
                addDocxInlineSpans(p, quote.spans(), 10.5, HEX_MUTED, false);
            } else if (md instanceof CodeBlock code) {
                renderDocxCodeLines(doc, code.lines());
            } else if (md instanceof TableBlock table) {
                renderDocxTable(doc, table);
            } else if (md instanceof RuleBlock) {
                XWPFParagraph p = doc.createParagraph();
                p.setBorderBottom(Borders.SINGLE);
                p.setSpacingBefore(80);
                p.setSpacingAfter(80);
            }
        }
    }

    private static void renderDocxTable(XWPFDocument doc, TableBlock table) {
        int cols = table.headers().size();
        for (List<List<InlineSpan>> rowCells : table.rows()) {
            cols = Math.max(cols, rowCells.size());
        }
        if (cols == 0) {
            return;
        }
        int totalRows = 1 + table.rows().size();
        XWPFTable xtable = doc.createTable(totalRows, cols);
        var grid = xtable.getCTTbl().addNewTblGrid();
        for (int c = 0; c < cols; c++) {
            grid.addNewGridCol().setW(BigInteger.valueOf(9000 / cols));
        }
        xtable.setWidth("100%");

        XWPFTableRow headerRow = xtable.getRow(0);
        headerRow.setRepeatHeader(true);
        headerRow.setCantSplitRow(true);
        for (int c = 0; c < cols; c++) {
            XWPFTableCell cell = headerRow.getCell(c);
            cell.setColor(HEX_TABLE_HEADER_BG);
            XWPFParagraph p = cell.getParagraphs().getFirst();
            p.setSpacingBefore(40);
            p.setSpacingAfter(40);
            List<InlineSpan> headerSpans = c < table.headers().size() ? table.headers().get(c) : List.of();
            addDocxInlineSpans(p, headerSpans, 10.5, HEX_TEAL, true);
        }

        for (int r = 0; r < table.rows().size(); r++) {
            XWPFTableRow row = xtable.getRow(r + 1);
            row.setCantSplitRow(true);
            List<List<InlineSpan>> rowCells = table.rows().get(r);
            for (int c = 0; c < cols; c++) {
                XWPFTableCell cell = row.getCell(c);
                XWPFParagraph p = cell.getParagraphs().getFirst();
                p.setSpacingBefore(40);
                p.setSpacingAfter(40);
                List<InlineSpan> cellSpans = c < rowCells.size() ? rowCells.get(c) : List.of();
                addDocxInlineSpans(p, cellSpans, 10.5, HEX_INK, false);
            }
        }
        XWPFParagraph spacer = doc.createParagraph();
        spacer.setSpacingAfter(80);
    }

    private static void renderDocxExercise(XWPFDocument doc, ExercisePayloadDTO quiz) {
        addDocxSubheading(doc, "随堂自测", 12.5);
        if (quiz.question() != null && !quiz.question().isBlank()) {
            XWPFParagraph q = doc.createParagraph();
            q.setSpacingAfter(80);
            addDocxInlineSpans(q, MarkdownBlockParser.parseInline(quiz.question().trim()), 11, HEX_INK, true);
        }
        if (quiz.options() != null) {
            for (ExerciseOptionDTO opt : quiz.options()) {
                if (opt == null) {
                    continue;
                }
                XWPFParagraph p = doc.createParagraph();
                p.setIndentationLeft(360);
                p.setSpacingAfter(60);
                addPlainRun(p, orDefault(opt.key(), "") + ".  ", FONT_BODY, 11, HEX_TEAL, true, false);
                addDocxInlineSpans(p, MarkdownBlockParser.parseInline(orDefault(opt.text(), "")), 11, HEX_INK, false);
            }
        }
        XWPFParagraph ans = doc.createParagraph();
        ans.setSpacingBefore(80);
        ans.setSpacingAfter(60);
        addPlainRun(ans, "参考答案：", FONT_BODY, 11, HEX_TEAL, true, false);
        addPlainRun(ans, orDefault(quiz.correctKey(), "—"), FONT_BODY, 11, HEX_INK, true, false);

        if (quiz.explanation() != null && !quiz.explanation().isBlank()) {
            XWPFParagraph exp = doc.createParagraph();
            exp.setSpacingAfter(120);
            addPlainRun(exp, "答案解析：", FONT_BODY, 11, HEX_TEAL, true, false);
            addDocxInlineSpans(exp, MarkdownBlockParser.parseInline(quiz.explanation().trim()), 11, HEX_INK, false);
        }
    }

    private static void renderDocxCodePayload(XWPFDocument doc, String sectionTitle, CodePayloadDTO payload) {
        String lang = orDefault(payload.language(), "python");
        addDocxSubheading(doc, sectionTitle + " · " + lang, 12.5);
        if (payload.runCommandHint() != null && !payload.runCommandHint().isBlank()) {
            XWPFParagraph hint = doc.createParagraph();
            hint.setSpacingAfter(60);
            addPlainRun(hint, "运行提示：", FONT_BODY, 10, HEX_MUTED, true, false);
            addPlainRun(hint, payload.runCommandHint().trim(), FONT_CODE, 10, HEX_CODE_TEXT, false, false);
        }
        renderDocxCodeLines(doc, splitSourceLines(payload.sourceCode()));

        if (payload.variants() != null) {
            for (CodeVariantDTO variant : payload.variants()) {
                if (variant == null || variant.sourceCode() == null || variant.sourceCode().isBlank()) {
                    continue;
                }
                addDocxSubheading(doc, "代码变体：" + orDefault(variant.label(), "对照变体"), 12);
                if (variant.changedSummary() != null && !variant.changedSummary().isBlank()) {
                    XWPFParagraph p = doc.createParagraph();
                    p.setSpacingAfter(50);
                    addPlainRun(p, "改动说明：", FONT_BODY, 10.5, HEX_TEAL, true, false);
                    addDocxInlineSpans(p, MarkdownBlockParser.parseInline(variant.changedSummary().trim()), 10.5, HEX_INK, false);
                }
                renderDocxCodeLines(doc, splitSourceLines(variant.sourceCode()));
                if (variant.expectedDiffNote() != null && !variant.expectedDiffNote().isBlank()) {
                    XWPFParagraph p = doc.createParagraph();
                    p.setSpacingBefore(60);
                    p.setSpacingAfter(100);
                    addPlainRun(p, "预期差异：", FONT_BODY, 10.5, HEX_TEAL, true, false);
                    addDocxInlineSpans(p, MarkdownBlockParser.parseInline(variant.expectedDiffNote().trim()), 10.5, HEX_MUTED, false);
                }
            }
        }
    }

    private static void renderDocxCodeLines(XWPFDocument doc, List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            XWPFParagraph para = doc.createParagraph();
            para.setSpacingBefore(i == 0 ? 80 : 0);
            para.setSpacingAfter(i == lines.size() - 1 ? 120 : 0);
            para.setIndentationLeft(160);
            setParagraphShading(para, HEX_CODE_BG);
            XWPFRun run = para.createRun();
            run.setFontFamily(FONT_CODE);
            run.setFontSize(9.5);
            run.setColor(HEX_INK);
            run.setText(sanitizeXmlText(lines.get(i)));
        }
    }

    private static void addDocxSectionHeading(XWPFDocument doc, String text) {
        XWPFParagraph heading = doc.createParagraph();
        heading.setSpacingBefore(240);
        heading.setSpacingAfter(120);
        setKeepNext(heading);
        XWPFRun title = heading.createRun();
        title.setText(sanitizeXmlText(text));
        title.setBold(true);
        title.setFontFamily(FONT_BODY);
        title.setFontSize(16);
        title.setColor(HEX_TEAL);
    }

    private static void addDocxSubheading(XWPFDocument doc, String text, double fontSize) {
        XWPFParagraph heading = doc.createParagraph();
        heading.setSpacingBefore(180);
        heading.setSpacingAfter(80);
        setKeepNext(heading);
        addPlainRun(heading, text, FONT_BODY, fontSize, HEX_SUBHEADING, true, false);
    }

    private static void addDocxInlineSpans(XWPFParagraph para,
                                           List<InlineSpan> spans,
                                           double fontSize,
                                           String defaultColor,
                                           boolean forceBold) {
        for (InlineSpan span : spans) {
            if (span.text().isEmpty()) {
                continue;
            }
            String[] parts = span.text().replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    para.createRun().addBreak();
                }
                if (parts[i].isEmpty()) {
                    continue;
                }
                XWPFRun run = para.createRun();
                boolean isCode = span.style() == InlineStyle.CODE;
                run.setFontFamily(isCode ? FONT_CODE : FONT_BODY);
                run.setFontSize(isCode ? Math.max(9.0, fontSize - 0.5) : fontSize);
                run.setColor(isCode ? HEX_CODE_TEXT : defaultColor);
                run.setBold(forceBold || span.style() == InlineStyle.BOLD || span.style() == InlineStyle.BOLD_ITALIC);
                run.setItalic(span.style() == InlineStyle.ITALIC || span.style() == InlineStyle.BOLD_ITALIC);
                if (isCode) {
                    var ctr = run.getCTR();
                    var rpr = ctr.isSetRPr() ? ctr.getRPr() : ctr.addNewRPr();
                    CTShd shd = rpr.sizeOfShdArray() == 0 ? rpr.addNewShd() : rpr.getShdArray(0);
                    shd.setVal(STShd.CLEAR);
                    shd.setFill(HEX_CODE_BG);
                }
                run.setText(sanitizeXmlText(parts[i]));
            }
        }
    }

    private static void addPlainRun(XWPFParagraph para,
                                    String text,
                                    String fontFamily,
                                    double fontSize,
                                    String color,
                                    boolean bold,
                                    boolean italic) {
        XWPFRun run = para.createRun();
        run.setFontFamily(fontFamily);
        run.setFontSize(fontSize);
        run.setColor(color);
        run.setBold(bold);
        run.setItalic(italic);
        run.setText(sanitizeXmlText(text));
    }

    private static void setKeepNext(XWPFParagraph para) {
        var ppr = para.getCTP().isSetPPr() ? para.getCTP().getPPr() : para.getCTP().addNewPPr();
        if (!ppr.isSetKeepNext()) {
            ppr.addNewKeepNext();
        }
    }

    private static void setParagraphShading(XWPFParagraph para, String hexFill) {
        var ppr = para.getCTP().isSetPPr() ? para.getCTP().getPPr() : para.getCTP().addNewPPr();
        CTShd shd = ppr.isSetShd() ? ppr.getShd() : ppr.addNewShd();
        shd.setVal(STShd.CLEAR);
        shd.setFill(hexFill);
    }

    // =========================================================================
    // PPTX 渲染
    // =========================================================================

    private static byte[] renderPptx(LessonSnapshotDTO lesson) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var ppt = new XMLSlideShow()) {
            ppt.setPageSize(new Dimension(SLIDE_WIDTH, SLIDE_HEIGHT));

            // 1. 封面页
            renderPptxCoverSlide(ppt, lesson);

            // 2. 各教学块分页渲染
            var citedSources = new LinkedHashSet<String>();
            List<LessonBlockDTO> blocks = lesson.blocks() == null ? List.of() : lesson.blocks();
            for (LessonBlockDTO block : blocks) {
                if (block == null) {
                    continue;
                }
                if (block.citedChunkIds() != null) {
                    block.citedChunkIds().stream().filter(s -> s != null && !s.isBlank()).forEach(citedSources::add);
                }
                String title = blockTitle(block);
                List<MdBlock> mdBlocks = new ArrayList<>();
                if (block.markdownContent() != null && !block.markdownContent().isBlank()) {
                    mdBlocks.addAll(MarkdownBlockParser.parse(block.markdownContent()));
                }
                if (block.blockType() == BlockType.EXERCISE && block.exercisePayload() != null) {
                    appendExerciseAsMdBlocks(mdBlocks, block.exercisePayload());
                }
                if (!mdBlocks.isEmpty()) {
                    renderPptxRichSlides(ppt, title, mdBlocks);
                } else if (!hasRunnableCode(block)) {
                    renderPptxRichSlides(ppt, title, List.of(new ParagraphBlock(List.of(new InlineSpan("（本节暂无正文）", InlineStyle.PLAIN)))));
                }

                if (hasRunnableCode(block)) {
                    CodePayloadDTO code = block.codePayload();
                    renderPptxCodeSlides(ppt, title + " · " + orDefault(code.language(), "python"),
                            code.runCommandHint(), splitSourceLines(code.sourceCode()));
                    if (code.variants() != null) {
                        for (CodeVariantDTO variant : code.variants()) {
                            if (variant == null || variant.sourceCode() == null || variant.sourceCode().isBlank()) {
                                continue;
                            }
                            String note = joinNonBlank("；", variant.changedSummary(), variant.expectedDiffNote());
                            renderPptxCodeSlides(ppt, "代码变体：" + orDefault(variant.label(), "对照变体"),
                                    note, splitSourceLines(variant.sourceCode()));
                        }
                    }
                }
            }

            // 3. 术语表
            List<TermGlossDTO> glossary = lesson.glossary() == null ? List.of() : lesson.glossary();
            if (!glossary.isEmpty()) {
                List<MdBlock> items = new ArrayList<>();
                for (TermGlossDTO t : glossary) {
                    if (t == null || t.term() == null || t.term().isBlank()) {
                        continue;
                    }
                    List<InlineSpan> spans = new ArrayList<>();
                    spans.add(new InlineSpan(t.term().trim() + "：", InlineStyle.BOLD));
                    spans.addAll(MarkdownBlockParser.parseInline(orDefault(t.formalDef(), "—")));
                    if (t.plainAnalogy() != null && !t.plainAnalogy().isBlank()) {
                        spans.add(new InlineSpan("（", InlineStyle.ITALIC));
                        spans.addAll(MarkdownBlockParser.parseInline(t.plainAnalogy().trim()));
                        spans.add(new InlineSpan("）", InlineStyle.ITALIC));
                    }
                    items.add(new BulletItemBlock(0, spans));
                }
                if (!items.isEmpty()) {
                    renderPptxRichSlides(ppt, "本课术语表", items);
                }
            }

            // 4. 参考来源
            if (!citedSources.isEmpty()) {
                List<MdBlock> items = citedSources.stream()
                        .<MdBlock>map(src -> new BulletItemBlock(0, List.of(new InlineSpan(src, InlineStyle.CODE))))
                        .toList();
                renderPptxRichSlides(ppt, "参考来源", items);
            }

            // 统一页脚编号
            List<XSLFSlide> slides = ppt.getSlides();
            for (int i = 0; i < slides.size(); i++) {
                addSlideFooter(slides.get(i), orDefault(lesson.title(), "Teacher-AI"), i + 1, slides.size());
            }

            ppt.getProperties().getExtendedProperties().getUnderlyingProperties().setSlides(slides.size());
            ppt.write(bytes);
        }
        return bytes.toByteArray();
    }

    private static void renderPptxCoverSlide(XMLSlideShow ppt, LessonSnapshotDTO lesson) {
        XSLFSlide slide = ppt.createSlide();
        addAccentBar(slide);

        String titleText = normalizeLineBreaks(orDefault(lesson.title(), "未命名课时"));
        String subtitle = normalizeSingleLine("第 " + lesson.versionNo() + " 版 · AI 互动备课讲义"
                + (lesson.targetAudience() != null && !lesson.targetAudience().isBlank()
                        ? " · " + lesson.targetAudience().trim() : "")
                + (lesson.durationMinutes() != null && lesson.durationMinutes() > 0
                        ? " · " + lesson.durationMinutes() + " 分钟" : ""));

        int titleDisplayWidth = displayWidth(titleText);
        // 字号有明确下限（18pt），结合总宽度与显式换行后的视觉行数决定字号，超出封面可用行数时按视觉行自动续页
        double titleFontSize;
        int charsPerTitleLine;
        if (titleDisplayWidth <= 54 && countCellVisualLines(titleText, 42) <= 2) {
            titleFontSize = 28.0;
            charsPerTitleLine = 42;
        } else if (titleDisplayWidth <= 160 && countCellVisualLines(titleText, 54) <= 3) {
            titleFontSize = 22.0;
            charsPerTitleLine = 54;
        } else {
            titleFontSize = 18.0;
            charsPerTitleLine = 66;
        }

        int maxCoverTitleLines = 4;
        List<String> titleChunks = countCellVisualLines(titleText, charsPerTitleLine) <= maxCoverTitleLines
                ? List.of(titleText)
                : splitByVisualLines(titleText, charsPerTitleLine, maxCoverTitleLines);
        String coverTitleText = titleChunks.getFirst();
        int coverTitleLines = Math.min(maxCoverTitleLines, Math.max(1, countCellVisualLines(coverTitleText, charsPerTitleLine)));
        int subtitleLines = Math.max(1, countCellVisualLines(subtitle, 84));
        int titleLineHeight = (int) Math.ceil(titleFontSize * 1.48);
        int subtitleHeight = 14 + subtitleLines * 20;
        int titleBoxHeight = Math.min(448, Math.max(92, coverTitleLines * titleLineHeight + subtitleHeight + 16));

        XSLFTextBox titleBox = slide.createTextBox();
        titleBox.setAnchor(new Rectangle(54, 44, 852, titleBoxHeight));
        titleBox.clearText();
        XSLFTextParagraph tp = titleBox.addNewTextParagraph();
        addPptxPlainRun(tp, coverTitleText, FONT_BODY, titleFontSize, COLOR_TEAL, true, false);

        XSLFTextParagraph vp = titleBox.addNewTextParagraph();
        vp.setSpaceBefore(6.0);
        addPptxPlainRun(vp, subtitle, FONT_BODY, 13.0, COLOR_MUTED, false, false);

        // 若标题超长导致封面放不下完整标题，紧随封面生成续页保留剩余全部标题文字（不截断、不重叠）
        if (titleChunks.size() > 1) {
            List<MdBlock> titleContinuation = new ArrayList<>();
            for (int c = 1; c < titleChunks.size(); c++) {
                titleContinuation.add(new ParagraphBlock(List.of(new InlineSpan(titleChunks.get(c), InlineStyle.BOLD))));
            }
            renderPptxRichSlides(ppt, "课程标题（续）", titleContinuation);
        }

        List<String> objectives = lesson.learningObjectives() == null ? List.of() : lesson.learningObjectives().stream()
                .filter(o -> o != null && !o.isBlank())
                .map(String::trim)
                .toList();
        if (!objectives.isEmpty()) {
            int bodyTop = 44 + titleBoxHeight + 16;
            int bodyHeight = 492 - bodyTop;
            int maxObjectiveLines = bodyHeight >= 96 ? Math.max(0, (bodyHeight - 40) / 26) : 0;
            int objCharsPerLine = 60;

            List<String> coverObjectives = new ArrayList<>();
            List<MdBlock> overflowObjectives = new ArrayList<>();
            int usedLines = 0;

            for (int idx = 0; idx < objectives.size(); idx++) {
                String obj = objectives.get(idx);
                String plainObj = MarkdownBlockParser.toPlainText(MarkdownBlockParser.parseInline(obj));
                int lines = countCellVisualLines(plainObj, objCharsPerLine);

                // 严格检查每一条目标（包括第一条！）是否超出封面剩余可用空间，禁止硬塞导致溢出
                if (maxObjectiveLines <= 0) {
                    overflowObjectives.add(new BulletItemBlock(0, MarkdownBlockParser.parseInline(obj)));
                    continue;
                }
                if (overflowObjectives.isEmpty() && usedLines + lines <= maxObjectiveLines) {
                    coverObjectives.add(obj);
                    usedLines += lines;
                    continue;
                }
                if (overflowObjectives.isEmpty() && coverObjectives.isEmpty() && maxObjectiveLines >= 2) {
                    // 第一条目标本身即超过封面可用空间：按可用行数拆分第一段上封面，剩余部分与后续目标全部续页
                    int coverChunkWidth = Math.max(objCharsPerLine, (maxObjectiveLines - 1) * objCharsPerLine);
                    List<String> splitFirst = splitPlainIntoBlocks(plainObj, coverChunkWidth);
                    coverObjectives.add(splitFirst.getFirst());
                    for (int s = 1; s < splitFirst.size(); s++) {
                        overflowObjectives.add(new BulletItemBlock(0, List.of(new InlineSpan(splitFirst.get(s), InlineStyle.PLAIN))));
                    }
                    usedLines = maxObjectiveLines;
                    continue;
                }
                overflowObjectives.add(new BulletItemBlock(0, MarkdownBlockParser.parseInline(obj)));
            }

            if (!coverObjectives.isEmpty()) {
                XSLFTextBox body = slide.createTextBox();
                body.setAnchor(new Rectangle(54, bodyTop, 852, bodyHeight));
                body.clearText();
                XSLFTextParagraph h = body.addNewTextParagraph();
                h.setSpaceAfter(8.0);
                addPptxPlainRun(h, "学习目标", FONT_BODY, 17.0, COLOR_SUBHEADING, true, false);

                for (String obj : coverObjectives) {
                    XSLFTextParagraph p = body.addNewTextParagraph();
                    p.setSpaceAfter(6.0);
                    p.setLeftMargin(16.0);
                    p.setIndent(-12.0);
                    addPptxPlainRun(p, "• ", FONT_BODY, 15.0, COLOR_TEAL, true, false);
                    addPptxInlineSpans(p, MarkdownBlockParser.parseInline(obj), 15.0, COLOR_INK, false);
                }
                ensureParagraph(body);
            }
            if (!overflowObjectives.isEmpty()) {
                String contTitle = coverObjectives.isEmpty() ? "学习目标" : "学习目标（续）";
                renderPptxRichSlides(ppt, contTitle, overflowObjectives);
            }
        }
    }

    private static void renderPptxRichSlides(XMLSlideShow ppt, String sectionTitle, List<MdBlock> mdBlocks) {
        List<MdBlock> pendingTextBlocks = new ArrayList<>();
        int currentWeight = 0;
        int pageNo = 0;

        for (MdBlock block : mdBlocks) {
            // 表格或围栏代码块使用独立版面避免挤压重叠
            if (block instanceof TableBlock table) {
                if (!pendingTextBlocks.isEmpty()) {
                    flushPptxTextSlide(ppt, slideHeading(sectionTitle, pageNo++), pendingTextBlocks);
                    pendingTextBlocks.clear();
                    currentWeight = 0;
                }
                renderPptxTableSlide(ppt, slideHeading(sectionTitle, pageNo++), table);
                continue;
            }
            if (block instanceof CodeBlock code) {
                if (!pendingTextBlocks.isEmpty()) {
                    flushPptxTextSlide(ppt, slideHeading(sectionTitle, pageNo++), pendingTextBlocks);
                    pendingTextBlocks.clear();
                    currentWeight = 0;
                }
                String codeTitle = code.language().isBlank() ? sectionTitle : sectionTitle + " · " + code.language();
                renderPptxCodeSlides(ppt, slideHeading(codeTitle, pageNo++), null, code.lines());
                continue;
            }
            if (block instanceof RuleBlock) {
                continue;
            }

            for (MdBlock piece : splitOversizedPptxBlock(block)) {
                int blockWeight = estimatePptxWeight(piece);
                if (!pendingTextBlocks.isEmpty() && currentWeight + blockWeight > PPT_MAX_WEIGHT_UNITS) {
                    flushPptxTextSlide(ppt, slideHeading(sectionTitle, pageNo++), pendingTextBlocks);
                    pendingTextBlocks.clear();
                    currentWeight = 0;
                }
                pendingTextBlocks.add(piece);
                currentWeight += blockWeight;
            }
        }
        if (!pendingTextBlocks.isEmpty()) {
            flushPptxTextSlide(ppt, slideHeading(sectionTitle, pageNo), pendingTextBlocks);
        }
    }

    private static void flushPptxTextSlide(XMLSlideShow ppt, String title, List<MdBlock> items) {
        XSLFSlide slide = ppt.createSlide();
        addSlideHeader(slide, title);

        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle(48, 92, 864, 404));
        box.clearText();

        for (MdBlock item : items) {
            if (item instanceof HeadingBlock h) {
                XSLFTextParagraph p = box.addNewTextParagraph();
                p.setSpaceBefore(8.0);
                p.setSpaceAfter(4.0);
                double size = h.level() <= 2 ? 17.5 : 16.0;
                addPptxInlineSpans(p, h.spans(), size, COLOR_SUBHEADING, true);
            } else if (item instanceof ParagraphBlock para) {
                XSLFTextParagraph p = box.addNewTextParagraph();
                p.setSpaceAfter(7.0);
                addPptxInlineSpans(p, para.spans(), 15.0, COLOR_INK, false);
            } else if (item instanceof BulletItemBlock ul) {
                XSLFTextParagraph p = box.addNewTextParagraph();
                p.setLeftMargin(18.0 + ul.indentLevel() * 16.0);
                p.setIndent(-12.0);
                p.setSpaceAfter(5.0);
                addPptxPlainRun(p, "• ", FONT_BODY, 15.0, COLOR_TEAL, true, false);
                addPptxInlineSpans(p, ul.spans(), 15.0, COLOR_INK, false);
            } else if (item instanceof OrderedItemBlock ol) {
                XSLFTextParagraph p = box.addNewTextParagraph();
                p.setLeftMargin(22.0 + ol.indentLevel() * 16.0);
                p.setIndent(-18.0);
                p.setSpaceAfter(5.0);
                addPptxPlainRun(p, ol.marker() + " ", FONT_BODY, 15.0, COLOR_TEAL, true, false);
                addPptxInlineSpans(p, ol.spans(), 15.0, COLOR_INK, false);
            } else if (item instanceof QuoteBlock quote) {
                XSLFTextParagraph p = box.addNewTextParagraph();
                p.setLeftMargin(16.0);
                p.setSpaceBefore(4.0);
                p.setSpaceAfter(7.0);
                addPptxPlainRun(p, "▍ ", FONT_BODY, 14.5, COLOR_TEAL, true, false);
                addPptxInlineSpans(p, quote.spans(), 14.5, COLOR_MUTED, false);
            }
        }
        ensureParagraph(box);
    }

    private static void ensureParagraph(XSLFTextBox box) {
        if (box.getTextParagraphs().isEmpty()) {
            box.addNewTextParagraph();
        }
    }

    private static String sanitizeXmlText(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (cp == 0x09 || cp == 0x0A || cp == 0x0D
                    || (cp >= 0x20 && cp <= 0xD7FF)
                    || (cp >= 0xE000 && cp <= 0xFFFD)
                    || (cp >= 0x10000 && cp <= 0x10FFFF)) {
                result.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return result.toString();
    }

    private static XSLFTextParagraph resetTableCellTextBody(XSLFTableCell cell) {
        cell.clearText();
        // POI 5.4.1 creates an empty txBody for new cells. Properties must precede paragraphs.
        CTTableCell tc = (CTTableCell) cell.getXmlObject();
        var body = tc.isSetTxBody() ? tc.getTxBody() : tc.addNewTxBody();
        if (body.getBodyPr() == null) {
            body.addNewBodyPr();
        }
        if (!body.isSetLstStyle()) {
            body.addNewLstStyle();
        }
        return cell.addNewTextParagraph();
    }

    private static List<MdBlock> splitOversizedPptxBlock(MdBlock block) {
        if (estimatePptxWeight(block) <= PPT_MAX_WEIGHT_UNITS) {
            return List.of(block);
        }
        int maxWidthPerSlide = Math.max(200, (PPT_MAX_WEIGHT_UNITS - 2) * PPT_CHARS_PER_LINE);
        if (block instanceof ParagraphBlock para) {
            return splitPlainIntoBlocks(MarkdownBlockParser.toPlainText(para.spans()), maxWidthPerSlide)
                    .stream().map(chunk -> (MdBlock) new ParagraphBlock(List.of(new InlineSpan(chunk, InlineStyle.PLAIN)))).toList();
        }
        if (block instanceof BulletItemBlock ul) {
            return splitPlainIntoBlocks(MarkdownBlockParser.toPlainText(ul.spans()), maxWidthPerSlide)
                    .stream().map(chunk -> (MdBlock) new BulletItemBlock(ul.indentLevel(), List.of(new InlineSpan(chunk, InlineStyle.PLAIN)))).toList();
        }
        if (block instanceof OrderedItemBlock ol) {
            List<String> chunks = splitPlainIntoBlocks(MarkdownBlockParser.toPlainText(ol.spans()), maxWidthPerSlide);
            List<MdBlock> out = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                String marker = i == 0 ? ol.marker() : "·";
                out.add(new OrderedItemBlock(marker, ol.indentLevel(), List.of(new InlineSpan(chunks.get(i), InlineStyle.PLAIN))));
            }
            return out;
        }
        if (block instanceof QuoteBlock quote) {
            return splitPlainIntoBlocks(MarkdownBlockParser.toPlainText(quote.spans()), maxWidthPerSlide)
                    .stream().map(chunk -> (MdBlock) new QuoteBlock(List.of(new InlineSpan(chunk, InlineStyle.PLAIN)))).toList();
        }
        return List.of(block);
    }

    private static List<String> splitPlainIntoBlocks(String text, int maxDisplayWidth) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int width = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int cw = c == '\n' ? PPT_CHARS_PER_LINE : (c > 0x7F ? 2 : 1);
            if (width + cw > maxDisplayWidth && !current.isEmpty()) {
                chunks.add(current.toString().trim());
                current.setLength(0);
                width = 0;
            }
            current.append(c);
            width += cw;
        }
        if (!current.isEmpty()) {
            chunks.add(current.toString().trim());
        }
        return chunks.isEmpty() ? List.of("") : chunks;
    }

    private static void renderPptxTableSlide(XMLSlideShow ppt, String title, TableBlock table) {
        int cols = table.headers().size();
        for (List<List<InlineSpan>> rowCells : table.rows()) {
            cols = Math.max(cols, rowCells.size());
        }
        if (cols == 0) {
            return;
        }
        double colWidth = 864.0 / cols;
        int charsPerCellLine = Math.max(10, (int) Math.floor(colWidth / 8.0));
        double maxTableHeight = 392.0;

        // 限制超长表头高度上限（必要时把表头超长部分拆成续表头行，防止表头撑爆页面）
        List<List<List<InlineSpan>>> headerSlices = splitOversizedTableRow(table.headers(), cols, charsPerCellLine, 4);
        List<List<InlineSpan>> primaryHeader = headerSlices.get(0);
        double headerHeight = estimatePptxRowHeight(primaryHeader, charsPerCellLine, 36.0);
        double maxBodyRowHeight = Math.max(120.0, maxTableHeight - headerHeight);
        int maxBodyLinesPerRow = Math.max(3, (int) Math.floor((maxBodyRowHeight - 16.0) / 17.5));

        List<List<List<InlineSpan>>> allRows = new ArrayList<>();
        // 若表头有溢出续行，放在首行前以保证完整信息不丢失
        for (int h = 1; h < headerSlices.size(); h++) {
            allRows.add(headerSlices.get(h));
        }
        for (List<List<InlineSpan>> rawRow : table.rows()) {
            allRows.addAll(splitOversizedTableRow(rawRow, cols, charsPerCellLine, maxBodyLinesPerRow));
        }

        int page = 0;
        int start = 0;
        do {
            List<List<List<InlineSpan>>> slice = new ArrayList<>();
            List<Double> rowHeights = new ArrayList<>();
            double usedHeight = headerHeight;
            int end = start;
            while (end < allRows.size()) {
                double rh = estimatePptxRowHeight(allRows.get(end), charsPerCellLine, 34.0);
                if (!slice.isEmpty() && (slice.size() >= 8 || usedHeight + rh > maxTableHeight)) {
                    break;
                }
                slice.add(allRows.get(end));
                rowHeights.add(Math.min(rh, maxBodyRowHeight));
                usedHeight += Math.min(rh, maxBodyRowHeight);
                end++;
            }

            XSLFSlide slide = ppt.createSlide();
            addSlideHeader(slide, page == 0 ? title : title + "（续）");

            XSLFTable xtable = slide.createTable();
            xtable.setAnchor(new Rectangle(48, 96, 864, (int) Math.min(maxTableHeight, Math.ceil(usedHeight))));

            XSLFTableRow hRow = xtable.addRow();
            hRow.setHeight(headerHeight);
            for (int c = 0; c < cols; c++) {
                XSLFTableCell cell = hRow.addCell();
                cell.setFillColor(COLOR_TABLE_HEADER);
                XSLFTextParagraph p = resetTableCellTextBody(cell);
                List<InlineSpan> hSpans = c < primaryHeader.size() ? primaryHeader.get(c) : List.of();
                addPptxInlineSpans(p, hSpans, 12.5, COLOR_TEAL, true);
            }
            for (int r = 0; r < slice.size(); r++) {
                XSLFTableRow row = xtable.addRow();
                row.setHeight(rowHeights.get(r));
                List<List<InlineSpan>> rowData = slice.get(r);
                for (int c = 0; c < cols; c++) {
                    XSLFTableCell cell = row.addCell();
                    if (r % 2 == 1) {
                        cell.setFillColor(COLOR_TABLE_ALT);
                    }
                    XSLFTextParagraph p = resetTableCellTextBody(cell);
                    List<InlineSpan> spans = c < rowData.size() ? rowData.get(c) : List.of();
                    addPptxInlineSpans(p, spans, 12.0, COLOR_INK, false);
                }
            }
            for (int c = 0; c < cols; c++) {
                xtable.setColumnWidth(c, colWidth);
            }
            start = end;
            page++;
        } while (start < allRows.size());
    }

    private static List<List<List<InlineSpan>>> splitOversizedTableRow(List<List<InlineSpan>> rawRow,
                                                                       int cols,
                                                                       int charsPerLine,
                                                                       int maxLinesPerRow) {
        int maxLines = 1;
        for (int c = 0; c < cols; c++) {
            List<InlineSpan> cell = c < rawRow.size() ? rawRow.get(c) : List.of();
            maxLines = Math.max(maxLines, countCellVisualLines(MarkdownBlockParser.toPlainText(cell), charsPerLine));
        }
        if (maxLines <= maxLinesPerRow) {
            List<List<InlineSpan>> padded = new ArrayList<>(cols);
            for (int c = 0; c < cols; c++) {
                padded.add(c < rawRow.size() ? rawRow.get(c) : List.of());
            }
            return List.of(padded);
        }
        int maxWidthPerSlice = Math.max(charsPerLine, charsPerLine * maxLinesPerRow);
        List<List<String>> perColChunks = new ArrayList<>(cols);
        int sliceCount = 1;
        for (int c = 0; c < cols; c++) {
            List<InlineSpan> cell = c < rawRow.size() ? rawRow.get(c) : List.of();
            String plain = MarkdownBlockParser.toPlainText(cell);
            List<String> chunks = countCellVisualLines(plain, charsPerLine) <= maxLinesPerRow
                    ? List.of(plain)
                    : splitByVisualLines(plain, charsPerLine, maxLinesPerRow);
            perColChunks.add(chunks);
            sliceCount = Math.max(sliceCount, chunks.size());
        }
        List<List<List<InlineSpan>>> rows = new ArrayList<>(sliceCount);
        for (int s = 0; s < sliceCount; s++) {
            List<List<InlineSpan>> row = new ArrayList<>(cols);
            for (int c = 0; c < cols; c++) {
                List<String> chunks = perColChunks.get(c);
                String text = s < chunks.size() ? chunks.get(s) : (s > 0 && c == 0 ? "（续）" : "");
                if (s == 0 && chunks.size() == 1 && c < rawRow.size()) {
                    row.add(rawRow.get(c));
                } else {
                    row.add(text.isEmpty() ? List.of() : List.of(new InlineSpan(text, InlineStyle.PLAIN)));
                }
            }
            rows.add(row);
        }
        return rows;
    }

    private static int countCellVisualLines(String plain, int charsPerLine) {
        if (plain == null || plain.isEmpty()) {
            return 1;
        }
        String normalized = normalizeLineBreaks(plain);
        int lines = 0;
        for (String seg : normalized.split("\n", -1)) {
            lines += Math.max(1, (int) Math.ceil(displayWidth(seg) / (double) Math.max(1, charsPerLine)));
        }
        return Math.max(1, lines);
    }

    /** 按显式换行与每行视觉宽度切分为多个块，确保每块视觉行数不超过 maxLinesPerChunk，同时不在同一物理行内部插入多余换行符。 */
    private static List<String> splitByVisualLines(String text, int charsPerLine, int maxLinesPerChunk) {
        if (text == null || text.isEmpty()) {
            return List.of("");
        }
        int safeWidth = Math.max(4, charsPerLine);
        int safeLines = Math.max(1, maxLinesPerChunk);
        String normalized = normalizeLineBreaks(text);

        record VisualSegment(String text, boolean startsNewPhysicalLine) {}
        List<VisualSegment> segments = new ArrayList<>();
        String[] physicalLines = normalized.split("\n", -1);
        for (int pIdx = 0; pIdx < physicalLines.length; pIdx++) {
            String physical = physicalLines[pIdx];
            if (physical.isEmpty()) {
                segments.add(new VisualSegment("", pIdx > 0));
                continue;
            }
            if (displayWidth(physical) <= safeWidth) {
                segments.add(new VisualSegment(physical, pIdx > 0));
                continue;
            }
            boolean firstOfPhysical = true;
            StringBuilder lineBuf = new StringBuilder();
            int width = 0;
            for (int i = 0; i < physical.length(); ) {
                int cp = physical.codePointAt(i);
                int charLen = Character.charCount(cp);
                int cw = cp > 0x7F ? 2 : 1;
                if (width + cw > safeWidth && !lineBuf.isEmpty()) {
                    segments.add(new VisualSegment(lineBuf.toString(), pIdx > 0 && firstOfPhysical));
                    firstOfPhysical = false;
                    lineBuf.setLength(0);
                    width = 0;
                }
                lineBuf.appendCodePoint(cp);
                width += cw;
                i += charLen;
            }
            if (!lineBuf.isEmpty()) {
                segments.add(new VisualSegment(lineBuf.toString(), pIdx > 0 && firstOfPhysical));
            }
        }
        if (segments.isEmpty()) {
            return List.of("");
        }
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < segments.size(); start += safeLines) {
            int end = Math.min(segments.size(), start + safeLines);
            StringBuilder chunk = new StringBuilder();
            for (int j = start; j < end; j++) {
                VisualSegment seg = segments.get(j);
                if (j > start && seg.startsNewPhysicalLine()) {
                    chunk.append('\n');
                }
                chunk.append(seg.text());
            }
            chunks.add(chunk.toString());
        }
        return chunks;
    }

    private static String normalizeLineBreaks(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String normalizeSingleLine(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\r\\n\\t]+", " ").replaceAll(" {2,}", " ").trim();
    }

    private static double estimatePptxRowHeight(List<List<InlineSpan>> rowCells, int charsPerLine, double minHeight) {
        int maxLines = 1;
        for (List<InlineSpan> cell : rowCells) {
            maxLines = Math.max(maxLines, countCellVisualLines(MarkdownBlockParser.toPlainText(cell), charsPerLine));
        }
        return Math.max(minHeight, 16.0 + maxLines * 17.5);
    }

    private static void renderPptxCodeSlides(XMLSlideShow ppt, String title, String caption, List<String> codeLines) {
        List<String> rawLines = codeLines == null || codeLines.isEmpty() ? List.of("") : codeLines;
        List<String> wrappedLines = new ArrayList<>();
        int maxCodeWidth = 76;
        for (String line : rawLines) {
            if (displayWidth(line) <= maxCodeWidth) {
                wrappedLines.add(line);
            } else {
                StringBuilder buf = new StringBuilder();
                int w = 0;
                for (int i = 0; i < line.length(); i++) {
                    char c = line.charAt(i);
                    int cw = c > 0x7F ? 2 : 1;
                    if (w + cw > maxCodeWidth && !buf.isEmpty()) {
                        wrappedLines.add(buf.toString());
                        buf.setLength(0);
                        buf.append("    ");
                        w = 4;
                    }
                    buf.append(c);
                    w += cw;
                }
                if (!buf.isEmpty()) {
                    wrappedLines.add(buf.toString());
                }
            }
        }
        List<String> lines = wrappedLines.isEmpty() ? List.of("") : wrappedLines;
        for (int start = 0, page = 0; start < lines.size(); start += PPT_CODE_LINES_PER_SLIDE, page++) {
            int end = Math.min(lines.size(), start + PPT_CODE_LINES_PER_SLIDE);
            XSLFSlide slide = ppt.createSlide();
            addSlideHeader(slide, page == 0 ? title : title + "（续）");

            int codeTop = 94;
            if (page == 0 && caption != null && !caption.isBlank()) {
                XSLFTextBox capBox = slide.createTextBox();
                capBox.setAnchor(new Rectangle(48, 86, 864, 34));
                capBox.clearText();
                XSLFTextParagraph cp = capBox.addNewTextParagraph();
                addPptxInlineSpans(cp, MarkdownBlockParser.parseInline(caption.trim()), 12.5, COLOR_MUTED, false);
                codeTop = 124;
            }

            XSLFTextBox codeBox = slide.createTextBox();
            codeBox.setAnchor(new Rectangle(48, codeTop, 864, 496 - codeTop));
            codeBox.setFillColor(COLOR_CODE_BG);
            codeBox.clearText();
            for (int i = start; i < end; i++) {
                XSLFTextParagraph p = codeBox.addNewTextParagraph();
                p.setSpaceAfter(1.5);
                addPptxPlainRun(p, lines.get(i).isEmpty() ? " " : lines.get(i),
                        FONT_CODE, 12.5, COLOR_INK, false, false);
            }
            ensureParagraph(codeBox);
        }
    }

    private static void addSlideHeader(XSLFSlide slide, String heading) {
        addAccentBar(slide);
        XSLFTextBox header = slide.createTextBox();
        header.setAnchor(new Rectangle(48, 22, 864, 58));
        header.clearText();
        XSLFTextParagraph p = header.addNewTextParagraph();
        addPptxPlainRun(p, truncateCodePoints(normalizeSingleLine(heading), 34),
                FONT_BODY, 22.0, COLOR_TEAL, true, false);
    }

    private static void addAccentBar(XSLFSlide slide) {
        XSLFAutoShape bar = slide.createAutoShape();
        bar.setAnchor(new Rectangle(0, 0, SLIDE_WIDTH, 6));
        bar.setFillColor(COLOR_TEAL);
    }

    private static void addSlideFooter(XSLFSlide slide, String lessonTitle, int index, int total) {
        XSLFTextBox footer = slide.createTextBox();
        footer.setAnchor(new Rectangle(48, 504, 864, 24));
        footer.clearText();
        XSLFTextParagraph p = footer.addNewTextParagraph();
        addPptxPlainRun(p, truncateCodePoints(normalizeSingleLine(lessonTitle), 40) + "    |    " + index + " / " + total,
                FONT_BODY, 10.0, COLOR_MUTED, false, false);
    }

    private static void addPptxInlineSpans(XSLFTextParagraph para,
                                           List<InlineSpan> spans,
                                           double fontSize,
                                           Color defaultColor,
                                           boolean forceBold) {
        for (InlineSpan span : spans) {
            if (span.text().isEmpty()) {
                continue;
            }
            boolean isCode = span.style() == InlineStyle.CODE;
            addPptxPlainRun(para, span.text(), isCode ? FONT_CODE : FONT_BODY,
                    isCode ? Math.max(11.0, fontSize - 1.0) : fontSize,
                    isCode ? COLOR_CODE_TEXT : defaultColor,
                    forceBold || span.style() == InlineStyle.BOLD || span.style() == InlineStyle.BOLD_ITALIC,
                    span.style() == InlineStyle.ITALIC || span.style() == InlineStyle.BOLD_ITALIC);
        }
    }

    private static void addPptxPlainRun(XSLFTextParagraph para,
                                        String text,
                                        String fontFamily,
                                        double fontSize,
                                        Color color,
                                        boolean bold,
                                        boolean italic) {
        String[] lines = sanitizeXmlText(text).replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                para.addLineBreak();
            }
            if (lines[i].isEmpty()) {
                continue;
            }
            XSLFTextRun run = para.addNewTextRun();
            run.setText(lines[i]);
            run.setFontFamily(fontFamily);
            run.setFontSize(fontSize);
            run.setFontColor(color);
            run.setBold(bold);
            run.setItalic(italic);
        }
    }

    private static int estimatePptxWeight(MdBlock block) {
        String text = switch (block) {
            case HeadingBlock h -> MarkdownBlockParser.toPlainText(h.spans());
            case ParagraphBlock p -> MarkdownBlockParser.toPlainText(p.spans());
            case BulletItemBlock u -> MarkdownBlockParser.toPlainText(u.spans());
            case OrderedItemBlock o -> o.marker() + " " + MarkdownBlockParser.toPlainText(o.spans());
            case QuoteBlock q -> MarkdownBlockParser.toPlainText(q.spans());
            default -> "";
        };
        int lines = 0;
        for (String line : text.split("\n", -1)) {
            int width = displayWidth(line);
            lines += Math.max(1, (int) Math.ceil(width / (double) PPT_CHARS_PER_LINE));
        }
        int padding = (block instanceof HeadingBlock) ? 2 : 1;
        return Math.max(1, lines + padding);
    }

    private static int displayWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            w += (c > 0x7F) ? 2 : 1;
        }
        return w;
    }

    private static void appendExerciseAsMdBlocks(List<MdBlock> out, ExercisePayloadDTO quiz) {
        out.add(new HeadingBlock(2, List.of(new InlineSpan("随堂自测", InlineStyle.PLAIN))));
        if (quiz.question() != null && !quiz.question().isBlank()) {
            List<InlineSpan> qSpans = MarkdownBlockParser.parseInline(quiz.question().trim()).stream()
                    .map(span -> span.style() == InlineStyle.PLAIN
                            ? new InlineSpan(span.text(), InlineStyle.BOLD)
                            : span)
                    .toList();
            out.add(new ParagraphBlock(qSpans));
        }
        if (quiz.options() != null) {
            for (ExerciseOptionDTO opt : quiz.options()) {
                if (opt == null) {
                    continue;
                }
                List<InlineSpan> spans = new ArrayList<>();
                spans.addAll(MarkdownBlockParser.parseInline(orDefault(opt.text(), "")));
                out.add(new OrderedItemBlock(orDefault(opt.key(), "") + ".", 0, spans));
            }
        }
        List<InlineSpan> ans = new ArrayList<>();
        ans.add(new InlineSpan("参考答案：" + orDefault(quiz.correctKey(), "—"), InlineStyle.BOLD));
        if (quiz.explanation() != null && !quiz.explanation().isBlank()) {
            ans.add(new InlineSpan("\n解析：", InlineStyle.BOLD));
            ans.addAll(MarkdownBlockParser.parseInline(quiz.explanation().trim()));
        }
        out.add(new QuoteBlock(ans));
    }

    // =========================================================================
    // 公共工具
    // =========================================================================

    private static boolean hasRunnableCode(LessonBlockDTO block) {
        return block.blockType() == BlockType.CODE
                && block.codePayload() != null
                && block.codePayload().sourceCode() != null
                && !block.codePayload().sourceCode().isBlank();
    }

    private static String blockTitle(LessonBlockDTO block) {
        if (block.title() != null && !block.title().isBlank()) {
            return block.title().trim();
        }
        return orDefault(block.blockId(), "教学章节");
    }

    private static String slideHeading(String base, int pageNo) {
        return pageNo == 0 ? base : base + "（续）";
    }

    private static String truncateCodePoints(String value, int maxCodePoints) {
        if (value == null) {
            return "";
        }
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints - 1)) + "…";
    }

    private static List<String> splitSourceLines(String source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        String normalized = source.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>(Arrays.asList(normalized.split("\n", -1)));
        if (normalized.endsWith("\n") && lines.size() > 1) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    private static String orDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static String joinNonBlank(String delimiter, String... items) {
        List<String> nonBlank = new ArrayList<>();
        for (String item : items) {
            if (item != null && !item.isBlank()) {
                nonBlank.add(item.trim());
            }
        }
        return String.join(delimiter, nonBlank);
    }
}
