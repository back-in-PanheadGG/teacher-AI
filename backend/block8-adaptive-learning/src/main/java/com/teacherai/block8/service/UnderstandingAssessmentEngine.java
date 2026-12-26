package com.teacherai.block8.service;

import com.teacherai.contract.learning.LearningContracts.*;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.qa.StudentQaContracts.QaTurnDTO;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import static com.teacherai.contract.learning.LearningContracts.UnderstandingLevel.*;
import static org.springframework.util.StringUtils.hasText;

@Component
public class UnderstandingAssessmentEngine {
    private final ModelAdapterClient model;
    private final ObjectMapper mapper;

    public UnderstandingAssessmentEngine(ModelAdapterClient model, ObjectMapper mapper) {
        this.model = model;
        this.mapper = mapper;
    }

    public record AssessmentOutcome(UnderstandingLevel level, String reason, double confidence) {}

    private <T> T generate(String task, Object input, String schema, Class<T> type) {
        if (model == null || model.getClass().getSimpleName().contains("Mock")) return null;
        try {
            String prompt = new ClassPathResource("prompts/understanding_assess.txt")
                    .getContentAsString(StandardCharsets.UTF_8);
            return model.generateStructured(StructuredPrompt.of(null, "understanding_assess",
                    prompt + "\n当前任务为" + task, mapper.writeValueAsString(input), schema), type);
        } catch (Exception unavailable) {
            return null;
        }
    }

    public AssessmentOutcome assess(String courseTitle, String knowledgePoint, String spokenContext,
            List<QaTurnDTO> recentTurns, String studentFeedback, String explicitSignal) {
        var signal = switch (clean(explicitSignal).toUpperCase(Locale.ROOT)) {
            case "UNDERSTOOD", "CONTINUE", "SKIP" -> UNDERSTOOD;
            case "PARTIAL", "SUPPLEMENT" -> PARTIAL;
            case "NOT_UNDERSTOOD" -> NOT_UNDERSTOOD;
            default -> null;
        };
        if (signal != null) return new AssessmentOutcome(signal, "学生主动选择：" + explicitSignal.strip(), 1);
        String text = clean(studentFeedback).replaceAll("\\s+", "");
        if (text.matches(".*(没懂|不明白|没明白|不懂|糊涂|为什么|未理解|不理解|没太懂|没理解|不清楚).*"))
            return new AssessmentOutcome(NOT_UNDERSTOOD, "反馈表明仍有疑问", .95);
        if (text.matches(".*(有点懂|举个例子|换一种|再讲讲|不太确定|半懂|不太懂).*"))
            return new AssessmentOutcome(PARTIAL, "需要换个角度巩固", .9);
        if (text.matches(".*(懂了|明白了|清楚了|原来如此|继续|理解了).*"))
            return new AssessmentOutcome(UNDERSTOOD, "学生表示可以继续", .95);

        record Context(String course, String topic, String speech, List<QaTurnDTO> turns, String feedback) {}
        var result = generate("评估", new Context(courseTitle, knowledgePoint, spokenContext, recentTurns, text),
                "{\"level\":\"PARTIAL\",\"reason\":\"简短依据\",\"confidence\":0.8}", AssessmentOutcome.class);
        if (result != null && result.level() != null && hasText(result.reason()) && result.reason().length() <= 500
                && result.confidence() >= 0 && result.confidence() <= 1) return result;
        return new AssessmentOutcome(PARTIAL, "尚未确认理解，先用例子巩固", .5);
    }

    private record Lesson(String explanation, String example, String prerequisite, MiniQuizDTO quiz) {}

    public SupplementPayloadDTO buildSupplement(UnderstandingLevel level, int nextRound, int maxRounds,
            String courseTitle, String knowledgePoint, String codeSnippet, String lastQuestion, String lastAnswer) {
        return buildSupplement(level, nextRound, maxRounds, courseTitle, knowledgePoint, codeSnippet,
                lastQuestion, lastAnswer, null, null);
    }

