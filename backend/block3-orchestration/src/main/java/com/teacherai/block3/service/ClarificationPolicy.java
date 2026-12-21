package com.teacherai.block3.service;

import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.chat.SessionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 缺项主动澄清与确认提示。只向教师提出 1~2 个短问题，其他缺项用一句话附带说明。
 */
public final class ClarificationPolicy {

    private static final Map<String, String> QUESTIONS = Map.of(
            IntentRules.TOPIC, "这节课的课题名称是什么？",
            IntentRules.TARGET_AUDIENCE, "授课对象是哪个学段或专业？",
            IntentRules.DURATION_MINUTES, "计划安排多少分钟的课时？",
            IntentRules.KEY_POINTS, "希望重点讲解哪些知识点？"
    );

    private static final Map<String, String> LABELS = Map.of(
            IntentRules.TOPIC, "课题",
            IntentRules.TARGET_AUDIENCE, "授课对象",
            IntentRules.DURATION_MINUTES, "课时时长",
            IntentRules.KEY_POINTS, "核心知识点"
    );

    private ClarificationPolicy() {
    }

    public static String buildReply(IntentSnapshotDTO intent,
                                    List<String> missingFields,
                                    SessionStatus sessionStatus) {
        List<String> missing = missingFields == null ? List.of() : missingFields;
        if (sessionStatus == SessionStatus.GENERATING) {
            String prefix = "已记录本轮补充。当前有课时正在生成，已冻结的意图快照不会被本次修改影响。";
            if (missing.isEmpty()) {
                return prefix + "生成完成后，可基于最新草稿继续确认。";
            }
            return prefix + " 后续草稿还需补充：" + String.join("、", labels(missing)) + "。"
                    + buildQuestions(missing, true);
        }

        if (missing.isEmpty()) {
            return "教学意图已齐备：课题《" + intent.topic() + "》，面向" + intent.targetAudience()
                    + "，课时 " + intent.durationMinutes() + " 分钟，核心知识点："
                    + String.join("、", intent.keyPoints())
                    + "。请核对后点击「确认生成课时」启动异步编排。";
        }
        return buildQuestions(missing, false);
    }

    private static String buildQuestions(List<String> missing, boolean prefixOnly) {
        List<String> questions = new ArrayList<>();
        List<String> extraLabels = new ArrayList<>();
        for (String field : missing) {
            String question = QUESTIONS.get(field);
            if (question == null) {
                continue;
            }
            if (questions.size() < 2) {
                questions.add(question);
            } else {
                extraLabels.add(LABELS.getOrDefault(field, field));
            }
        }
        if (questions.isEmpty()) {
            return "请继续补充教学意图中缺失的信息。";
        }
        StringBuilder reply = new StringBuilder();
        if (!prefixOnly) {
            reply.append("为了更准确地编排课时，还需要确认：");
        } else {
            reply.append(" 请补充：");
        }
        reply.append(String.join(" ", questions));
        if (!extraLabels.isEmpty()) {
            reply.append(" 同时请一并说明").append(String.join("、", extraLabels)).append("。");
        }
        return reply.toString();
    }

    private static List<String> labels(List<String> missing) {
        List<String> labels = new ArrayList<>();
        for (String field : missing) {
            labels.add(LABELS.getOrDefault(field, field));
        }
        return labels;
    }
}
