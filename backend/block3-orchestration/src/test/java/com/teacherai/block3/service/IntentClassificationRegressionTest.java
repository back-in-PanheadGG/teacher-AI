package com.teacherai.block3.service;

import com.teacherai.contract.chat.IntentSnapshotDTO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IntentClassificationRegressionTest {

    private IntentSnapshotDTO mergeWithModelSuggestion(String topic, String audience, List<String> keyPoints,
                                                       String expectedOutcome, boolean modelSuggestedCode) {
        IntentSnapshotDTO extracted = new IntentSnapshotDTO(
                topic, audience, 45, keyPoints, List.of(), modelSuggestedCode, List.of(),
                null, null, expectedOutcome, true
        );
        return IntentRules.mergeExtracted(IntentRules.emptyIntent(), extracted, List.of());
    }

    @Test
    void nonProgrammingCoursesAreNeverMisclassifiedEvenWithAmbiguousWords() {
        // 小学五年级分数加减法（且显式不需要编程）
        assertThat(mergeWithModelSuggestion(
                "小学五年级数学：异分母分数加减法", "小学五年级",
                List.of("异分母通分", "最小公倍数", "常见错误"),
                "不需要编程，需要课堂互动与练习", true).needCodeDemo()).isFalse();

        // 一元一次方程
        assertThat(mergeWithModelSuggestion(
                "七年级数学：一元一次方程", "七年级",
                List.of("等式性质", "移项变号"), null, true).needCodeDemo()).isFalse();

        // 古诗静夜思 + 模糊词“查找”
        assertThat(mergeWithModelSuggestion(
                "小学三年级语文《静夜思》", "小学三年级",
                List.of("理解意境", "查找表达思乡之情的诗句", "朗读互动"), null, true).needCodeDemo()).isFalse();

        // 语文查找文章中心句
        assertThat(mergeWithModelSuggestion(
                "语文阅读：查找文章中心句", "小学四年级",
                List.of("查找中心句", "概括段意"), null, true).needCodeDemo()).isFalse();

        // 数学数字从小到大排序（模糊词“排序”不得触发编程）
        assertThat(mergeWithModelSuggestion(
                "数字从小到大排序", "小学二年级",
                List.of("比较大小", "按从小到大排序"), null, true).needCodeDemo()).isFalse();
    }

    @Test
    void explicitProgrammingAndInterdisciplinaryPythonCoursesEnableCodeDemo() {
        // Python 冒泡排序
        assertThat(mergeWithModelSuggestion(
                "大学 Python 程序设计：冒泡排序", "大一学生",
                List.of("冒泡排序原理", "循环边界", "交换逻辑", "时间复杂度"),
                "需要可运行示例与断点调试", false).needCodeDemo()).isTrue();

        // Python 二分查找
        assertThat(mergeWithModelSuggestion(
                "Python 二分查找", "高一信息技术",
                List.of("循环条件", "边界收缩"), null, true).needCodeDemo()).isTrue();

        // 跨学科：使用 Python 可视化数学函数
        assertThat(mergeWithModelSuggestion(
                "使用 Python 可视化数学函数", "高中数学与信息融合班",
                List.of("二次函数图像", "参数变化演示"), null, false).needCodeDemo()).isTrue();
    }

    @Test
    void mathVisualizationAndExplicitNegationNeverTriggerCodeDemo() {
        // R4: 普通数学函数图像可视化，modelSuggested=false 与 true 均必须为 false
        assertThat(IntentRules.resolveNeedCodeDemo(
                "初中数学：一次函数图像可视化", "初中生", List.of("斜率与截距", "一次函数图像"), null, null, null, false)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "初中数学：一次函数图像可视化", "初中生", List.of("斜率与截距", "一次函数图像"), null, null, null, true)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "二次函数图像与顶点变化", "九年级", List.of("顶点式", "图像平移"), null, null, null, false)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "二次函数图像与顶点变化", "九年级", List.of("顶点式", "图像平移"), null, null, null, true)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "数学竖式计算算法", "小学三年级", List.of("两位数乘法竖式"), null, null, null, true)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "数学竖式计算算法", "小学三年级", List.of("两位数乘法竖式"), null, null, null, false)).isFalse();

        // 明确编程/跨学科代码演示场景必须为 true
        assertThat(IntentRules.resolveNeedCodeDemo(
                "Java 二分查找", "大一", List.of("有序数组", "区间收缩"), null, null, null, false)).isTrue();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "使用 Python 绘制函数图像", "高中生", List.of("matplotlib 图像"), null, null, null, false)).isTrue();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "用代码演示一次函数变化", "初中生", List.of("斜率变化"), null, null, null, false)).isTrue();

        // 明确否定编程时即便出现语言名也不得开启
        assertThat(IntentRules.resolveNeedCodeDemo(
                "Python 理论介绍，但明确要求不展示代码", "高一", List.of("语言发展史"), null, null, null, true)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "语文：不要编程，只欣赏 Java 诗歌", "初中生", List.of("诗歌鉴赏"), null, null, null, false)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "初中数学，一次函数图像与性质", "初中生", List.of("斜率", "截距"), null, null,
                "利用直观图像展示斜率和截距变化，结合生活实例和随堂练习，不要求学生编程", true)).isFalse();

        // P2-05 交叉学科：明确编程实践与程序模拟默认开启，同时保持否定与教师手动关闭优先权
        assertThat(IntentRules.resolveNeedCodeDemo(
                "通过程序模拟物体运动", "高一物理", List.of("平抛运动仿真"), null, null, null, false)).isTrue();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "通过程序模拟物体运动", "高一物理", List.of("平抛运动仿真"), null, null, null, true)).isTrue();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "数学建模与编程实践", "大一学生", List.of("线性规划求解"), null, null, null, false)).isTrue();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "数学建模与编程实践", "大一学生", List.of("线性规划求解"), null, null, null, true)).isTrue();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "使用 Python 验证数学公式", "高二数学", List.of("求和公式"), null, null, null, false)).isTrue();
        // 明确否定与教师手动关闭优先
        assertThat(IntentRules.resolveNeedCodeDemo(
                "通过程序模拟物体运动，但本节不需要编程", "高一物理", List.of("平抛运动"), null, null, null, true)).isFalse();
        assertThat(IntentRules.resolveNeedCodeDemo(
                "数学建模与编程实践", "大一学生", List.of("线性规划"), null, null, "不展示代码", true)).isFalse();
        var mergedOff = IntentRules.mergeExtracted(
                new com.teacherai.contract.chat.IntentSnapshotDTO(
                        "通过程序模拟物体运动", "高一物理", 45, List.of("平抛运动"), List.of(), true, List.of()),
                new com.teacherai.contract.chat.IntentSnapshotDTO(
                        "通过程序模拟物体运动", "高一物理", 45, List.of("平抛运动"), List.of(), false, List.of()),
                List.of());
        assertThat(mergedOff.needCodeDemo()).isFalse();
        var overriddenOff = IntentRules.applyOverride(
                new com.teacherai.contract.chat.IntentSnapshotDTO(
                        "数学建模与编程实践", "大一学生", 45, List.of("线性规划"), List.of(), true, List.of()),
                new com.teacherai.contract.chat.IntentSnapshotDTO(
                        null, null, null, null, null, false, null),
                true);
        assertThat(overriddenOff.needCodeDemo()).isFalse();
        // 普通学科中非编程语义的“程序”仍不误开代码
        assertThat(IntentRules.resolveNeedCodeDemo(
                "物理实验操作程序与安全规范", "高一物理", List.of("器材检查", "操作步骤"), null, null, null, true)).isFalse();
    }
}