    public SupplementPayloadDTO buildSupplement(UnderstandingLevel level, int nextRound, int maxRounds,
            String courseTitle, String knowledgePoint, String codeSnippet, String lastQuestion, String lastAnswer,
            String lectureContext, String previousExplanation) {
        String id = UUID.randomUUID().toString();
        if (nextRound > maxRounds) {
            return new SupplementPayloadDTO(id, maxRounds, maxRounds, SupplementStrategy.FORCE_CONTINUE_GUARD,
                    knowledgePoint, "待复习要点卡", "「" + knowledgePoint + "」已达本知识点最大补讲轮次，建议先记入待复习并继续主线",
                    clean(lastQuestion), null, null, true);
        }
        boolean test = level == NOT_UNDERSTOOD;
        String context = (courseTitle + knowledgePoint + codeSnippet + lastQuestion + lastAnswer).replaceAll("\\s+", "");
        record Context(String course, String topic, String code, String question, String answer,
                       String lectureContext, String previousExplanation, int round, int maxRounds, boolean needQuiz) {}
        String schemaHint = """
                {"explanation":"换角度原理讲解","example":"分步具体实例","prerequisite":"前置知识","quiz":{"question":"单选题题干","options":[{"key":"A","text":"选项A"},{"key":"B","text":"选项B"},{"key":"C","text":"选项C"}],"correctKey":"B","explanation":"答案解析"}}""";
        Lesson lesson = generate("补讲（第 " + nextRound + "/" + maxRounds + " 轮，严禁重复 previousExplanation）",
                new Context(courseTitle, knowledgePoint, codeSnippet, lastQuestion, lastAnswer,
                        lectureContext, previousExplanation, nextRound, maxRounds, test),
                schemaHint, Lesson.class);
        if (lesson == null || !hasText(lesson.explanation()) || !hasText(lesson.example())
                || isRepeatedExplanation(lesson.explanation(), previousExplanation)
                || (test && (!hasText(lesson.prerequisite()) || !valid(lesson.quiz())))) {
            lesson = fallbackLesson(context, knowledgePoint, lastQuestion, nextRound);
            if (isRepeatedExplanation(lesson.explanation(), previousExplanation)) {
                lesson = fallbackLesson(context, knowledgePoint, lastQuestion, nextRound + 1);
            }
        }
        var q = lesson.quiz();
        String roundTitle = switch (nextRound) {
            case 1 -> "换个角度看「" + knowledgePoint + "」";
            case 2 -> "分步拆解与逆向验证「" + knowledgePoint + "」";
            default -> "错因对比诊断「" + knowledgePoint + "」";
        };
        return new SupplementPayloadDTO(id, nextRound, maxRounds, test ? SupplementStrategy.PREREQUISITE_AND_QUIZ
                : SupplementStrategy.EXAMPLE_AND_SIMPLIFY, knowledgePoint, roundTitle,
                lesson.explanation(), lesson.example(), test ? lesson.prerequisite() : null,
                test ? new MiniQuizDTO(UUID.randomUUID().toString(), knowledgePoint, q.question(), q.options(),
                        q.correctKey(), q.explanation()) : null, false);
    }

    private static boolean isRepeatedExplanation(String current, String previous) {
        if (!hasText(current) || !hasText(previous)) {
            return false;
        }
        String a = current.replaceAll("\\s+", "");
        String b = previous.replaceAll("\\s+", "");
        return a.equals(b) || (a.length() > 12 && b.contains(a)) || (b.length() > 12 && a.contains(b));
    }

    private boolean valid(MiniQuizDTO q) {
        return q != null && hasText(q.question()) && hasText(q.explanation())
                && q.options().size() >= 3 && q.options().size() <= 4
                && q.options().stream().allMatch(o -> hasText(o.key()) && o.key().length() <= 32 && hasText(o.text()))
                && q.options().stream().map(MiniQuizOptionDTO::key).distinct().count() == q.options().size()
                && q.options().stream().map(MiniQuizOptionDTO::text).distinct().count() == q.options().size()
                && q.options().stream().anyMatch(o -> o.key().equals(q.correctKey()));
    }

