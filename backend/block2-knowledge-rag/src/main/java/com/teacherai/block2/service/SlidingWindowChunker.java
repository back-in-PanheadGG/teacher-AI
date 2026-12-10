package com.teacherai.block2.service;

import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.parser.ParsedDocument;
import com.teacherai.block2.parser.ParsedSegment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 滑动窗口切片器（Sliding Window Chunking）。
 *
 * <p>为什么不能按固定长度硬切？知识点一旦被切开，向量语义就被破坏，检索出来的“证据”
 * 会变成半句话，区块 3 拿去生成讲义必然错漏。因此这里做了三重保护：</p>
 *
 * <ol>
 *   <li><b>窗口大小 420 字</b>（任务书要求 300~500）；</li>
 *   <li><b>重叠 60 字</b>（任务书要求 50~80），保证跨窗口的句子至少在一侧完整出现；</li>
 *   <li><b>边界吸附</b>：切点优先吸附到句末标点（。！？；）或次级标点（，、换行），
 *       实在找不到才硬切，最大限度避免“半句证据”。</li>
 * </ol>
 *
 * <p>切片<b>严格继承</b>所在解析段落的 {@code sourceLocator} 与 {@code sectionTitle}，
 * 因此每一条 kb_chunk 都能回溯到“第 12 页”或“02:15-03:00”。</p>
 */
@Component
public class SlidingWindowChunker {

    /** 句末标点：最优先的切点。 */
    private static final String SENTENCE_END = "。！？!?；;\n";

    /** 次级标点：找不到句末标点时的退让切点。 */
    private static final String CLAUSE_END = "，,、：: 　\t";

    /** 低于该长度的切片视为碎屑，直接丢弃（不值得单独向量化）。 */
    private static final int MIN_MEANINGFUL_CHARS = 8;

    private final KnowledgeProperties properties;

    public SlidingWindowChunker(KnowledgeProperties properties) {
        this.properties = properties;
    }

    /**
     * 把整篇解析结果切成有序切片列表。
     */
    public List<ChunkDraft> chunkDocument(ParsedDocument document) {
        List<ChunkDraft> drafts = new ArrayList<>();
        if (document == null || document.segments() == null) {
            return drafts;
        }
        for (ParsedSegment segment : document.segments()) {
            if (segment == null || segment.isBlank()) {
                continue;
            }
            drafts.addAll(chunkSegment(segment));
        }
        return drafts;
    }

    /**
     * 切单个解析段落。
     */
    public List<ChunkDraft> chunkSegment(ParsedSegment segment) {
        List<ChunkDraft> drafts = new ArrayList<>();
        String text = segment.text() == null ? "" : segment.text();
        int maxChars = Math.max(50, properties.getChunkMaxChars());
        int overlap = Math.max(0, Math.min(properties.getChunkOverlapChars(), maxChars / 2));
        int minChars = Math.max(0, Math.min(properties.getChunkMinChars(), maxChars));

        int length = text.length();
        if (length <= maxChars) {
            addDraft(drafts, text, segment);
            return drafts;
        }

        int start = 0;
        while (start < length) {
            int end = Math.min(length, start + maxChars);
            if (end < length) {
                // 尾部剩余太少就并入当前窗口，避免出现一个只有几个字的“尾巴片”
                if (length - end < minChars) {
                    end = length;
                } else {
                    end = snapToBoundary(text, start, end, maxChars);
                }
            }
            addDraft(drafts, text.substring(start, end), segment);
            if (end >= length) {
                break;
            }
            int nextStart = end - overlap;
            if (nextStart <= start) {
                nextStart = start + 1;
            }
            start = nextStart;
        }
        return drafts;
    }

    /**
     * 从窗口右界向前吸附到最近的标点，切点落在标点之后。
     *
     * <p>搜索下界取窗口的 3/4 处：既保证切片不会短于 300 字（任务书下限），
     * 又给“找到更自然的断句点”留出足够搜索空间。</p>
     */
    private int snapToBoundary(String text, int start, int end, int maxChars) {
        int floor = start + (maxChars * 3) / 4;
        int sentenceCut = lastIndexOfAny(text, SENTENCE_END, floor, end);
        if (sentenceCut > start) {
            return sentenceCut + 1;
        }
        int clauseCut = lastIndexOfAny(text, CLAUSE_END, floor, end);
        if (clauseCut > start) {
            return clauseCut + 1;
        }
        return end;
    }

    private int lastIndexOfAny(String text, String candidates, int fromInclusive, int toExclusive) {
        for (int i = toExclusive - 1; i >= fromInclusive && i > 0; i--) {
            if (candidates.indexOf(text.charAt(i)) >= 0) {
                return i;
            }
        }
        return -1;
    }

    private void addDraft(List<ChunkDraft> drafts, String raw, ParsedSegment segment) {
        if (raw == null) {
            return;
        }
        String content = raw.strip();
        if (content.length() < MIN_MEANINGFUL_CHARS) {
            return;
        }
        drafts.add(new ChunkDraft(content, segment.sourceLocator(), segment.sectionTitle(), content.length()));
    }
}
