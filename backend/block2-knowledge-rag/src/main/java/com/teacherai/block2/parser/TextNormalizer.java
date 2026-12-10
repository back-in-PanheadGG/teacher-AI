package com.teacherai.block2.parser;

/**
 * 文本归一化工具：不同解析器抽出的原文格式差异极大（PDF 会插入大量断行与多空格，
 * PPT 备注常带全角空格，DOCX 表格用制表符），统一在这里收口，保证下游切片长度可控。
 */
public final class TextNormalizer {

    private TextNormalizer() {
    }

    /**
     * 段落级归一化：统一换行、去首尾空白、压缩连续空格与连续空行，但保留段落结构。
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u00A0', ' ')
                .replace('\u3000', ' ')
                .replace("\t", " ");
        StringBuilder sb = new StringBuilder(text.length());
        int consecutiveBlank = 0;
        for (String line : text.split("\n", -1)) {
            String trimmed = line.strip().replaceAll(" {2,}", " ");
            if (trimmed.isEmpty()) {
                consecutiveBlank++;
                if (consecutiveBlank > 1) {
                    continue;
                }
                sb.append('\n');
            } else {
                consecutiveBlank = 0;
                sb.append(trimmed).append('\n');
            }
        }
        return sb.toString().strip();
    }

    /**
     * 单行归一化：把所有空白压成一个空格，用于标题、表格行、向量化前的准备。
     */
    public static String singleLine(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace('\u00A0', ' ').replace('\u3000', ' ')
                .replaceAll("\\s+", " ")
                .strip();
    }

    /**
     * 截断到指定长度（用于章节标题字段，库里只有 255 长度）。
     */
    public static String truncate(String raw, int maxLen) {
        if (raw == null) {
            return null;
        }
        String text = singleLine(raw);
        if (text.isEmpty()) {
            return null;
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }

    /**
     * 秒数格式化为 mm:ss（音视频证据锚点用）。
     */
    public static String formatTimestamp(double seconds) {
        long total = Math.max(0L, Math.round(seconds));
        long minutes = total / 60;
        long secs = total % 60;
        long hours = minutes / 60;
        if (hours > 0) {
            return String.format("%02d:%02d:%02d", hours, minutes % 60, secs);
        }
        return String.format("%02d:%02d", minutes, secs);
    }
}
