package com.teacherai.block2.parser;

import java.util.List;

/**
 * 一份资料的完整解析结果。
 *
 * @param title    文档标题（PDF 元数据 / PPT 首页标题 / DOCX 首个标题 / 文件名兜底），可为 null
 * @param fileType 实际使用的扩展名，便于排障
 * @param segments 按阅读顺序排列的定位段落
 */
public record ParsedDocument(String title, String fileType, List<ParsedSegment> segments) {

    public ParsedDocument {
        segments = segments == null ? List.of() : List.copyOf(segments);
    }

    public int totalChars() {
        int sum = 0;
        for (ParsedSegment segment : segments) {
            sum += segment.isBlank() ? 0 : segment.text().length();
        }
        return sum;
    }

    public boolean isEmpty() {
        return segments.stream().allMatch(ParsedSegment::isBlank);
    }
}
