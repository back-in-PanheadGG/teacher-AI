package com.teacherai.block4.render;

import com.teacherai.contract.common.LatexMathParser;
import com.teacherai.contract.common.SpeechTextNormalizer;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MathAndOfficeRegressionTest {

    @Test
    void nestedLatexMathSemanticsStayAccurateAcrossHtmlUnicodeAndSpeech() {
        // 1. \frac{1}{\sqrt{2}}
        assertThat(MathFormatHelper.toReadableUnicodeMath("\\frac{1}{\\sqrt{2}}")).isEqualTo("1/√2");
        assertThat(MathFormatHelper.renderHtmlMath("\\frac{1}{\\sqrt{2}}", false))
                .contains("math-frac").contains("math-num\">1</span>")
                .contains("math-radicand\">2</span>")
                .doesNotContain("frac1");
        assertThat(SpeechTextNormalizer.mathToChinese("\\frac{1}{\\sqrt{2}}")).isEqualTo("根号2分之一");

        // 2. \frac{\sqrt{x+1}}{x^2+1}
        assertThat(MathFormatHelper.toReadableUnicodeMath("\\frac{\\sqrt{x+1}}{x^2+1}")).isEqualTo("(√(x+1))/(x²+1)");
        assertThat(SpeechTextNormalizer.mathToChinese("\\frac{\\sqrt{x+1}}{x^2+1}")).contains("x的平方加1分之根号下x加1");

        // 3. \sqrt{\frac{1}{2}}
        assertThat(MathFormatHelper.toReadableUnicodeMath("\\sqrt{\\frac{1}{2}}")).isEqualTo("√(1/2)");
        assertThat(SpeechTextNormalizer.mathToChinese("\\sqrt{\\frac{1}{2}}")).isEqualTo("根号下二分之一");

        // 4. Arrows & operators (must NOT break \rightarrow into arrow or != into !等于)
        assertThat(MathFormatHelper.toReadableUnicodeMath("x\\rightarrow y")).isEqualTo("x → y");
        assertThat(MathFormatHelper.toReadableUnicodeMath("x\\Rightarrow y")).isEqualTo("x ⇒ y");
        assertThat(SpeechTextNormalizer.mathToChinese("x\\rightarrow y")).isEqualTo("x推出y");
        assertThat(SpeechTextNormalizer.mathToChinese("x\\Rightarrow y")).isEqualTo("x推出y");
        assertThat(SpeechTextNormalizer.mathToChinese("x!=y")).isEqualTo("x不等于y");
        assertThat(SpeechTextNormalizer.mathToChinese("x<=y")).isEqualTo("x小于等于y");
        assertThat(SpeechTextNormalizer.mathToChinese("x>=y")).isEqualTo("x大于等于y");
        assertThat(MathFormatHelper.toReadableUnicodeMath("x!=y")).isEqualTo("x ≠ y");

        // 5. Greek letters, powers, subscripts, parentheses, negatives, percent, abs, sum
        assertThat(MathFormatHelper.toReadableUnicodeMath("\\alpha+\\beta")).isEqualTo("α+β");
        assertThat(SpeechTextNormalizer.mathToChinese("\\alpha+\\beta")).isEqualTo("阿尔法加贝塔");
        assertThat(SpeechTextNormalizer.mathToChinese("\\pi r^2")).isEqualTo("派r的平方");
        assertThat(SpeechTextNormalizer.mathToChinese("x^{2}+y^{2}=z^{2}")).isEqualTo("x的平方加y的平方等于z的平方");
        assertThat(SpeechTextNormalizer.mathToChinese("x_{i+1}")).isEqualTo("x下标i加1");
        assertThat(SpeechTextNormalizer.mathToChinese("\\left(\\frac{1}{2}\\right)^2")).contains("二分之一的平方");
        assertThat(SpeechTextNormalizer.mathToChinese("-5")).isEqualTo("负5");
        assertThat(SpeechTextNormalizer.mathToChinese("50\\%")).isEqualTo("百分之50");
        assertThat(SpeechTextNormalizer.mathToChinese("|x|")).isEqualTo("x的绝对值");
        assertThat(SpeechTextNormalizer.mathToChinese("\\sum_{i=1}^{n} i")).isEqualTo("从i等于1到n求和i");

        // 6. Code / dates / paths are protected from math conversion
        String prose = SpeechTextNormalizer.toSpokenChinese("检查 `x!=y` 和 $x!=y$，日期 2026/12/25，路径 src/main/java。");
        assertThat(prose).contains("x!=y").contains("x不等于y").contains("2026/12/25").contains("src/main/java");
        assertThat(LatexMathParser.toReadableUnicode("\\frac{a}{b}+\\frac{c}{d}")).isEqualTo("a/b+c/d");
    }

    @Test
    void htmlMarkdownRendererPreservesTableColumnsWithAbsAndNeverCorruptsLinkHref() {
        MarkdownRenderer renderer = new MarkdownRenderer();
        String md = """
                | 表达式 | 说明 |
                | --- | --- |
                | $|x|$ | 绝对值 |

                [查看参考 $\\frac{1}{2}$](https://example.org/$x$)
                门票从 $10 到 $20。
                """;
        String html = renderer.render(md);
        assertThat(html).contains("href=\"https://example.org/$x$\"");
        assertThat(html).doesNotContain("href=\"https://example.org/<span");
        assertThat(html.split("<td>", -1).length - 1).isEqualTo(2);
        assertThat(html).contains("$10 到 $20");
    }

    @Test
    void pptxAndDocxHandleOversizedTableCellsLongCoverAndLongCodeWithoutCorruption() throws Exception {
        String longCell = "超长单元格教学解析：异分母分数加减法需要先找最小公倍数通分，例如 $\\frac{1}{\\sqrt{2}}$ 与 $\\frac{\\sqrt{x+1}}{x^2+1}$。".repeat(25);
        String longTable = """
                | 知识点与超长表头说明列一 | 详细推导步骤与常见错因分析（含中英文混排 Mixed Content & Symbols <>&） |
                | --- | --- |
                | $|x|$ 绝对值与通分 | %s |
                | 第二行对比 | $x\\rightarrow y$ 且 $x!=y$ |
                """.formatted(longCell);

        StringBuilder longCode = new StringBuilder();
        for (int i = 1; i <= 35; i++) {
            longCode.append("def step_").append(i).append("(arr):  # 保留缩进与符号 < > & \" '\n");
            longCode.append("    return [v * 2 for v in arr if v != ").append(i).append("]\n");
        }

        List<String> manyObjectives = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            manyObjectives.add("学习目标 " + i + "：掌握关键概念并能独立完成 $\\frac{1}{" + (i + 1) + "}$ 推导与验证。");
        }

        LessonSnapshotDTO snapshot = new LessonSnapshotDTO(
                "ver-office-1", "proj-office-1", "les-office-1", 1, null,
                "这是一个非常长的示范课程标题：涵盖异分母分数加减法、绝对值表格、嵌套公式与长代码分页验证（完整版）",
                manyObjectives,
                List.of(
                        new LessonBlockDTO("b1", BlockType.INTRO, "表格与超长单格", longTable, null, List.of()),
                        new LessonBlockDTO("b2", BlockType.CODE, "长代码演示", "代码示例说明",
                                new CodePayloadDTO("python", longCode.toString(), List.of(1), List.of(), "python main.py"), List.of()),
                        new LessonBlockDTO("b3", BlockType.SUMMARY, "课堂总结", "总结 $\\alpha+\\beta$。", null, List.of())
                ),
                "/api/versions/ver-office-1/preview", "test", Instant.now(),
                List.of(), List.of(), 45, "五年级与高一混合测试班"
        );

        // 1. PPTX opens cleanly, splits oversized row across continuation rows/slides, repeats headers
        byte[] pptxBytes = com.teacherai.block4.service.OfficeExportTestBridge.render(snapshot, ExportFormat.PPTX);
        try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(pptxBytes))) {
            assertThat(ppt.getSlides().size()).isGreaterThanOrEqualTo(6);
            int tableSlideCount = 0;
            StringBuilder allTableText = new StringBuilder();
            for (XSLFSlide slide : ppt.getSlides()) {
                for (var shape : slide.getShapes()) {
                    if (shape instanceof XSLFTable table) {
                        tableSlideCount++;
                        assertThat(table.getNumberOfColumns()).isEqualTo(2);
                        // Every table slide stays within slide bounds (top=96 + height <= 500)
                        assertThat(table.getAnchor().getY() + table.getAnchor().getHeight()).isLessThanOrEqualTo(500.0);
                        for (var row : table.getRows()) {
                            for (var cell : row.getCells()) {
                                allTableText.append(cell.getText()).append('\n');
                            }
                        }
                    }
                }
            }
            assertThat(tableSlideCount).isGreaterThanOrEqualTo(2);
            assertThat(allTableText.toString()).contains("1/√2").contains("x → y").contains("x ≠ y");
        }

        // 2. DOCX opens cleanly and keeps full code & math content
        byte[] docxBytes = com.teacherai.block4.service.OfficeExportTestBridge.render(snapshot, ExportFormat.DOCX);
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(docxBytes))) {
            StringBuilder fullText = new StringBuilder();
            doc.getParagraphs().forEach(p -> fullText.append(p.getText()).append('\n'));
            doc.getTables().forEach(t -> t.getRows().forEach(r -> r.getTableCells().forEach(c -> fullText.append(c.getText()).append('\n'))));
            assertThat(fullText.toString())
                    .contains("1/√2")
                    .contains("def step_35(arr):")
                    .contains("return [v * 2 for v in arr if v != 35]");
        }
    }

    @Test
    void pptxOversizedTitleAndOversizedFirstObjectivePaginateWithoutOverlapOrTruncation() throws Exception {
        String hugeTitle = "超长中英文混排课程标题演示：Primary & Middle School Linear Function y = kx + b 图像斜率与截距变化可视化探究、"
                + "生活案例建模、随堂互动练习、误差分析与综合复习完整教案（含特殊符号 <>&\"' 与尾段标记 END_OF_HUGE_TITLE_2026）"
                + "——附加扩展主题说明：继续补充完整背景与跨学科应用场景，验证超过封面四行预算后自动续页且绝不截断 TAIL_MARKER_TITLE_OK。";
        String hugeFirstObjective = "第一条超长学习目标：学生能够深入理解一次函数 $y = kx + b$ 中斜率 $k$ 与截距 $b$ 的几何意义，"
                + "结合生活行程、水费阶梯计价和温度换算等多个真实场景完成函数表达式建模与图像绘制，并能准确分析 $\\frac{1}{\\sqrt{2}}$ 等无理系数情形。"
                .repeat(8) + " FIRST_OBJ_END_MARKER_OK";
        String secondObjective = "第二条学习目标：能独立完成课堂练习并总结规律 SECOND_OBJ_MARKER_OK。";

        LessonSnapshotDTO snapshot = new LessonSnapshotDTO(
                "ver-cover-overflow", "proj-cover-1", "les-cover-1", 2, null,
                hugeTitle,
                List.of(hugeFirstObjective, secondObjective),
                List.of(
                        new LessonBlockDTO("b1", BlockType.INTRO, "导入", "复习平面直角坐标系。", null, List.of()),
                        new LessonBlockDTO("b2", BlockType.SUMMARY, "总结", "总结 $y=kx+b$ 性质。", null, List.of())
                ),
                "/api/versions/ver-cover-overflow/preview", "cover-overflow-test", Instant.now(),
                List.of(), List.of(), 45, "初中二年级全体学生与分层拓展小组"
        );

        byte[] pptxBytes = com.teacherai.block4.service.OfficeExportTestBridge.render(snapshot, ExportFormat.PPTX);
        try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(pptxBytes))) {
            // Cover + title continuation + objective continuation + content slides
            assertThat(ppt.getSlides().size()).isGreaterThanOrEqualTo(5);

            // Check cover slide shape bounds: NO shape overlaps and NO shape exceeds slide bottom (540pt)
            XSLFSlide cover = ppt.getSlides().getFirst();
            List<java.awt.geom.Rectangle2D> textBoxes = new ArrayList<>();
            for (var shape : cover.getShapes()) {
                if (shape instanceof org.apache.poi.xslf.usermodel.XSLFTextBox box) {
                    var rect = box.getAnchor();
                    assertThat(rect.getY() + rect.getHeight())
                            .as("Cover shape must stay within slide height 540pt")
                            .isLessThanOrEqualTo(535.0);
                    // Exclude footer box (y >= 500) from body overlap check
                    if (rect.getY() < 495.0) {
                        textBoxes.add(rect);
                    }
                }
            }
            textBoxes.sort(java.util.Comparator.comparingDouble(java.awt.geom.Rectangle2D::getY));
            for (int i = 1; i < textBoxes.size(); i++) {
                var prev = textBoxes.get(i - 1);
                var curr = textBoxes.get(i);
                assertThat(prev.getY() + prev.getHeight())
                        .as("Cover text boxes must not overlap vertically")
                        .isLessThanOrEqualTo(curr.getY());
            }

            // Cover first objective must NOT have stuffed the entire 8x repeated string onto slide 1
            StringBuilder coverText = new StringBuilder();
            for (var shape : cover.getShapes()) {
                if (shape instanceof org.apache.poi.xslf.usermodel.XSLFTextShape ts) {
                    coverText.append(ts.getText()).append('\n');
                }
            }
            assertThat(coverText.toString()).doesNotContain("FIRST_OBJ_END_MARKER_OK");

            // Full PPTX across all slides preserves 100% of title and objective tail markers without truncation
            StringBuilder allText = new StringBuilder();
            for (XSLFSlide s : ppt.getSlides()) {
                for (var shape : s.getShapes()) {
                    if (shape instanceof org.apache.poi.xslf.usermodel.XSLFTextShape ts) {
                        allText.append(ts.getText()).append('\n');
                    }
                }
            }
            assertThat(allText.toString())
                    .contains("END_OF_HUGE_TITLE_2026")
                    .contains("TAIL_MARKER_TITLE_OK")
                    .contains("FIRST_OBJ_END_MARKER_OK")
                    .contains("SECOND_OBJ_MARKER_OK")
                    .contains("1/√2");
        }

        // DOCX also opens cleanly and preserves full oversized title & objectives
        byte[] docxBytes = com.teacherai.block4.service.OfficeExportTestBridge.render(snapshot, ExportFormat.DOCX);
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(docxBytes))) {
            StringBuilder docxText = new StringBuilder();
            doc.getParagraphs().forEach(p -> docxText.append(p.getText()).append('\n'));
            assertThat(docxText.toString())
                    .contains("TAIL_MARKER_TITLE_OK")
                    .contains("FIRST_OBJ_END_MARKER_OK")
                    .contains("SECOND_OBJ_MARKER_OK");
        }
    }
}
