package com.teacherai.block2.parser;

import com.teacherai.block2.support.TestMaterialFactory;
import com.teacherai.contract.model.FrameSummaryDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.TranscriptResultDTO;
import com.teacherai.contract.model.TranscriptSegmentDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 多格式解析器单元测试：验证“策略分流 + 定位锚点 + 容错”三件事。
 */
class MaterialParserTest {

    @TempDir
    Path tempDir;

    @Test
    void markdownSectionsKeepTheirOwnTitleAndLineRange() throws IOException {
        Path file = Files.writeString(tempDir.resolve("lesson.md"), "# 章节\n导言\n## 边界\n正文\n## 复杂度\n结论");
        var sections = new TextMaterialParser().parse(file, "md").segments();
        assertThat(sections).extracting(ParsedSegment::sectionTitle).containsExactly("章节", "边界", "复杂度");
        assertThat(sections.get(1).sourceLocator()).isEqualTo(SourceLocator.lines(3, 4));
    }

    @Test
    void singleTextBoxUsesFirstLineAsHeadingAndRetainsTheBodyOnce() throws IOException {
        Path file = tempDir.resolve("single.pptx");
        try (var deck = new org.apache.poi.xslf.usermodel.XMLSlideShow();
             var out = Files.newOutputStream(file)) {
            deck.createSlide().createTextBox().setText("章节标题\n正文内容");
            deck.write(out);
        }
        var page = new PptxMaterialParser().parse(file, "pptx").segments().getFirst();
        assertThat(page.sectionTitle()).isEqualTo("章节标题");
        assertThat(page.text()).containsOnlyOnce("章节标题").containsOnlyOnce("正文内容");
    }

    private Path writeFile(String fileName, byte[] content) throws IOException {
        Path file = tempDir.resolve(fileName);
        Files.write(file, content);
        return file;
    }

    @Test
    @DisplayName("PDF 解析：逐页抽取，证据锚点统一为 P.{页码}")
    void parsesPdfPageByPage() throws Exception {
        Path file = writeFile("course.pdf", TestMaterialFactory.pdfThreePages());

        ParsedDocument document = new PdfMaterialParser().parse(file, "pdf");

        assertThat(document.segments()).hasSize(3);
        assertThat(document.segments().get(0).sourceLocator()).isEqualTo("P.1");
        assertThat(document.segments().get(1).sourceLocator()).isEqualTo("P.2");
        assertThat(document.segments().get(2).sourceLocator()).isEqualTo("P.3");
        assertThat(document.totalChars()).isGreaterThan(30);
        if (TestMaterialFactory.cjkFontAvailable()) {
            assertThat(document.segments().get(1).text()).contains("插入");
        } else {
            assertThat(document.segments().get(1).text()).contains("insert");
        }
    }

    @Test
    @DisplayName("PPTX 解析：按幻灯片编号抽取标题、正文与备注")
    void parsesPptxSlideBySlide() throws Exception {
        Path file = writeFile("course.pptx", TestMaterialFactory.pptxTwoSlides());

        ParsedDocument document = new PptxMaterialParser().parse(file, "pptx");

        assertThat(document.segments()).hasSize(2);
        assertThat(document.segments().get(0).sourceLocator()).isEqualTo("Slide 1");
        assertThat(document.segments().get(0).text()).contains("单链表基础");
        assertThat(document.segments().get(1).text()).contains("插入与删除");
        assertThat(document.segments().get(1).text())
                .as("PPT 备注里的讲解要点也必须被抽取（教师常把讲解思路写在备注里）")
                .contains("讲解要点");
        assertThat(document.segments().get(1).sectionTitle()).contains("第 2 章");
    }

    @Test
    @DisplayName("DOCX 解析：识别标题层级形成章节标题，表格单独成段")
    void parsesDocxParagraphAndTable() throws Exception {
        Path file = writeFile("guide.docx", TestMaterialFactory.docxWithHeadingAndTable());

        ParsedDocument document = new DocxMaterialParser().parse(file, "docx");

        assertThat(document.title()).contains("第 1 章 单链表基础");
        assertThat(document.segments()).isNotEmpty();
        assertThat(document.segments()).allSatisfy(segment ->
                assertThat(segment.sourceLocator()).isNotBlank());
        assertThat(document.segments().stream().anyMatch(s -> s.sourceLocator().startsWith("Tbl.")))
                .as("DOCX 表格应被解析为独立证据段落")
                .isTrue();
        assertThat(document.segments().stream()
                .filter(s -> s.sourceLocator().startsWith("¶"))
                .allMatch(s -> s.sectionTitle() != null && s.sectionTitle().contains("第 1 章")))
                .as("标题样式之后的正文应继承所属章节标题")
                .isTrue();
    }

