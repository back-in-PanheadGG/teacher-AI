package com.teacherai.block2.service;

/**
 * 切片草稿：滑动窗口切出来的“待向量化文本块”，此时还没有 chunkId 与向量。
 *
 * @param content       切片正文
 * @param sourceLocator 证据锚点（页码 / 时间段 / 行号区间），原样继承自解析段落
 * @param sectionTitle  所属章节标题
 * @param charCount     切片字符数（同时作为 token_count 的估算基准入库）
 */
public record ChunkDraft(String content, String sourceLocator, String sectionTitle, int charCount) {
}
