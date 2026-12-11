package com.teacherai.block2.parser;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * PDF 解析器（Apache PDFBox 3.x）：<b>逐页</b>抽取正文，证据锚点精确到 “第 X 页”。
 *
 * <p>为什么必须逐页？RAG 要抑制大模型幻觉，区块 3 生成讲义时需要能标注
 * “本结论来自《xxx.pdf》第 12 页”，一次性抽取整篇文本就丢掉了页码锚点。</p>
 *
 * <p>PDFBox 3 的 API 变更要点：{@code PDDocument.load(File)} 已被移除，统一改为
 * {@link Loader#loadPDF(java.io.File)}；{@link PDDocument} 实现 {@link AutoCloseable}，
 * 必须 try-with-resources 关闭，否则 Windows 上会锁住文件句柄导致原件删不掉。</p>
 */
@Component
public class PdfMaterialParser implements MaterialParser {

    private static final Logger log = LoggerFactory.getLogger(PdfMaterialParser.class);

    private static final Set<String> EXTENSIONS = Set.of("pdf");

    @Override
    public Set<String> supportedExtensions() {
        return EXTENSIONS;
    }

    @Override
    public ParsedDocument parse(Path file, String extension) {
        List<ParsedSegment> segments = new ArrayList<>();
        String title = null;
        try (PDDocument document = Loader.loadPDF(file.toFile())) {
            if (document.isEncrypted()) {
                throw new MaterialParseException("PDF 已加密，无法解析正文");
            }
            PDDocumentInformation info = document.getDocumentInformation();
            if (info != null) {
                title = TextNormalizer.truncate(info.getTitle(), 255);
            }
            int pageCount = document.getNumberOfPages();
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            // PDFBox 页码从 1 开始；锚点统一格式化为 "P.{页码}"，由 SourceLocator 集中管理
            for (int page = 1; page <= pageCount; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String raw;
                try {
                    raw = stripper.getText(document);
                } catch (Exception pageError) {
                    // 单页失败不影响整篇：记录告警后跳过该页（解析容错要求）
                    log.warn("PDF 第 {} 页抽取失败，已跳过: {}", page, pageError.getMessage());
                    continue;
                }
                String text = TextNormalizer.normalize(raw);
                if (!text.isEmpty()) {
                    segments.add(new ParsedSegment(text, SourceLocator.page(page), null));
                }
            }
        } catch (MaterialParseException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new MaterialParseException("PDF 解析失败: " + ex.getMessage(), ex);
        }
        if (segments.isEmpty()) {
            throw new MaterialParseException("PDF 未抽取到任何文字（可能是纯图片扫描件，请先用 OCR 处理）");
        }
        return new ParsedDocument(title, "pdf", segments);
    }
}