    @Test
    @DisplayName("文本解析：以行号区间作为证据锚点")
    void parsesPlainTextWithLineRange() throws Exception {
        Path file = writeFile("lab.txt", TestMaterialFactory.plainTextTwoHundredLines());

        ParsedDocument document = new TextMaterialParser().parse(file, "txt");

        assertThat(document.segments()).hasSizeGreaterThan(1);
        assertThat(document.segments().get(0).sourceLocator()).isEqualTo("L.1-60");
        assertThat(document.segments().get(0).text()).contains("实验指导");
    }

    @Test
    @DisplayName("损坏文件：抛出带清晰原因的解析异常，而不是把异常抛给线程池")
    void corruptPdfFailsWithClearMessage() throws Exception {
        Path file = writeFile("broken.pdf", TestMaterialFactory.corruptPdf());

        assertThatThrownBy(() -> new PdfMaterialParser().parse(file, "pdf"))
                .isInstanceOf(MaterialParseException.class)
                .hasMessageContaining("PDF 解析失败");
    }

    @Test
    @DisplayName("视频解析：转写与关键帧都转成带时间段定位的证据段落")
    void parsesMediaWithTimeRangeLocator() throws Exception {
        Path file = writeFile("lecture.mp4", new byte[]{0x00, 0x01, 0x02});
        StubModelAdapterClient stub = new StubModelAdapterClient();
        MediaMaterialParser parser = new MediaMaterialParser(stub);

        ParsedDocument document = parser.parse(file, "mp4");

        assertThat(document.segments()).isNotEmpty();
        assertThat(document.segments().get(0).sourceLocator()).isEqualTo("00:00-00:06");
        assertThat(document.segments().get(0).text()).contains("单链表");
        assertThat(document.segments().stream().anyMatch(s -> "视频关键帧".equals(s.sectionTitle())))
                .as("视频的关键帧描述也要作为独立证据")
                .isTrue();
        assertThat(stub.keyframeCalls()).as("视频必须调用一次关键帧理解").isEqualTo(1);
    }

    @Test
    @DisplayName("纯音频解析：只做 ASR 转写，绝不触发关键帧理解")
    void audioFileNeverCallsKeyframeAnalysis() throws Exception {
        Path file = writeFile("lecture.mp3", new byte[]{0x00, 0x01, 0x02});
        StubModelAdapterClient stub = new StubModelAdapterClient();
        MediaMaterialParser parser = new MediaMaterialParser(stub);

        ParsedDocument document = parser.parse(file, "mp3");

        assertThat(document.segments()).isNotEmpty();
        assertThat(document.segments().get(0).sourceLocator()).isEqualTo("00:00-00:06");
        assertThat(stub.keyframeCalls())
                .as("音频没有画面，调用视觉模型只会浪费带宽并失败")
                .isZero();
        assertThat(document.segments())
                .as("音频不得混入“视频关键帧”切片")
                .noneMatch(s -> s.sourceLocator().startsWith("关键帧 "))
                .noneMatch(s -> "视频关键帧".equals(s.sectionTitle()));
    }

    @Test
    @DisplayName("PPTX 每页标题只出现一次，不因遍历形状而重复拼接")
    void pptxTitleIsNotDuplicated() throws Exception {
        Path file = writeFile("course.pptx", TestMaterialFactory.pptxTwoSlides());

        ParsedDocument document = new PptxMaterialParser().parse(file, "pptx");

        String firstSlideText = document.segments().get(0).text();
        int occurrences = firstSlideText.split("第 1 章 单链表基础", -1).length - 1;
        assertThat(occurrences).as("标题重复会让切片开头的标题出现两次，污染关键词权重").isEqualTo(1);
    }

    @Test
    @DisplayName("超长章节标题在解析阶段就截断到 255，避免 MySQL 严格模式插入失败")
    void longHeadingIsTruncatedTo255() throws Exception {
        Path file = writeFile("long-heading.docx", TestMaterialFactory.docxWithLongHeading(320));

        ParsedDocument document = new DocxMaterialParser().parse(file, "docx");

        assertThat(document.segments()).isNotEmpty();
        assertThat(document.segments())
                .extracting(ParsedSegment::sectionTitle)
                .filteredOn(java.util.Objects::nonNull)
                .allSatisfy(title -> assertThat(title.length())
                        .as("kb_chunk.section_title 是 VARCHAR(255)")
                        .isLessThanOrEqualTo(255));
    }

