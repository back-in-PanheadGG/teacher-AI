package com.teacherai.block3.service;

import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 意图字段的后端强制规则与增量合并逻辑。
 *
 * <p>missingFields 永远由服务端按必填项重新计算，不信任、也不直接沿用模型的缺失清单。</p>
 */
public final class IntentRules {

    public static final String TOPIC = "topic";
    public static final String TARGET_AUDIENCE = "targetAudience";
    public static final String DURATION_MINUTES = "durationMinutes";
    public static final String KEY_POINTS = "keyPoints";

    private static final Pattern SUBJECT = Pattern.compile(
            "数学|语文|古诗|诗词|文学|历史|英语|微积分|线性代数|概率|哲学|思政|物理|化学|生物|地理|散文|红楼梦|函数|导数");
    private static final Pattern PROGRAMMING = Pattern.compile(
            "代码|编程|Python|Java|C\\+\\+|算法|数据结构|链表|排序|查找|调试|沙箱|程序|二叉树|线性表", Pattern.CASE_INSENSITIVE);

    private static boolean isNonProgramming(String topic) {
        return topic != null && SUBJECT.matcher(topic).find() && !PROGRAMMING.matcher(topic).find();
    }

    private IntentRules() {
    }

    static boolean isIntentComplete(ObjectMapper objectMapper, String activeIntentJson) {
        if (activeIntentJson == null || activeIntentJson.isBlank()) {
            return false;
        }
        try {
            IntentSnapshotDTO intent = objectMapper.readValue(activeIntentJson, IntentSnapshotDTO.class);
            return withMissingFields(intent).missingFields().isEmpty();
        } catch (RuntimeException malformedJson) {
            return false;
        }
    }

    public static IntentSnapshotDTO emptyIntent() {
        return withMissingFields(new IntentSnapshotDTO(
                null, null, null, List.of(), List.of(), false, List.of(), null, null, null
        ));
    }

    /**
     * 以“当前草稿 + 模型返回的完整更新意图”做增量合并，并强制重算 missingFields。
     * 绑定资料只信任教师请求中的选择，不允许模型编造资料 ID。
     */
    public static IntentSnapshotDTO mergeExtracted(IntentSnapshotDTO current,
                                                   IntentSnapshotDTO extracted,
                                                   List<String> boundMaterialIds) {
        IntentSnapshotDTO base = current == null ? emptyIntent() : current;
        IntentSnapshotDTO incoming = extracted == null ? emptyIntent() : extracted;

        String topic = firstNonBlank(incoming.topic(), base.topic());
        String targetAudience = firstNonBlank(incoming.targetAudience(), base.targetAudience());
        Integer duration = incoming.durationMinutes() != null && incoming.durationMinutes() > 0
                ? incoming.durationMinutes()
                : (base.durationMinutes() != null && base.durationMinutes() > 0 ? base.durationMinutes() : null);
        // 模型按 schema 会把“没提到/没把握”的列表写成 []；空列表不能覆盖已收集的知识点。
        // 教师若要更换知识点，模型应返回新的非空列表；全部清空本身也不满足必填约束。
        List<String> incomingKeyPoints = sanitizeList(incoming.keyPoints());
        List<String> keyPoints = !incomingKeyPoints.isEmpty()
                ? incomingKeyPoints
                : sanitizeList(base.keyPoints());
        List<String> materials = boundMaterialIds != null
                ? sanitizeList(boundMaterialIds)
                : sanitizeList(base.boundMaterialIds());
        String priorKnowledge = firstNonBlank(incoming.priorKnowledge(), base.priorKnowledge());
        String painPoint = firstNonBlank(incoming.painPoint(), base.painPoint());
        String expectedOutcome = firstNonBlank(incoming.expectedOutcome(), base.expectedOutcome());
        Boolean needExercise = incoming.needExercise() != null ? incoming.needExercise() : base.needExercise();

        return withMissingFields(new IntentSnapshotDTO(
                trimToNull(topic),
                trimToNull(targetAudience),
                duration,
                keyPoints,
                materials,
                incoming.needCodeDemo() && !isNonProgramming(topic),
                List.of(),
                trimToNull(priorKnowledge),
                trimToNull(painPoint),
                trimToNull(expectedOutcome),
                needExercise
        ));
    }

