package com.teacherai.block4.service;

import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.TermGlossDTO;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.xmlbeans.XmlError;
import org.apache.xmlbeans.XmlObject;
import org.apache.xmlbeans.XmlOptions;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.presentationml.x2006.main.PresentationDocument;
import org.openxmlformats.schemas.presentationml.x2006.main.SldDocument;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.DocumentDocument;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** B4（DOCX/PPTX 富文本 Markdown 渲染与排版）与无代码课程导出回归测试。 */
class OfficeRendererRegressionTest {

    @Test
    void docxRendersRichMarkdownWithoutRawSymbolsAndPreservesCodeVerbatim() throws Exception {
        LessonSnapshotDTO snapshot = sampleCodingLesson();
        byte[] docxBytes = OfficeRenderer.render(snapshot, ExportFormat.DOCX);
        assertValidDocxPackage(docxBytes);

        try (var doc = new XWPFDocument(new ByteArrayInputStream(docxBytes))) {
            List<String> proseTexts = new ArrayList<>();
            List<String> codeTexts = new ArrayList<>();
            boolean hasBoldRun = false;
            boolean hasItalicRun = false;
            boolean hasInlineCodeRun = false;

            for (XWPFParagraph p : doc.getParagraphs()) {
                String text = p.getText();
                boolean isCodePara = p.getRuns().stream().allMatch(r -> "Consolas".equals(r.getFontFamily())) && !p.getRuns().isEmpty();
                if (isCodePara) {
                    codeTexts.add(text);
                } else {
                    proseTexts.add(text);
                }
                for (XWPFRun run : p.getRuns()) {
                    if (run.isBold() && "闭区间".equals(run.text())) {
                        hasBoldRun = true;
                    }
                    if (run.isItalic() && "单调递增".equals(run.text())) {
                        hasItalicRun = true;
                    }
                    if ("Consolas".equals(run.getFontFamily()) && "left <= right".equals(run.text())) {
                        hasInlineCodeRun = true;
                    }
                }
            }

            String allProse = String.join("\n", proseTexts);
            assertThat(allProse).doesNotContain("## ");
            assertThat(allProse).doesNotContain("**闭区间**");
            assertThat(allProse).doesNotContain("`left <= right`");
            assertThat(allProse).doesNotContain("> 本课通过");
            assertThat(allProse).contains("课堂导入").contains("闭区间").contains("left <= right").contains("本课通过");
            assertThat(allProse).contains("y = ax² + bx + c").doesNotContain("$y = ax^2 + bx + c$");

            assertThat(hasBoldRun).isTrue();
            assertThat(hasItalicRun).isTrue();
            assertThat(hasInlineCodeRun).isTrue();

            // 表格被渲染为原生 XWPFTable
            assertThat(doc.getTables()).hasSize(1);
            assertThat(doc.getTables().get(0).getRow(0).getCell(0).getText()).contains("区间约定");
            assertThat(doc.getTables().get(0).getRow(1).getCell(1).getText()).contains("left <= right");

            // 代码内容保持 100% 完整，包含 ** 幂运算和 __name__
            String allCode = String.join("\n", codeTexts);
            assertThat(allCode).contains("if __name__ == \"__main__\":");
            assertThat(allCode).contains("mid = (left + right) // 2");
            assertThat(allCode).contains("val = 2 ** 3");
        }
    }

    @Test
    void pptxRendersRichMarkdownTablesAndCodeWithoutRawSymbols() throws Exception {
        LessonSnapshotDTO snapshot = sampleCodingLesson();
        byte[] pptxBytes = OfficeRenderer.render(snapshot, ExportFormat.PPTX);

        try (var ppt = new XMLSlideShow(new ByteArrayInputStream(pptxBytes))) {
            assertThat(ppt.getSlides().size()).isGreaterThanOrEqualTo(5);

            StringBuilder prose = new StringBuilder();
            StringBuilder code = new StringBuilder();
            boolean hasTable = false;
            boolean hasBold = false;
            boolean hasInlineCode = false;

            for (XSLFSlide slide : ppt.getSlides()) {
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTable table) {
                        hasTable = true;
                        assertThat(table.getRows()).hasSize(2);
                    } else if (shape instanceof XSLFTextShape textShape) {
                        boolean isCodeBox = textShape.getFillColor() != null;
                        for (XSLFTextParagraph p : textShape.getTextParagraphs()) {
                            String lineText = p.getText();
                            if (isCodeBox) {
                                code.append(lineText).append('\n');
                            } else {
                                prose.append(lineText).append('\n');
                            }
                            for (XSLFTextRun run : p.getTextRuns()) {
                                if (run.isBold() && "闭区间".equals(run.getRawText())) {
                                    hasBold = true;
                                }
                                if ("Consolas".equals(run.getFontFamily()) && "left <= right".equals(run.getRawText())) {
                                    hasInlineCode = true;
                                }
                            }
                        }
                    }
                }
            }

