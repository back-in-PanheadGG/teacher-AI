package com.teacherai.contract.chat;

import java.util.List;

/** 结构化教学意图快照 DTO（核心槽位、绑定资料、代码演示与课堂自测需求、缺项列表）。 */
public record IntentSnapshotDTO(
        String topic,                   // 课题名称（必填）
        String targetAudience,          // 授课对象/学段（必填，如“大二计算机专业”）
        Integer durationMinutes,        // 课时时长（必填，如 45）
        List<String> keyPoints,         // 核心知识点列表（必填，至少 1 项）
        List<String> boundMaterialIds,  // 绑定的参考资料 ID 列表
        boolean needCodeDemo,           // 是否需要生成可调试互动代码示例块
        List<String> missingFields,     // 当前缺失的必填项清单（空列表代表可生成）
        String priorKnowledge,
        String painPoint,
        String expectedOutcome,
        Boolean needExercise            // 是否需要课堂自测/练习题（独立于 needCodeDemo，兼容历史 JSON 缺失为 null）
) {
    public IntentSnapshotDTO(String topic, String targetAudience, Integer durationMinutes,
                             List<String> keyPoints, List<String> boundMaterialIds,
                             boolean needCodeDemo, List<String> missingFields) {
        this(topic, targetAudience, durationMinutes, keyPoints, boundMaterialIds, needCodeDemo,
                missingFields, null, null, null, null);
    }

    public IntentSnapshotDTO(String topic, String targetAudience, Integer durationMinutes,
                             List<String> keyPoints, List<String> boundMaterialIds,
                             boolean needCodeDemo, List<String> missingFields,
                             String priorKnowledge, String painPoint, String expectedOutcome) {
        this(topic, targetAudience, durationMinutes, keyPoints, boundMaterialIds, needCodeDemo,
                missingFields, priorKnowledge, painPoint, expectedOutcome, null);
    }
}