    /**
     * 应用教师确认生成时提交的 snapshotOverride 微调。字段为 null 表示未提供并沿用当前草稿；
     * 非 null 则按明确传入的值覆盖（包括空字符串/空列表，随后由 missingFields 判定缺项）。
     */
    public static IntentSnapshotDTO applyOverride(IntentSnapshotDTO active, IntentSnapshotDTO override) {
        return applyOverride(active, override, true);
    }

    /**
     * @param needCodeDemoSpecified 原始请求 JSON 中是否明确提供了 needCodeDemo。
     *                              该字段在契约 DTO 中是基本类型 boolean，反序列化无法区分
     *                              “未提供（默认 false）”与“明确关闭”，因此由控制器记录字段存在性。
     */
    public static IntentSnapshotDTO applyOverride(IntentSnapshotDTO active,
                                                  IntentSnapshotDTO override,
                                                  boolean needCodeDemoSpecified) {
        if (override == null) {
            return withMissingFields(active);
        }
        IntentSnapshotDTO base = active == null ? emptyIntent() : active;
        String topic = override.topic() != null ? trimToNull(override.topic()) : base.topic();
        String targetAudience = override.targetAudience() != null
                ? trimToNull(override.targetAudience()) : base.targetAudience();
        Integer duration = override.durationMinutes() != null
                ? override.durationMinutes() : base.durationMinutes();
        if (duration != null && duration <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "课时时长 durationMinutes 必须为正整数");
        }
        List<String> keyPoints = override.keyPoints() != null
                ? sanitizeList(override.keyPoints()) : sanitizeList(base.keyPoints());
        List<String> materials = override.boundMaterialIds() != null
                ? sanitizeList(override.boundMaterialIds()) : sanitizeList(base.boundMaterialIds());
        String priorKnowledge = override.priorKnowledge() != null
                ? trimToNull(override.priorKnowledge()) : base.priorKnowledge();
        String painPoint = override.painPoint() != null
                ? trimToNull(override.painPoint()) : base.painPoint();
        String expectedOutcome = override.expectedOutcome() != null
                ? trimToNull(override.expectedOutcome()) : base.expectedOutcome();
        boolean needCodeDemo = needCodeDemoSpecified ? override.needCodeDemo() : base.needCodeDemo();
        Boolean needExercise = override.needExercise() != null ? override.needExercise() : base.needExercise();

        return withMissingFields(new IntentSnapshotDTO(
                topic, targetAudience, duration, keyPoints, materials, needCodeDemo, List.of(),
                priorKnowledge, painPoint, expectedOutcome, needExercise
        ));
    }

    public static IntentSnapshotDTO withMissingFields(IntentSnapshotDTO intent) {
        IntentSnapshotDTO source = intent == null ? new IntentSnapshotDTO(
                null, null, null, null, null, false, null, null, null, null, null
        ) : intent;
        return new IntentSnapshotDTO(
                trimToNull(source.topic()),
                trimToNull(source.targetAudience()),
                source.durationMinutes(),
                source.keyPoints() == null ? List.of() : sanitizeList(source.keyPoints()),
                source.boundMaterialIds() == null ? List.of() : sanitizeList(source.boundMaterialIds()),
                source.needCodeDemo(),
                computeMissingFields(source),
                trimToNull(source.priorKnowledge()),
                trimToNull(source.painPoint()),
                trimToNull(source.expectedOutcome()),
                source.needExercise()
        );
    }

    public static List<String> computeMissingFields(IntentSnapshotDTO intent) {
        List<String> missing = new ArrayList<>();
        if (intent == null || isBlank(intent.topic())) {
            missing.add(TOPIC);
        }
        if (intent == null || isBlank(intent.targetAudience())) {
            missing.add(TARGET_AUDIENCE);
        }
        if (intent == null || intent.durationMinutes() == null || intent.durationMinutes() <= 0) {
            missing.add(DURATION_MINUTES);
        }
        if (intent == null || sanitizeList(intent.keyPoints()).isEmpty()) {
            missing.add(KEY_POINTS);
        }
        return List.copyOf(missing);
    }

    public static List<String> sanitizeList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String value : values) {
            String normalized = trimToNull(value);
            if (normalized != null) {
                unique.add(normalized);
            }
        }
        return List.copyOf(unique);
    }

    private static String firstNonBlank(String preferred, String fallback) {
        String normalized = trimToNull(preferred);
        return normalized != null ? normalized : trimToNull(fallback);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
