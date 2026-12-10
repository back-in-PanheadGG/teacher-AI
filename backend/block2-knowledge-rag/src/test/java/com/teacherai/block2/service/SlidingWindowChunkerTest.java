package com.teacherai.block2.service;

import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.parser.ParsedDocument;
import com.teacherai.block2.parser.ParsedSegment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 滑动窗口切片器单元测试（纯 POJO，不起 Spring 上下文，毫秒级）。
 */
class SlidingWindowChunkerTest {

    private static final int MAX_CHARS = 420;
    private static final int OVERLAP = 60;
    private static final int MIN_CHARS = 80;

    private final SlidingWindowChunker chunker = new SlidingWindowChunker(properties());

    private static KnowledgeProperties properties() {
        KnowledgeProperties properties = new KnowledgeProperties();
        properties.setChunkMaxChars(MAX_CHARS);
        properties.setChunkOverlapChars(OVERLAP);
        properties.setChunkMinChars(MIN_CHARS);
        return properties;
    }

    @Test
    @DisplayName("短段落不切分：整段成为一个切片并原样保留证据锚点")
    void shortSegmentProducesSingleChunk() {
        ParsedSegment segment = new ParsedSegment("单链表由结点组成，结点包含数据域与指针域。", "第 3 页", "第 1 章 单链表");
        List<ChunkDraft> drafts = chunker.chunkSegment(segment);

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).content()).isEqualTo(segment.text());
        assertThat(drafts.get(0).sourceLocator()).isEqualTo("第 3 页");
        assertThat(drafts.get(0).sectionTitle()).isEqualTo("第 1 章 单链表");
    }

    @Test
    @DisplayName("长段落按 420 字窗口切分：每个切片不超长、相邻切片有重叠、锚点全部保留")
    void longSegmentSplitsIntoOverlappingWindows() {
        // 2000 字、无标点的连续文本：边界吸附找不到标点，走硬切分支
        String text = IntStream.range(0, 200).mapToObj(i -> "单链表结点与指针").collect(Collectors.joining());
        ParsedSegment segment = new ParsedSegment(text, "第 12 页", "第 2 章 插入与删除");

        List<ChunkDraft> drafts = chunker.chunkSegment(segment);

        assertThat(drafts).hasSizeGreaterThan(1);
        for (int i = 0; i < drafts.size(); i++) {
            ChunkDraft draft = drafts.get(i);
            assertThat(draft.content().length())
                    .as("切片长度不得超过窗口 + 尾巴合并上限（500 字）")
                    .isLessThanOrEqualTo(MAX_CHARS + MIN_CHARS);
            if (i < drafts.size() - 1) {
                assertThat(draft.content().length())
                        .as("除尾片外，切片长度必须落在任务书要求的 300~500 字区间")
                        .isGreaterThanOrEqualTo(300);
            } else {
                assertThat(draft.content().length())
                        .as("尾片至少不能被切成毫无语义的碎屑")
                        .isGreaterThanOrEqualTo(MIN_CHARS);
            }
            assertThat(draft.sourceLocator()).isEqualTo("第 12 页");
            assertThat(draft.sectionTitle()).isEqualTo("第 2 章 插入与删除");
            assertThat(draft.charCount()).isEqualTo(draft.content().length());
        }

        // 相邻切片必须存在重叠区（Overlap），否则知识点会被生硬截断
        for (int i = 1; i < drafts.size(); i++) {
            String previous = drafts.get(i - 1).content();
            String current = drafts.get(i).content();
            String overlapTail = previous.substring(previous.length() - 40);
            assertThat(current)
                    .as("第 %d 个切片应包含前一切片尾部内容（重叠窗口）", i)
                    .contains(overlapTail);
        }
    }

    @Test
    @DisplayName("切点优先吸附句末标点，不把一句话切断")
    void cutsAtSentenceBoundary() {
        String sentence = "单链表由结点组成，每个结点包含数据域与指针域。";
        String text = sentence.repeat(30); // 720 字，需要切成两片
        ParsedSegment segment = new ParsedSegment(text, "第 5 页", null);

        List<ChunkDraft> drafts = chunker.chunkSegment(segment);

        assertThat(drafts).hasSize(2);
        assertThat(drafts.get(0).content()).endsWith("。");
    }

    @Test
    @DisplayName("整篇文档按阅读顺序展开，切片总数与段落一一对应")
    void chunkDocumentKeepsOrderAcrossSegments() {
        ParsedDocument document = new ParsedDocument("测试课件", "pdf", List.of(
                new ParsedSegment("第一页正文：单链表基础概念。", "第 1 页", null),
                new ParsedSegment("第二页正文：插入与删除指针顺序。", "第 2 页", null),
                new ParsedSegment("   ", "第 3 页", null)
        ));

        List<ChunkDraft> drafts = chunker.chunkDocument(document);

        assertThat(drafts).hasSize(2);
        assertThat(drafts.get(0).sourceLocator()).isEqualTo("第 1 页");
        assertThat(drafts.get(1).sourceLocator()).isEqualTo("第 2 页");
        assertThat(drafts.get(0).content()).contains("单链表基础概念");
        assertThat(drafts.get(1).content()).contains("插入与删除");
    }

    @Test
    @DisplayName("空白段落不会产生空切片")
    void blankSegmentIsSkipped() {
        assertThat(chunker.chunkSegment(new ParsedSegment("   ", "第 9 页", null))).isEmpty();
        assertThat(chunker.chunkDocument(new ParsedDocument(null, "txt", List.of()))).isEmpty();
    }
}