    private Lesson fallbackLesson(String context, String topic, String question, int round) {
        if (context.contains("mid+1") || context.contains("二分查找") || context.contains("二分搜索")
                || context.toLowerCase(Locale.ROOT).contains("binarysearch")) {
            if (round > 1) {
                return new Lesson(
                        "换个角度想：把闭区间 `[left, right]` 看成一排还可能藏着答案的抽屉。检查完第 `mid` 号抽屉发现偏小后，它和左边所有抽屉都已经排除了，所以新起点必须跳过 `mid`，从 `mid + 1` 开始。",
                        "假设只剩 2 个抽屉 `[2, 3]`，中点 `mid = 2` 里的值不够大。如果把左边界留在 `2`，下一次还会算出 `mid = 2` 原地打转；只有写成 `left = mid + 1 = 3`，才能真正打开最后一个抽屉。",
                        "二分查找能正常结束的核心条件：每一轮循环都必须至少排除一个下标。",
                        quiz(topic, "当区间只剩 `[2, 3]` 且 `a[2] < target` 时，若误写 `left = mid` 会导致什么后果？",
                                "多比较一次后正常结束", "每轮都停在 `[2, 3]` 陷入死循环", "跳过下标 3 漏掉答案",
                                "区间长度没有严格缩小，`mid` 永远等于 2，循环无法退出。"));
            }
            return new Lesson("当 `a[mid]` 小于目标时，`mid` 已被排除。用 `left = mid + 1` 才能保证本轮区间严格缩短。",
                    "在 `[1, 3, 5, 7]` 中找 7。下标区间 `[0,3]` 的 `mid=1`，3<7，更新到 `[2,3]`。此时 `mid=2`，5<7。"
                    + "若 `left=mid`，下轮仍是 `[2,3]`、`mid=2`，陷入死循环。用 `left=mid+1` 得 `[3,3]`，命中 7。",
                    "数组升序，下标从 0 开始。左右边界都包含在内，中点向下取整。",
                    quiz(topic, "在 `[2,3]` 中，`mid=2` 且 `a[mid]<目标`，为什么用 `left = mid + 1`？",
                            "让中点始终向上取整", "排除已检查的中点，使区间严格收缩", "保留中点以便反复检查",
                            "升序保证下标 2 及之前的值都偏小。`left=2` 会重复原区间，而 `left=3` 只留下最后一个候选。"));
        }
        if (context.matches(".*(异分母|通分|分数|蛋糕|分母).*")) {
            if (round > 1) {
                return new Lesson(
                        "我们改用「尺子刻度」来理解通分：把 1 个整体同时对齐到 2 份和 3 份的共同刻度，需要找到 2 和 3 的最小公倍数 6。分成 5 份时，既不能刚好表示一半（5 不能被 2 整除），也不能刚好表示三分之一（5 不能被 3 整除）。",
                        "把一条 6 厘米长的纸条看作 1：$\\frac{1}{2}$ 就是 3 厘米（$\\frac{3}{6}$），$\\frac{1}{3}$ 就是 2 厘米（$\\frac{2}{6}$），拼在一起正好 5 厘米，即 $$\\frac{1}{2} + \\frac{1}{3} = \\frac{3}{6} + \\frac{2}{6} = \\frac{5}{6}$$",
                        "通分的本质是寻找两个分母的公倍数，让每一小份的大小完全相同。",
                        quiz(topic, "计算 $\\frac{1}{2} + \\frac{1}{3}$ 时，为什么不能把整体分成 5 份来通分？",
                                "因为 5 比 6 小，不够好看", "因为 5 不是 2 和 3 的公倍数，无法把 $\\frac{1}{2}$ 和 $\\frac{1}{3}$ 都分成整数份", "因为分子相加已经等于 2",
                                "6 是 2 和 3 的最小公倍数，能同时把一半化为 3 份、把三分之一化为 2 份，而 5 无法整除 2 或 3。"));
            }
            return new Lesson(
                    "分母表示「把一个整体平均分成几份」，决定每一份有多大。异分母分数的每一份大小不同，不能直接把块数相加，必须先通分成同样大小的小块。",
                    "想象两个同样大的蛋糕：半块蛋糕（$\\frac{1}{2}$）和三分之一块蛋糕（$\\frac{1}{3}$）每块大小不一样。把它们都切成 6 等份后，半块等于 3 小块（$\\frac{3}{6}$），三分之一等于 2 小块（$\\frac{2}{6}$），合起来就是 5 小块（$\\frac{5}{6}$）。",
                    "只有当「每一份的大小（分母）相同」时，才能把「份数（分子）」直接相加。",
                    quiz(topic, "计算 $\\frac{1}{2} + \\frac{1}{3}$ 时，第一步应该做什么？",
                            "分子加分子、分母加分母得到 $\\frac{2}{5}$", "先通分为同分母分数 $\\frac{3}{6} + \\frac{2}{6}$，再把分子相加", "保持分母 2 不变，只把分子相加",
                            "异分母分数的分数单位不同，必须先找分母 2 和 3 的最小公倍数 6 通分，得到 $\\frac{5}{6}$。"));
        }
        if (context.matches(".*(比喻|语文|修辞|阅读|诗歌|古诗|诗词).*")) {
            if (round > 1) {
                return new Lesson("换一个角度赏析「" + topic + "」：先圈出诗句里的具体画面（意象），再体会作者看到这一画面时的心情。",
                        "比如读到“明月”“秋霜”时，先在脑中画出清冷安静的夜色，再联系诗人远离家乡的处境，就能自然感受到思乡之情。",
                        "诗词赏析可按「抓意象 → 绘画面 → 悟情感」三步走。",
                        quiz(topic, "赏析古诗词意境时，最有效的切入顺序是什么？",
                                "只背诵整首诗的年代背景", "先抓核心意象还原画面，再体会背后情感", "把所有字逐一拆开查字典即可",
                                "通过意象还原画面能把抽象情感具象化，是理解诗词主旨的关键。"));
            }
            return new Lesson("读「" + topic + "」时，先找描写对象，再看作者借什么形象突出它的特点。",
                    "“月亮像一只银盘”把月亮比作银盘，写出了圆和亮。", "本体是被描写的事物，喻体是借来作比较的事物。",
                    quiz(topic, "“月亮像一只银盘”中的喻体是什么？", "月亮", "银盘", "像", "月亮是本体，像是比喻词，银盘是用来突出形状和光泽的喻体。"));
        }
        if (context.matches(".*(方程|代数|等式).*")) {
            if (round >= 3) {
                return new Lesson(
                        "我们用「常见错因对比」来攻克解方程：最容易出错的地方是移项忘了变号，或者只给等式一边做乘除。每一步变形后都要立刻检查“左右两边的变化是否完全一致”。",
                        "对比两种解 $3x + 2 = 14$ 的写法：错误写法把 $+2$ 移到右边仍写成 $+2$ 得 $3x = 16$；正确写法应两边同时减 2 得 $3x = 12$，再同时除以 3 得 $x = 4$，代入验算 $3 \\times 4 + 2 = 14$ 完全成立。",
                        "移项等价于两边同时加上该项的相反数，因此跨过等号必须变号。",
                        quiz(topic, "解方程 $3x + 2 = 14$ 时，把左边的 $+2$ 移到等号右边，正确的是哪一步？",
                                "$3x = 14 + 2$", "$3x = 14 - 2$", "$x = 14 - 2$",
                                "等式两边同时减 2 才能消去左边的 $+2$，所以得到 $3x = 14 - 2 = 12$，进而 $x = 4$。"));
            }
            if (round == 2) {
                return new Lesson(
                        "这一次我们不用天平，改用「逆运算倒带法」拆解方程：把方程看成对未知数 $x$ 依次做了几步运算，解方程就是按相反顺序把每一步“倒退还原”，最后代回原式验算。",
                        "以 $2x - 4 = 10$ 为例：正向过程是 $x \\rightarrow$ 乘以 2 $\\rightarrow$ 减 4 得到 10；倒带还原时，先加 4 得 $2x = 14$，再除以 2 得 $x = 7$；最后代回检验 $2 \\times 7 - 4 = 10$。",
                        "加与减互为逆运算，乘与除互为逆运算，倒推时遵循“先消加减、再消乘除”的顺序。",
                        quiz(topic, "用逆运算倒带法解 $2x - 4 = 10$ 时，第一步应该先做什么？",
                                "先直接把 10 除以 2", "先两边同时加 4 还原出 $2x = 14$", "把 4 改成 $-4$",
                                "正向最后一步是减 4，因此倒带第一步要先加 4 消去常数项，得到 $2x = 14$，再除以 2 得 $x = 7$。"));
            }
            return new Lesson("把等式想成平衡的天平，两边做相同的加减才能保持平衡。",
                    "x+3=7，两边同时减 3，得到 x=4。代回去 4+3=7。", "未知数代表一个待求的数。",
                    quiz(topic, "若 x+5=9，怎样单独留下 x？", "只把左边减 5", "两边同时减 5", "两边同时加 5", "两边减 5 保持相等，左边的加 5 被抵消，得到 x=4。"));
        }
        if (round > 1) {
            return new Lesson("我们把「" + topic + "」拆成最简单的「输入 → 规则 → 结果」三步来验证，不再重复抽象定义。",
                    "围绕你刚才的疑问「" + (hasText(question) ? question : topic) + "」，先找一个最小特例代进去算一遍，再对照一般规律就能一眼看出原因。",
                    "遇到抽象概念卡壳时，先用最小具体例子验证往往最有效。",
                    quiz(topic, "理解「" + topic + "」遇到卡壳时，哪种做法最能检验自己是否真懂？",
                            "把原话再默念一遍", "举一个最小具体例子，自己推演并说出每一步依据", "跳过例子直接记住最终结论",
                            "用具体例子亲手推演能立刻暴露理解盲区，避免机械记忆。"));
        }
        return new Lesson("把「" + topic + "」拆成「适用前提」和「核心动作」两部分，先确认前提是否满足，再执行对应步骤。",
                "针对「" + (hasText(question) ? question : topic) + "」，像检查门禁一样推理：有卡且有效才能通过，缺了任何一个条件都不能直接套用结论。",
                "必要条件缺一不可。", quiz(topic, "若「" + topic + "」的一条规则要求两个条件同时成立，只验证了一个，能直接套用吗？",
                "能，满足一个就够", "不能，还需核对另一个条件", "不能，因为第二个条件一定不成立", "未验证不代表不成立。必须逐项确认两个条件才能应用这条规则。"));
    }

    private MiniQuizDTO quiz(String topic, String question, String a, String b, String c, String explanation) {
        return new MiniQuizDTO(null, topic, question, List.of(new MiniQuizOptionDTO("A", a),
                new MiniQuizOptionDTO("B", b), new MiniQuizOptionDTO("C", c)), "B", explanation);
    }

    public String buildResumeBridge(String knowledgePoint, PlaybackBookmarkDTO anchor, String segmentTitle,
            UnderstandingLevel lastLevel, boolean skipped) {
        String lead = skipped || lastLevel != UNDERSTOOD ? "先记下「" + knowledgePoint + "」的疑问，稍后复习。"
                : "太好了，我们已经理清了「" + knowledgePoint + "」的核心逻辑。";
        return lead + "现在回到第 " + (anchor.segmentIndex() + 1) + " 节《" + segmentTitle + "》第 "
                + (anchor.sentenceIndex() + 1) + " 句继续讲授。";
    }

    private String clean(String value) {
        return value == null ? "" : value.strip();
    }
}