    @Test
    @DisplayName("解析器注册表：按扩展名分流，未知格式抛 40002")
    void registryRoutesByExtension() {
        MaterialParserRegistry registry = new MaterialParserRegistry(List.of(
                new PdfMaterialParser(), new PptxMaterialParser(),
                new DocxMaterialParser(), new TextMaterialParser(),
                new MediaMaterialParser(new StubModelAdapterClient())));

        assertThat(registry.supports("PDF")).isTrue();
        assertThat(registry.require("pptx")).isInstanceOf(PptxMaterialParser.class);
        assertThat(registry.require("md")).isInstanceOf(TextMaterialParser.class);
        assertThat(registry.require("mp4")).isInstanceOf(MediaMaterialParser.class);
        assertThatThrownBy(() -> registry.require("exe"))
                .hasMessageContaining("不支持的文件格式");
    }

    @Test
    @DisplayName("锚点格式统一且简洁：P.{页} / Slide {页} / ¶{段} / Tbl.{表} / L.{行} / 时间戳")
    void locatorFormatIsConciseAndDistinguishable() throws Exception {
        // PDF：P.12
        ParsedDocument pdf = new PdfMaterialParser()
                .parse(writeFile("c.pdf", TestMaterialFactory.pdfThreePages()), "pdf");
        assertThat(pdf.segments()).allSatisfy(seg -> assertThat(seg.sourceLocator()).matches("P\\.\\d+"));

        // PPTX：Slide 5（与 PDF 的 P. 前缀区分开，前端能一眼看出是幻灯片还是页）
        ParsedDocument pptx = new PptxMaterialParser()
                .parse(writeFile("c.pptx", TestMaterialFactory.pptxTwoSlides()), "pptx");
        assertThat(pptx.segments()).allSatisfy(seg -> assertThat(seg.sourceLocator()).matches("Slide \\d+"));

        // DOCX：¶{段} 与 Tbl.{表}
        ParsedDocument docx = new DocxMaterialParser()
                .parse(writeFile("g.docx", TestMaterialFactory.docxWithHeadingAndTable()), "docx");
        assertThat(docx.segments()).allSatisfy(seg -> assertThat(seg.sourceLocator())
                .matches("¶\\d+(-\\d+)?|Tbl\\.\\d+"));

        // TXT：L.{行}
        ParsedDocument txt = new TextMaterialParser()
                .parse(writeFile("l.txt", TestMaterialFactory.plainTextTwoHundredLines()), "txt");
        assertThat(txt.segments()).allSatisfy(seg -> assertThat(seg.sourceLocator()).matches("L\\.\\d+(-\\d+)?"));

        // 音视频：mm:ss 或 mm:ss-mm:ss
        ParsedDocument mp4 = new MediaMaterialParser(new StubModelAdapterClient())
                .parse(writeFile("v.mp4", new byte[]{0x00, 0x01}), "mp4");
        assertThat(mp4.segments()).allSatisfy(seg -> assertThat(seg.sourceLocator())
                .matches("\\d{2}:\\d{2}(-\\d{2}:\\d{2})?"));

        // 所有锚点都必须能塞进 VARCHAR(64)，且不含中文长描述
        for (ParsedDocument document : List.of(pdf, pptx, docx, txt, mp4)) {
            for (ParsedSegment segment : document.segments()) {
                assertThat(segment.sourceLocator().length())
                        .as("kb_chunk.source_locator 是 VARCHAR(64)")
                        .isLessThanOrEqualTo(64);
                assertThat(segment.sourceLocator())
                        .as("锚点应是简洁的机器可读格式，不含“第 X 页”这类长描述")
                        .doesNotContain("第 ")
                        .doesNotContain("关键帧 ");
            }
        }
    }

    /**
     * 极简 ModelAdapterClient 桩：只实现区块 2 用到的 embed / transcribe / keyframes。
     */
    private static final class StubModelAdapterClient implements ModelAdapterClient {

        @Override
        public String chat(com.teacherai.contract.model.ChatRequest req) {
            return "";
        }

        @Override
        public <T> T generateStructured(com.teacherai.contract.model.StructuredPrompt req, Class<T> targetType) {
            return null;
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            return texts.stream().map(text -> new float[]{1.0f, 0.0f}).toList();
        }

        @Override
        public TranscriptResultDTO transcribeAudio(String localFilePath) {
            return new TranscriptResultDTO("单链表插入讲解", 6.0, "zh", List.of(
                    new TranscriptSegmentDTO(0.0, 6.0, "单链表由结点组成，插入时要先改 s.next。")
            ));
        }

        @Override
        public List<FrameSummaryDTO> analyzeKeyframes(String localMediaPath) {
            keyframeCalls++;   // 用于断言“音频不得触发关键帧理解”
            return List.of(new FrameSummaryDTO("00:00:15", "板书展示结点结构与 next 指针", "struct Node"));
        }

        private int keyframeCalls;

        int keyframeCalls() {
            return keyframeCalls;
        }
    }
}
