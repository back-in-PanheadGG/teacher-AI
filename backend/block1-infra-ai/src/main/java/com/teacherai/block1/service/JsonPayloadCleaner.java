package com.teacherai.block1.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 清洗大模型返回文本中的 Markdown 代码块包裹（如 ```json ... ```），提取纯净 JSON。
 */
public final class JsonPayloadCleaner {

    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile("```(?:json|JSON)?\\s*([\\s\\S]*?)```");

    private JsonPayloadCleaner() {}

    public static String cleanToJson(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        Matcher matcher = CODE_FENCE_PATTERN.matcher(trimmed);
        if (matcher.find()) {
            trimmed = matcher.group(1).trim();
        }
        int firstObj = trimmed.indexOf('{');
        int firstArr = trimmed.indexOf('[');
        int start = -1;
        char openChar = 0;
        char closeChar = 0;
        if (firstObj >= 0 && (firstArr < 0 || firstObj < firstArr)) {
            start = firstObj;
            openChar = '{';
            closeChar = '}';
        } else if (firstArr >= 0) {
            start = firstArr;
            openChar = '[';
            closeChar = ']';
        }
        if (start < 0) {
            return trimmed;
        }
        int end = trimmed.lastIndexOf(closeChar);
        if (end > start) {
            return trimmed.substring(start, end + 1).trim();
        }
        return trimmed.substring(start).trim();
    }
}
