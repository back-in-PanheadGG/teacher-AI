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
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** B4（DOCX/PPTX 富文本 Markdown 渲染与排版）与无代码课程导出回归测试。 */
class OfficeRendererRegressionTest {

    @Test
    void docxRendersRichMarkdownWithoutRawSymbolsAndPreservesCodeVerbatim() throws Exception {
        LessonSnapshotDTO snapshot = sampleCodingLesson();
        byte[] docxBytes = OfficeRenderer.render(snapshot, ExportFormat.DOCX);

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
            assertThat(allProse).contains("$y = ax^2 + bx + c$");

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

        try (var doc = new XWPFDocument(new ByteArrayInputStream(OfficeRenderer.render(mathLesson, ExportFormat.DOCX)))) {
            String fullText = doc.getParagraphs().stream().map(XWPFParagraph::getText).reduce("", (a, b) -> a + "\n" + b);
            assertThat(fullText).contains("分蛋糕问题").contains("3/5 更大").doesNotContain("python").doesNotContain("代码变体").doesNotContain("断点");
        }
        try (var ppt = new XMLSlideShow(new ByteArrayInputStream(OfficeRenderer.render(mathLesson, ExportFormat.PPTX)))) {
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
}
