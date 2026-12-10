package com.teacherai.block2.parser;

/**
 * 解析产出的最小证据单元：一段原文 + 它在原件中的精确定位。
 *
 * @param text         原文内容（已做空白归一化）
 * @param sourceLocator 证据锚点，如 “第 12 页”“02:15-03:00”“第 38 段”“表格 2”
 * @param sectionTitle 该段所属章节标题（PDF 书签 / PPT 幻灯片标题 / DOCX 标题样式），可为 null
 */
public record ParsedSegment(String text, String sourceLocator, String sectionTitle) {

    public boolean isBlank() {
        return text == null || text.isBlank();
    }
}
