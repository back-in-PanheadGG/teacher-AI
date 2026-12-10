package com.teacherai.block1.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonPayloadCleanerTest {

    @Test
    void stripsMarkdownJsonCodeFence() {
        String raw = """
                好的，这是提取的结构化意图：
                ```json
                {"topic": "单链表", "durationMinutes": 45}
                ```
                祝备课顺利！
                """;
        assertEquals("{\"topic\": \"单链表\", \"durationMinutes\": 45}", JsonPayloadCleaner.cleanToJson(raw));
    }

    @Test
    void extractsBareJsonObjectFromSurroundingText() {
        String raw = "Result: {\"valid\": true, \"count\": 2} -- end";
        assertEquals("{\"valid\": true, \"count\": 2}", JsonPayloadCleaner.cleanToJson(raw));
    }

    @Test
    void extractsJsonArray() {
        String raw = "```\n[1, 2, 3]\n```";
        assertEquals("[1, 2, 3]", JsonPayloadCleaner.cleanToJson(raw));
    }
}
