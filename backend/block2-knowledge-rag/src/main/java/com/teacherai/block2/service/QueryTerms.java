package com.teacherai.block2.service;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 检索查询词切分工具（混合检索里的“关键词通道”）。
 *
 * <p>中文没有空格分词，这里用一个零依赖的轻量方案：<b>汉字二元组（bi-gram）</b>。
 * 例如 “单链表的插入” → 单链 / 链表 / 表的 / 的插 / 插入。
 * 二元组的好处是既能命中“单链表”这种术语，也不依赖任何分词词典；
 * 英文/数字（如 {@code LinkedList}、{@code O(n)}）按空白与标点切分成整词处理。</p>
 */
public final class QueryTerms {

    /** 查询串里允许出现的“词内字符”：汉字、字母、数字。 */
    private static final String TOKEN_SPLIT_REGEX = "[^\\p{IsHan}\\p{L}\\p{N}_]+";

    private QueryTerms() {
    }

    /**
     * 提取查询关键词集合（保持插入顺序，便于调试）。
     */
    public static Set<String> extract(String queryText) {
        Set<String> terms = new LinkedHashSet<>();
        if (queryText == null || queryText.isBlank()) {
            return terms;
        }
        for (String token : queryText.split(TOKEN_SPLIT_REGEX)) {
            if (token.isBlank()) {
                continue;
            }
            String lower = token.toLowerCase(Locale.ROOT);
            boolean hasHan = lower.codePoints().anyMatch(QueryTerms::isHan);
            if (!hasHan) {
                // 英文/数字整词：太短（如 "a"、"1"）的无检索价值
                if (lower.length() >= 2) {
                    terms.add(lower);
                }
                continue;
            }
            if (lower.length() <= 4) {
                terms.add(lower);
            }
            if (lower.length() >= 2) {
                for (int i = 0; i + 2 <= lower.length(); i++) {
                    terms.add(lower.substring(i, i + 2));
                }
            }
        }
        return terms;
    }

    /**
     * 关键词命中率：命中关键词数 / 关键词总数，取值 [0, 1]。
     *
     * <p>与余弦相似度组合成混合分数，可以显著缓解“向量模型对专业术语不敏感”
     * 导致的召回偏移（例如 “O(1) 时间复杂度” 这类符号化考点）。</p>
     */
    public static double hitRatio(Set<String> terms, String content) {
        if (terms == null || terms.isEmpty() || content == null || content.isBlank()) {
            return 0.0;
        }
        String haystack = content.toLowerCase(Locale.ROOT);
        int hit = 0;
        for (String term : terms) {
            if (haystack.contains(term)) {
                hit++;
            }
        }
        return (double) hit / terms.size();
    }

    private static boolean isHan(int codePoint) {
        return Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN;
    }
}
