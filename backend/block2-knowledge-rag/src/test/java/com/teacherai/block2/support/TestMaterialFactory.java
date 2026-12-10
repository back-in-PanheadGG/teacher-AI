package com.teacherai.block2.support;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.SlideLayout;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 测试素材工厂：在内存里现场生成真实的 PDF / PPTX / DOCX / TXT 字节流，
 * 不依赖任何二进制测试资源文件（仓库保持洁净、体积零增长）。
 *
 * <p>PDF 需要中文时使用系统 TTF 字体（SimHei/SimKai/SimFang/DengXian）做子集嵌入；
 * 若运行环境没有任何中文字体，则退化为纯 ASCII 内容，相关用例通过 JUnit Assumption 跳过。</p>
 */
public final class TestMaterialFactory {

    private static final List<Path> CJK_FONT_CANDIDATES = List.of(
            Path.of("C:\\Windows\\Fonts\\simhei.ttf"),
            Path.of("C:\\Windows\\Fonts\\simkai.ttf"),
            Path.of("C:\\Windows\\Fonts\\simfang.ttf"),
            Path.of("C:\\Windows\\Fonts\\Deng.ttf"),
            Path.of("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"),
            Path.of("/System/Library/Fonts/STHeiti Light.ttc")
    );

    private TestMaterialFactory() {
    }

    /** 当前环境是否有可用于 PDF 的中文 TTF 字体。 */
    public static boolean cjkFontAvailable() {
        return firstCjkFont() != null;
    }

