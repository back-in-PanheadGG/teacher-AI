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

    private static final Pattern NON_PROGRAMMING_SUBJECT = Pattern.compile(
            "数学|语文|古诗|诗词|静夜思|文学|历史|英语|微积分|线性代数|概率|哲学|思政|物理|化学|生物|地理|散文|红楼梦|分数|方程|通分|加减法|中心句|阅读理解|作文|修辞|函数|导数|竖式|几何|三角|图像|图形|鉴赏");
    private static final Pattern EXPLICIT_NO_CODE = Pattern.compile(
            "不需要编程|无需编程|不用编程|不要编程|不要求编程|不要求学生编程|不需要代码|无需代码|不要代码|不用代码|不展示代码|不写代码|不含代码|不涉及编程|非编程|不演示代码|不要代码演示");
    private static final Pattern EXPLICIT_CODE_TOOL_REQUEST = Pattern.compile(
            "\\bPython\\b|\\bJava\\b|\\bJavaScript\\b|\\bTypeScript\\b|C\\+\\+|C语言|Go语言|\\bRust\\b|\\bSQL\\b|程序设计|编程实践|编程实验|程序模拟|代码模拟|编程模拟|代码演示|用代码演示|代码块|代码调试|断点调试|代码沙箱|写代码|编写代码|写程序|编写程序|可运行示例|编程实现|代码实现",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPLICIT_PROGRAMMING = Pattern.compile(
            "\\bPython\\b|\\bJava\\b|\\bJavaScript\\b|\\bTypeScript\\b|C\\+\\+|C语言|Go语言|\\bRust\\b|\\bSQL\\b|编程|程序设计|编程实践|编程实验|程序模拟|代码模拟|编程模拟|代码演示|用代码演示|代码块|代码调试|断点调试|代码沙箱|写代码|编写代码|写程序|编写程序|可运行示例|编程实现|代码实现|数据结构|链表|二叉树|线性表|哈希表|动态规划|时间复杂度|空间复杂度|冒泡排序|快速排序|归并排序|插入排序|选择排序|堆排序|排序算法|二分查找|顺序查找|查找算法|递归算法|图算法|贪心算法|分治算法|回溯算法",
            Pattern.CASE_INSENSITIVE);

    /**
     * 结合学科语境、教师明确意愿与显式否定判定是否需要编程/代码调试块：
     * - 避免仅凭“函数”“可视化”“算法”“查找”“排序”“程序”等普通学科词把数学/语文等课程误判为编程课；
     * - 支持教师明确提出的跨学科编程场景（如“使用 Python 绘制函数图像”“用代码演示一次函数变化”）；
     * - 若教师明确表示“不需要编程/不展示代码”，或在多轮对话中主动将 needCodeDemo 由 true 切回 false，则尊重关闭。
     */
    public static boolean resolveNeedCodeDemo(String topic,
                                              String targetAudience,
                                              List<String> keyPoints,
                                              String priorKnowledge,
                                              String painPoint,
                                              String expectedOutcome,
                                              boolean modelSuggested) {
        return resolveNeedCodeDemo(topic, targetAudience, keyPoints, priorKnowledge, painPoint,
                expectedOutcome, modelSuggested, false);
    }

    static boolean resolveNeedCodeDemo(String topic,
                                       String targetAudience,
                                       List<String> keyPoints,
                                       String priorKnowledge,
                                       String painPoint,
                                       String expectedOutcome,
                                       boolean modelSuggested,
                                       boolean toggledOffFromTrue) {
        StringBuilder combined = new StringBuilder();
        appendIfPresent(combined, topic);
        appendIfPresent(combined, targetAudience);
        appendIfPresent(combined, priorKnowledge);
        appendIfPresent(combined, painPoint);
        appendIfPresent(combined, expectedOutcome);
        if (keyPoints != null) {
            for (String kp : keyPoints) {
                appendIfPresent(combined, kp);
            }
        }
        String text = combined.toString();
        if (text.isBlank()) {
            return modelSuggested;
        }
        if (EXPLICIT_NO_CODE.matcher(text).find()) {
            return false;
        }
        if (!modelSuggested) {
            if (toggledOffFromTrue) {
                return false;
            }
            return EXPLICIT_CODE_TOOL_REQUEST.matcher(text).find();
        }
        if (EXPLICIT_PROGRAMMING.matcher(text).find()) {
            return true;
        }
        if (NON_PROGRAMMING_SUBJECT.matcher(text).find()) {
            return false;
        }
        // 即使未出现显式学科名，仅凭模糊词（如“数字从小到大排序”“查找中心句”“竖式计算算法”“函数图像”）也不允许由模型误开启代码演示
        if (text.contains("查找") || text.contains("排序") || text.contains("程序")
                || text.contains("算法") || text.contains("函数")) {
            return false;
        }
        return true;
    }

    private static void appendIfPresent(StringBuilder sb, String value) {
        if (value != null && !value.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(value.trim());
        }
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

        boolean toggledOffFromTrue = base.needCodeDemo() && !incoming.needCodeDemo();
        boolean resolvedCodeDemo = resolveNeedCodeDemo(
                topic, targetAudience, keyPoints, priorKnowledge, painPoint, expectedOutcome,
                incoming.needCodeDemo(), toggledOffFromTrue);

        return withMissingFields(new IntentSnapshotDTO(
                trimToNull(topic),
                trimToNull(targetAudience),
                duration,
                keyPoints,
                materials,
                resolvedCodeDemo,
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
        boolean needCodeDemo = needCodeDemoSpecified
                ? override.needCodeDemo()
                : resolveNeedCodeDemo(topic, targetAudience, keyPoints, priorKnowledge, painPoint, expectedOutcome, base.needCodeDemo());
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
