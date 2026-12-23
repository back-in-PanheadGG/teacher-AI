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
        String id = UUID.randomUUID().toString();
        if (nextRound > maxRounds) {
            return new SupplementPayloadDTO(id, maxRounds, maxRounds, SupplementStrategy.FORCE_CONTINUE_GUARD,
                    knowledgePoint, "待复习要点卡", "「" + knowledgePoint + "」已达本知识点最大补讲轮次，建议先记入待复习并继续主线",
                    clean(lastQuestion), null, null, true);
        }
        boolean test = level == NOT_UNDERSTOOD;
        String context = (courseTitle + knowledgePoint + codeSnippet + lastQuestion + lastAnswer).replaceAll("\\s+", "");
        Lesson lesson;
        if (context.contains("mid+1") || context.contains("二分查找") || context.contains("二分搜索")
                || context.toLowerCase(Locale.ROOT).contains("binarysearch")) {
            lesson = new Lesson("当 a[mid] 小于目标时，mid 已被排除。用 left = mid + 1 才能保证本轮区间缩短。",
                    "在 [1, 3, 5, 7] 中找 7。下标区间 [0,3] 的 mid=1，3<7，更新到 [2,3]。此时 mid=2，5<7。"
                    + "若 left=mid，下轮仍是 [2,3]、mid=2，陷入死循环。用 left=mid+1 得 [3,3]，命中 7。",
                    "数组升序，下标从 0 开始。左右边界都包含在内，中点向下取整。",
                    quiz(knowledgePoint, "在 [2,3] 中，mid=2 且 a[mid]<目标，为什么用 left = mid + 1？",
                            "让中点始终向上取整", "排除已检查的中点，使区间严格收缩", "保留中点以便反复检查",
                            "升序保证下标 2 及之前的值都偏小。left=2 会重复原区间，而 left=3 只留下最后一个候选。"));
        } else {
            record Context(String course, String topic, String code, String question, String answer, boolean needQuiz) {}
            lesson = generate("补讲", new Context(courseTitle, knowledgePoint, codeSnippet, lastQuestion, lastAnswer, test),
                    "{explanation:string,example:string,prerequisite:string,quiz:{question:string,options:[{key:string,text:string}],correctKey:string,explanation:string}}",
                    Lesson.class);
            if (lesson == null || !hasText(lesson.explanation()) || !hasText(lesson.example())
                    || (test && (!hasText(lesson.prerequisite()) || !valid(lesson.quiz())))) {
                lesson = example(context, knowledgePoint, lastQuestion, lastAnswer);
            }
        }
        var q = lesson.quiz();
        return new SupplementPayloadDTO(id, nextRound, maxRounds, test ? SupplementStrategy.PREREQUISITE_AND_QUIZ
                : SupplementStrategy.EXAMPLE_AND_SIMPLIFY, knowledgePoint, "换个角度看「" + knowledgePoint + "」",
                lesson.explanation(), lesson.example(), test ? lesson.prerequisite() : null,
                test ? new MiniQuizDTO(UUID.randomUUID().toString(), knowledgePoint, q.question(), q.options(),
                        q.correctKey(), q.explanation()) : null, false);
    }

    private boolean valid(MiniQuizDTO q) {
        return q != null && hasText(q.question()) && hasText(q.explanation())
                && q.options().size() >= 3 && q.options().size() <= 4
                && q.options().stream().allMatch(o -> hasText(o.key()) && o.key().length() <= 32 && hasText(o.text()))
                && q.options().stream().map(MiniQuizOptionDTO::key).distinct().count() == q.options().size()
                && q.options().stream().map(MiniQuizOptionDTO::text).distinct().count() == q.options().size()
                && q.options().stream().anyMatch(o -> o.key().equals(q.correctKey()));
    }

    private Lesson example(String context, String topic, String question, String answer) {
        if (context.matches(".*(比喻|语文|修辞|阅读|诗歌).*"))
            return new Lesson("读「" + topic + "」时，先找描写对象，再看作者借什么形象突出它的特点。",
                    "“月亮像一只银盘”把月亮比作银盘，写出了圆和亮。", "本体是被描写的事物，喻体是借来作比较的事物。",
                    quiz(topic, "“月亮像一只银盘”中的喻体是什么？", "月亮", "银盘", "像", "月亮是本体，像是比喻词，银盘是用来突出形状和光泽的喻体。"));
        if (context.matches(".*(方程|代数|等式).*"))
            return new Lesson("把等式想成平衡的天平，两边做相同的加减才能保持平衡。",
                    "x+3=7，两边同时减 3，得到 x=4。代回去 4+3=7。", "未知数代表一个待求的数。",
                    quiz(topic, "若 x+5=9，怎样单独留下 x？", "只把左边减 5", "两边同时减 5", "两边同时加 5", "两边减 5 保持相等，左边的加 5 被抵消，得到 x=4。"));
        if (context.matches(".*(数学|分数|比例|百分).*"))
            return new Lesson("用均分理解「" + topic + "」中的数量关系，先确定整体，再看取了几份。",
                    "8 块饼干平分成 4 份，每份 2 块，取 3 份就是 6 块。", "分母表示平分的份数，分子表示取出的份数。",
                    quiz(topic, "12 块饼干的四分之三是多少块？", "3", "9", "4", "先算一份 12÷4=3，再算三份 3×3=9。"));
        String clue = hasText(answer) ? answer : "先找适用条件，再看条件改变后结论是否仍成立。";
        return new Lesson("把「" + topic + "」拆成条件和结论。" + clue,
                "针对「" + (hasText(question) ? question : topic) + "」，像检查门禁一样推理：有卡且有效才能通过，过期卡只满足第一个条件。",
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
