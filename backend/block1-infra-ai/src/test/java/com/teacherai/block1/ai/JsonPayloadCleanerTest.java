package com.teacherai.block1.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 大模型输出 JSON 清洗与平衡括号提取单元测试（含 B3 回归用例）。 */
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

    @Test
    void ignoresTrailingBracesInModelExplanation() {
        String raw = "输出如下：{\"topic\": \"单链表\", \"note\": \"包含转义引号 \\\"}\\\" 测试\"} 提示：请结合 {val} 讲解。";
        assertEquals("{\"topic\": \"单链表\", \"note\": \"包含转义引号 \\\"}\\\" 测试\"}", JsonPayloadCleaner.cleanToJson(raw));
    }

    @Test
    void preservesInnerMarkdownCodeFenceInsideRawJsonString() {
        String raw = """
                {"title":"二分查找","blocks":[{"blockId":"blk_1","markdownContent":"示例：\\n```python\\nprint(1)\\n```"}]}
                """;
        assertEquals(raw.trim(), JsonPayloadCleaner.cleanToJson(raw, true));
    }

    @Test
    void ignoresLeadingProseBracketsWhenExpectingObject() {
        String raw = "[注意] 以下为完整课时 JSON：{\"title\":\"二次函数\",\"blocks\":[]}";
        assertEquals("{\"title\":\"二次函数\",\"blocks\":[]}", JsonPayloadCleaner.cleanToJson(raw, true));
    }

    @Test
    void doesNotSilentlyUnwrapTopLevelJsonArrayWhenExpectingObject() {
        String raw = "[{\"title\":\"二分查找\",\"blocks\":[]}]";
        assertEquals("[{\"title\":\"二分查找\",\"blocks\":[]}]", JsonPayloadCleaner.cleanToJson(raw, true));
    }
}