            assertThat(prose.toString()).doesNotContain("## ").doesNotContain("**闭区间**").doesNotContain("`left <= right`").doesNotContain("> 本课通过");
            assertThat(prose.toString()).contains("闭区间").contains("left <= right").contains("本课通过");
            assertThat(hasBold).isTrue();
            assertThat(hasInlineCode).isTrue();
            assertThat(hasTable).isTrue();
            assertThat(code.toString()).contains("if __name__ == \"__main__\":");
            assertThat(code.toString()).contains("val = 2 ** 3");
        }
        assertValidPptxPackage(pptxBytes);
    }

    @Test
    void nonCodeLessonExportsContainNoCodeSectionsOrPlaceholders() throws Exception {
        LessonSnapshotDTO mathLesson = new LessonSnapshotDTO(
                "ver-math-1", "proj-math", "lesson-math", 1, null,
                "分数大小比较",
                List.of("掌握同分母分数大小比较", "掌握同分子分数大小比较"),
                List.of(
                        new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "课堂导入",
                                "## 分蛋糕问题\n小明吃了 **1/4**，小红吃了 **3/4**，谁吃得多？", null, List.of()),
                        new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, "比较规则",
                                "- 同分母比分子，分子越大分数越大\n- 同分子比分母，分母越大分数越小", null, List.of()),
                        new LessonBlockDTO("blk_ex_01", BlockType.EXERCISE, "课堂自测",
                                "选出较大的分数。", null, List.of(), null, null,
                                new ExercisePayloadDTO("比较 2/5 和 3/5 的大小：",
                                        List.of(new ExerciseOptionDTO("A", "2/5 大"), new ExerciseOptionDTO("B", "3/5 大")),
                                        "B", "分母相同，分子 3 > 2，所以 3/5 更大。", null),
                                List.of()),
                        new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "课堂小结",
                                "牢记同分母与同分子两条口诀。", null, List.of())
                ),
                "/api/versions/ver-math-1/preview", "v1", Instant.now(), List.of(), List.of()
        );

        byte[] docxBytes = OfficeRenderer.render(mathLesson, ExportFormat.DOCX);
        assertValidDocxPackage(docxBytes);
        try (var doc = new XWPFDocument(new ByteArrayInputStream(docxBytes))) {
            String fullText = doc.getParagraphs().stream().map(XWPFParagraph::getText).reduce("", (a, b) -> a + "\n" + b);
            assertThat(fullText).contains("分蛋糕问题").contains("3/5 更大").doesNotContain("python").doesNotContain("代码变体").doesNotContain("断点");
        }
        byte[] pptxBytes = OfficeRenderer.render(mathLesson, ExportFormat.PPTX);
        try (var ppt = new XMLSlideShow(new ByteArrayInputStream(pptxBytes))) {
            StringBuilder fullText = new StringBuilder();
            for (XSLFSlide slide : ppt.getSlides()) {
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape ts) {
                        fullText.append(ts.getText()).append('\n');
                    }
                }
            }
            assertThat(fullText.toString()).contains("分蛋糕问题").doesNotContain("python").doesNotContain("代码变体").doesNotContain("断点");
        }
        assertValidPptxPackage(pptxBytes);
    }

    private static final String DRAWING = "http://schemas.openxmlformats.org/drawingml/2006/main";

    private static void assertValidPptxPackage(byte[] bytes) throws Exception {
        var parts = assertValidPackage(bytes);
        assertSchema("ppt/presentation.xml", PresentationDocument.Factory.parse(parts.get("ppt/presentation.xml")));
        int slides = 0;
        for (var entry : parts.entrySet()) {
            String path = entry.getKey();
            Document xml = entry.getValue();
            if (path.matches("ppt/slides/slide\\d+\\.xml")) {
                assertSchema(path, SldDocument.Factory.parse(xml));
                slides++;
            }
            var cells = xml.getElementsByTagNameNS(DRAWING, "tc");
            for (int i = 0; i < cells.getLength(); i++) {
                var bodies = ((Element) cells.item(i)).getElementsByTagNameNS(DRAWING, "txBody");
                assertThat(bodies.getLength()).as("%s cell %d", path, i).isOne();
                Element body = (Element) bodies.item(0);
                assertThat(body.getParentNode()).isSameAs(cells.item(i));
                assertThat(body.getElementsByTagNameNS("*", "*").item(0).getLocalName()).isEqualTo("bodyPr");
                assertThat(body.getElementsByTagNameNS(DRAWING, "lstStyle").getLength()).isOne();
                assertThat(body.getElementsByTagNameNS(DRAWING, "p").getLength()).isPositive();
            }
            var texts = xml.getElementsByTagNameNS(DRAWING, "t");
            for (int i = 0; i < texts.getLength(); i++) {
                assertThat(texts.item(i).getTextContent()).as(path).doesNotContain("\r", "\n");
            }
        }
        try (var ppt = new XMLSlideShow(new ByteArrayInputStream(bytes))) {
            assertThat(ppt.getSlides()).hasSize(slides);
            var count = parts.get("docProps/app.xml").getElementsByTagNameNS("*", "Slides");
            assertThat(count.getLength()).isOne();
            assertThat(count.item(0).getTextContent()).isEqualTo(String.valueOf(ppt.getSlides().size()));
        }
    }

    private static void assertValidDocxPackage(byte[] bytes) throws Exception {
        var parts = assertValidPackage(bytes);
        assertSchema("word/document.xml", DocumentDocument.Factory.parse(parts.get("word/document.xml")));
    }

    private static void assertSchema(String path, XmlObject xml) {
        List<XmlError> errors = new ArrayList<>();
        boolean valid = xml.validate(new XmlOptions().setErrorListener(errors));
        assertThat(errors).as(path).isEmpty();
        assertThat(valid).as(path).isTrue();
    }

    private static Map<String, Document> assertValidPackage(byte[] bytes) throws Exception {
        var factory = DocumentBuilderFactory.newNSInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var builder = factory.newDocumentBuilder();
        Set<String> names = new HashSet<>();
        Map<String, Document> parts = new HashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                assertThat(names.add(name)).as("Unique ZIP entry %s", name).isTrue();
                if (name.endsWith(".xml") || name.endsWith(".rels")) {
                    parts.put(name, builder.parse(new ByteArrayInputStream(zip.readAllBytes()), name));
                }
            }
        }
        String manifest = "[Content_Types].xml";
        assertThat(parts).containsKeys(manifest, "_rels/.rels");
        var types = parts.get(manifest);
        Set<String> overrides = new HashSet<>();
        var entries = types.getElementsByTagNameNS("*", "Override");
        for (int i = 0; i < entries.getLength(); i++) {
            String name = ((Element) entries.item(i)).getAttribute("PartName").substring(1);
            assertThat(names).contains(name);
            overrides.add(name);
        }
        Set<String> extensions = new HashSet<>();
        var defaults = types.getElementsByTagNameNS("*", "Default");
        for (int i = 0; i < defaults.getLength(); i++) {
            extensions.add(((Element) defaults.item(i)).getAttribute("Extension"));
        }
        for (String name : names) {
            if (!name.equals(manifest) && !overrides.contains(name)) {
                assertThat(extensions).as("Content type for %s", name).contains(name.substring(name.lastIndexOf('.') + 1));
            }
            if (!name.endsWith(".rels")) {
                continue;
            }
            // Relationship targets are relative to the source part, one level above _rels.
            URI base = URI.create("/" + name.substring(0, name.lastIndexOf("_rels/")));
            var links = parts.get(name).getElementsByTagNameNS("*", "Relationship");
            for (int i = 0; i < links.getLength(); i++) {
                Element link = (Element) links.item(i);
                if (!"External".equals(link.getAttribute("TargetMode"))) {
                    String target = base.resolve(link.getAttribute("Target")).getPath();
                    assertThat(names).as("Relationship from %s", name).contains(target.substring(1));
                }
            }
        }
        return parts;
    }

    @Test
    void chinesePoetryLessonPreservesFiveByThreeTableAndLineBreaks() throws Exception {
        String markdown = """
                床前明月光，
                疑是地上霜。

                > 体会思乡之情

                | 诗句 | 意象 | 动作 |
                | --- | --- | --- |
                | 床前明月光 | 月光 | 看 |
                | 疑是地上霜 | 霜 | 疑 |
                | 举头望明月 | 明月 | 举头 |
                | 低头思故乡 | 故乡 | 低头 |
                """;
        assertLessonTables(markdown, List.of(
                List.of("诗句", "意象", "动作"),
                List.of("床前明月光", "月光", "看"),
                List.of("疑是地上霜", "霜", "疑"),
                List.of("举头望明月", "明月", "举头"),
                List.of("低头思故乡", "故乡", "低头")), List.of(4),
                "床前明月光，", "疑是地上霜。", "体会思乡之情");
    }

    @Test
    void paginatedTablePreservesRaggedRowsAndRemovesIllegalControls() throws Exception {
        StringBuilder markdown = new StringBuilder("| 序号 | 内容 | 示例 |\n| --- | --- | --- |\n");
        List<List<String>> expected = new ArrayList<>();
        expected.add(List.of("序号", "内容", "示例"));
        for (int i = 1; i <= 10; i++) {
            markdown.append("| ").append(i).append("| **重\0\uFFFE点** *斜\7\uD800体* 🌙 |");
            if (i != 8) {
                markdown.append(i == 9 ? " |" : " `x\013y` |");
            }
            markdown.append("\n");
            expected.add(List.of(String.valueOf(i), "重点 斜体 🌙", i == 8 || i == 9 ? "" : "xy"));
        }
        assertLessonTables(markdown.toString(), expected, List.of(8, 2));
    }

    private void assertLessonTables(String markdown, List<List<String>> expected, List<Integer> pageSizes,
                                    String... prose) throws Exception {
        var lesson = new LessonSnapshotDTO("ver-1", "proj-1", "lesson-1", 1, null, "古诗赏析",
                List.of("举头望明月\r\n低头思故乡\r静夜思"),
                List.of(new LessonBlockDTO("blk_1", BlockType.KNOWLEDGE, "诗句分析", markdown, null, List.of()),
                        new LessonBlockDTO("blk_2", BlockType.EXERCISE, "自测", "请选择", null, List.of(), null, null,
                                new ExercisePayloadDTO("诗人思念什么？", List.of(new ExerciseOptionDTO("A", "家乡"),
                                        new ExerciseOptionDTO("B", "朋友")), "A", "末句点明故乡。", null), List.of())),
                "/preview", "v1", Instant.now(), List.of(new TermGlossDTO("意象", "寄托情感的事物", "月亮")), List.of());
        byte[] docx = OfficeRenderer.render(lesson, ExportFormat.DOCX);
        assertValidDocxPackage(docx);
        try (var doc = new XWPFDocument(new ByteArrayInputStream(docx))) {
            assertThat(doc.getTables()).hasSize(1);
            var table = doc.getTables().getFirst();
            assertThat(table.getCTTbl().getTblGrid().sizeOfGridColArray()).isEqualTo(3);
            assertThat(table.getRows().stream().map(row -> row.getTableCells().stream()
                    .map(cell -> cell.getText()).toList()).toList()).isEqualTo(expected);
            String text = String.join("\n", doc.getParagraphs().stream().map(XWPFParagraph::getText).toList());
            assertThat(text).contains("末句点明故乡。", "寄托情感的事物",
                    "举头望明月\n低头思故乡\n静夜思").doesNotContain("\r");
            for (String fragment : prose) {
                assertThat(text).contains(fragment);
            }
        }
        byte[] pptx = OfficeRenderer.render(lesson, ExportFormat.PPTX);
        try (var ppt = new XMLSlideShow(new ByteArrayInputStream(pptx))) {
            int page = 0;
            int nextRow = 1;
            StringBuilder text = new StringBuilder();
            for (var slide : ppt.getSlides()) {
                for (var shape : slide.getShapes()) {
                    if (shape instanceof XSLFTable table) {
                        assertThat(table.getRows()).hasSize(pageSizes.get(page++) + 1);
                        for (int i = 0; i < table.getRows().size(); i++) {
                            assertThat(table.getRows().get(i).getCells().stream().map(cell -> cell.getText()).toList())
                                    .isEqualTo(expected.get(i == 0 ? 0 : nextRow++));
                        }
                    } else if (shape instanceof XSLFTextShape box) {
                        text.append(box.getText()).append('\n');
                    }
                }
            }
            assertThat(page).isEqualTo(pageSizes.size());
            assertThat(nextRow).isEqualTo(expected.size());
            assertThat(text.toString()).contains("\n解析：", "末句点明故乡。", "寄托情感的事物",
                    "举头望明月\n低头思故乡\n静夜思");
            for (String fragment : prose) {
                assertThat(text.toString()).contains(fragment);
            }
        }
        assertValidPptxPackage(pptx);
    }

    private LessonSnapshotDTO sampleCodingLesson() {
        String markdown = """
                ## 课堂导入
                采用 **闭区间** 处理 *单调递增* 序列，循环条件写作 `left <= right`。

                > 本课通过可运行代码验证循环边界，并对比函数 $y = ax^2 + bx + c$ 的单调性。

                - 核心要点一：区间非空
                - 核心要点二：未找到返回 `-1`

                | 区间约定 | 循环条件 |
                | --- | --- |
                | 闭区间 [left, right] | `left <= right` |
                """;
        String py = """
                def binary_search(nums, target):
                    left, right = 0, len(nums) - 1
                    val = 2 ** 3
                    while left <= right:
                        mid = (left + right) // 2
                        if nums[mid] == target:
                            return mid
                        left = mid + 1
                    return -1

                if __name__ == "__main__":
                    print(binary_search([1, 3, 5], 3))
                """;
        return new LessonSnapshotDTO(
                "ver-1", "proj-1", "lesson-1", 1, null,
                "二分查找：循环边界与返回值",
                List.of("掌握 **闭区间** 循环条件", "理解未找到返回 `-1`"),
                List.of(
                        new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "课堂导入", markdown, null, List.of()),
                        new LessonBlockDTO("blk_code_01", BlockType.CODE, "断点实验", "观察 `left` 和 `right` 变化。",
                                new CodePayloadDTO("python", py, List.of(5), List.of(), "python3 binary_search.py"),
                                List.of()),
                        new LessonBlockDTO("blk_ex_01", BlockType.EXERCISE, "随堂自测", "判断循环条件差异。",
                                null, List.of(), null, null,
                                new ExercisePayloadDTO("若将循环条件误写为 `while left < right`，会发生什么？",
                                        List.of(new ExerciseOptionDTO("A", "漏查最后一个元素"), new ExerciseOptionDTO("B", "无影响")),
                                        "A", "当 `left == right` 时循环提前结束。", null),
                                List.of())
                ),
                "/api/versions/ver-1/preview", "v1", Instant.now(),
                List.of(new TermGlossDTO("闭区间", "包含 `left` 和 `right` 两端点的搜索范围", "两头都算在内")),
                List.of()
        );
    }

    @Test
    void p206_multilineTitleAndMixedCjkAsciiNeverOverflowCoverOrClipFooter() throws Exception {
        String elevenLineTitle = "甲\n".repeat(10) + "甲";
        String mixedMultilineTitle = "Line1_Python_数学建模\nLine2_斜率与截距\r\nLine3_Mixed混合标题ABC123\n"
                + "Line4_第四行\nLine5_第五行结尾TailMarker";

        for (String title : List.of(elevenLineTitle, mixedMultilineTitle)) {
            LessonSnapshotDTO snapshot = new LessonSnapshotDTO(
                    "ver-ml", "proj-ml", "les-ml", 1, null,
                    title,
                    List.of("目标一：掌握基础概念", "目标二：完成课堂练习"),
                    List.of(new LessonBlockDTO("b1", BlockType.INTRO, "第一行标题\n第二行标题", "导入内容 $x+1$。", null, List.of())),
                    "/preview", "v1", Instant.now(), List.of(), List.of(), 45, "初二\n一班"
            );

            byte[] pptx = OfficeRenderer.render(snapshot, ExportFormat.PPTX);
            assertValidPptxPackage(pptx);
            try (var deck = new XMLSlideShow(new ByteArrayInputStream(pptx))) {
                double pageHeight = deck.getPageSize().getHeight();
                assertThat(deck.getSlides().size()).isGreaterThanOrEqualTo(3);

                StringBuilder allText = new StringBuilder();
                for (int i = 0; i < deck.getSlides().size(); i++) {
                    XSLFSlide slide = deck.getSlides().get(i);
                    for (XSLFShape shape : slide.getShapes()) {
                        if (shape instanceof XSLFTextShape box) {
                            allText.append(box.getText()).append('\n');
                            // 任何文本框底部均不得超出幻灯片画布高度
                            assertThat(box.getAnchor().getMaxY())
                                    .as("slide %d shape text=%s", i + 1, box.getText())
                                    .isLessThanOrEqualTo(pageHeight);
                            // 封面标题框不得侵占页脚（y=504）
                            if (i == 0 && box.getAnchor().getY() < 100) {
                                assertThat(box.getAnchor().getMaxY())
                                        .as("cover title box must not overlap footer")
                                        .isLessThanOrEqualTo(500.0);
                            }
                            // 页脚与页眉必须严格单行（不得含换行符）
                            if (box.getAnchor().getY() >= 500 || (i > 0 && box.getAnchor().getY() <= 30)) {
                                assertThat(box.getText()).doesNotContain("\n").doesNotContain("\r");
                            }
                        }
                    }
                }
                if (title.contains("TailMarker")) {
                    assertThat(allText.toString()).contains("TailMarker");
                }
            }
        }
    }
}