    private static Path firstCjkFont() {
        for (Path candidate : CJK_FONT_CANDIDATES) {
            if (candidate.toString().endsWith(".ttf") && Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    // ===================== PDF =====================

    /**
     * 生成 3 页 PDF：第 1 页基础概念、第 2 页插入指针顺序、第 3 页复杂度分析。
     */
    public static byte[] pdfThreePages() throws Exception {
        Path fontPath = firstCjkFont();
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDFont font = (fontPath != null)
                    ? PDType0Font.load(document, fontPath.toFile())
                    : new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            boolean cjk = fontPath != null;

            addPage(document, font, cjk
                    ? List.of("第 1 章 单链表基础", "单链表由结点组成，每个结点包含数据域 data 与指针域 next。",
                    "头指针 head 指向第一个结点，空链表时 head 为 null。")
                    : List.of("Chapter 1 Linked List Basics",
                    "A single linked list is made of nodes holding data and a next pointer.",
                    "The head pointer references the first node; head is null for an empty list."));

            addPage(document, font, cjk
                    ? List.of("第 2 章 插入与删除", "在结点 p 后插入新结点 s 时，必须先执行 s.next = p.next，",
                    "再执行 p.next = s，否则后继链表会丢失，造成断链。")
                    : List.of("Chapter 2 Insert And Delete",
                    "To insert node s after node p, you must first run s.next = p.next,",
                    "then run p.next = s, otherwise the successor list is lost (broken chain)."));

            addPage(document, font, cjk
                    ? List.of("第 3 章 复杂度分析", "按位查找单链表第 i 个结点需要从头顺序遍历，平均时间复杂度为 O(n)。",
                    "已知前驱结点时，插入与删除操作的时间复杂度为 O(1)。")
                    : List.of("Chapter 3 Complexity",
                    "Locating the i-th node requires sequential traversal, so it is O(n) on average.",
                    "Insert and delete are O(1) when the predecessor node is already known."));

            document.save(out);
            return out.toByteArray();
        }
    }

    private static void addPage(PDDocument document, PDFont font, List<String> lines) throws Exception {
        PDPage page = new PDPage(PDRectangle.A4);
        document.addPage(page);
        try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
            stream.beginText();
            stream.setFont(font, 14);
            stream.newLineAtOffset(60, 760);
            stream.setLeading(24f);
            for (String line : lines) {
                stream.showText(line);
                stream.newLine();
            }
            stream.endText();
        }
    }

    // ===================== PPTX =====================

    /**
     * 生成 2 页 PPTX：每页含标题、正文与备注（备注里放“讲解要点”）。
     */
    public static byte[] pptxTwoSlides() throws Exception {
        try (XMLSlideShow slideShow = new XMLSlideShow();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            addSlide(slideShow,
                    "第 1 章 单链表基础",
                    List.of("单链表由结点组成，结点包含数据域与指针域。", "头指针指向第一个结点，空链表时 head 为 null。"),
                    "讲解要点：先用数组扩容痛点引出链表。");
            addSlide(slideShow,
                    "第 2 章 插入与删除",
                    List.of("在结点 p 后插入结点 s，必须先改 s.next，再改 p.next。", "已知前驱时插入删除时间复杂度为 O(1)。"),
                    "讲解要点：让学生上黑板画断链的错误顺序。");
            slideShow.write(out);
            return out.toByteArray();
        }
    }

    private static void addSlide(XMLSlideShow slideShow, String title, List<String> bodyLines, String notes) {
        XSLFSlide slide = slideShow.createSlide(
                slideShow.getSlideMasters().get(0).getLayout(SlideLayout.TITLE_AND_CONTENT));
        XSLFTextShape titleShape = slide.getPlaceholder(0);
        titleShape.setText(title);
        XSLFTextShape bodyShape = slide.getPlaceholder(1);
        bodyShape.setText(String.join("\n", bodyLines));

        XSLFNotes notesPage = slideShow.getNotesSlide(slide);
        if (notesPage == null) {
            notesPage = slide.getNotes();
        }
        if (notesPage != null) {
            XSLFTextBox notesBox = notesPage.createTextBox();
            notesBox.setAnchor(new java.awt.Rectangle(40, 40, 560, 120));
            notesBox.setText(notes);
        }
    }

    // ===================== DOCX =====================

    /**
     * 生成 DOCX：一个标题、两段正文、一张两行两列表格。
     */
    public static byte[] docxWithHeadingAndTable() throws Exception {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph heading = document.createParagraph();
            heading.setStyle("Heading1");
            heading.createRun().setText("第 1 章 单链表基础");

            XWPFParagraph paragraph1 = document.createParagraph();
            paragraph1.createRun().setText("单链表由若干结点组成，每个结点包含数据域 data 与指针域 next，逻辑相邻的元素物理上不必连续。");

            XWPFParagraph paragraph2 = document.createParagraph();
            paragraph2.createRun().setText("在结点 p 后插入新结点 s 时，必须先执行 s.next = p.next，再执行 p.next = s，否则会断链。");

            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("操作");
            table.getRow(0).getCell(1).setText("时间复杂度");
            table.getRow(1).getCell(0).setText("按位查找");
            table.getRow(1).getCell(1).setText("O(n)");

            document.write(out);
            return out.toByteArray();
        }
    }

    /**
     * 生成 DOCX：第一个标题故意超长（用于验证 section_title 的 255 截断保护）。
     *
     * @param headingLength 标题字符数
     */
    public static byte[] docxWithLongHeading(int headingLength) throws Exception {
        StringBuilder heading = new StringBuilder("第 1 章 ");
        while (heading.length() < headingLength) {
            heading.append("超长章节标题用于验证字段截断");
        }
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph headingParagraph = document.createParagraph();
            headingParagraph.setStyle("Heading1");
            headingParagraph.createRun().setText(heading.toString());

            XWPFParagraph body = document.createParagraph();
            body.createRun().setText("单链表由若干结点组成，每个结点包含数据域与指针域。");

            document.write(out);
            return out.toByteArray();
        }
    }

    // ===================== TXT =====================

    /**
     * 生成 200 行纯文本（UTF-8），用于验证“第 A-B 行”定位。
     */
    public static byte[] plainTextTwoHundredLines() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 200; i++) {
            sb.append("第 ").append(i).append(" 行：实验指导要求实现单链表的插入、删除与遍历三个基本操作。\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ===================== 损坏文件 =====================

    /** 伪造一份“扩展名是 pdf、内容其实是垃圾字节”的坏文件。 */
    public static byte[] corruptPdf() {
        return "THIS-IS-NOT-A-VALID-PDF-CONTENT".getBytes(StandardCharsets.UTF_8);
    }
}
