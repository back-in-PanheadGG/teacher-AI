package com.teacherai.block3.support;

import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.FrameSummaryDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.model.TranscriptResultDTO;
import com.teacherai.block3.service.IntentRules;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模型适配桩：意图提取按最新发言增量补齐，课时生成引用检索 chunkId；
 * 记录所有 Prompt 以便断言“历史摘要、最近 4 轮、错误清单定向修复”等上下文契约。
 */
public class ScriptedModelAdapterClient implements ModelAdapterClient {

    private static final Pattern DURATION = Pattern.compile("(\\d{1,3})\\s*分钟");
    private static final String PYTHON_PREORDER = """
            def preorder(node):
                if node is None:
                    return
                print(node)
                preorder(node.left)
                preorder(node.right)
            """.strip();

    private final ObjectMapper objectMapper;
    private final AtomicInteger intentCalls = new AtomicInteger();
    private final AtomicInteger generateCalls = new AtomicInteger();
    private final AtomicInteger repairCalls = new AtomicInteger();
    private final AtomicInteger summaryCalls = new AtomicInteger();
    private final AtomicBoolean invalidCitationOnce = new AtomicBoolean(false);
    private final AtomicInteger failRepairCallsRemaining = new AtomicInteger();
    private final List<StructuredPrompt> structuredPrompts = new CopyOnWriteArrayList<>();
    private final List<ChatRequest> chatRequests = new CopyOnWriteArrayList<>();
    private final List<JsonNode> summaryInputs = new CopyOnWriteArrayList<>();

    public ScriptedModelAdapterClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void reset() {
        intentCalls.set(0);
        generateCalls.set(0);
        repairCalls.set(0);
        summaryCalls.set(0);
        invalidCitationOnce.set(false);
        failRepairCallsRemaining.set(0);
        structuredPrompts.clear();
        chatRequests.clear();
        summaryInputs.clear();
    }

    /** 下一次 LESSON_GENERATE 返回一个不存在的引用，用于验证区块 3 自己的引用核验闭环。 */
    public void injectUnknownCitationOnce() {
        invalidCitationOnce.set(true);
    }

    /** 让接下来的 N 次 LESSON_REPAIR 调用抛异常，验证原始校验错误不会在重试时丢失。 */
    public void failNextRepairCalls(int count) {
        failRepairCallsRemaining.set(Math.max(0, count));
    }

    public int intentCalls() {
        return intentCalls.get();
    }

    public int generateCalls() {
        return generateCalls.get();
    }

    public int repairCalls() {
        return repairCalls.get();
    }

    public int summaryCalls() {
        return summaryCalls.get();
    }

    public List<StructuredPrompt> structuredPrompts() {
        return List.copyOf(structuredPrompts);
    }

    public List<StructuredPrompt> promptsForScene(String scene) {
        return structuredPrompts.stream().filter(prompt -> scene.equals(prompt.scene())).toList();
    }

    public List<ChatRequest> chatRequests() {
        return List.copyOf(chatRequests);
    }

    public List<JsonNode> summaryInputs() {
        return List.copyOf(summaryInputs);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T generateStructured(StructuredPrompt request, Class<T> targetType) {
        structuredPrompts.add(request);
        String scene = request.scene() == null ? "" : request.scene();
        try {
            JsonNode input = objectMapper.readTree(request.userPrompt());
            Object result;
            if ("INTENT_EXTRACT".equals(scene) && targetType == IntentSnapshotDTO.class) {
                intentCalls.incrementAndGet();
                result = defaultIntent(input);
            } else if ("LESSON_GENERATE".equals(scene) && targetType == LessonCandidateDTO.class) {
                generateCalls.incrementAndGet();
                LessonCandidateDTO candidate = defaultCandidate(input, false);
                if (invalidCitationOnce.getAndSet(false)) {
                    candidate = withUnknownCitation(candidate);
                }
                result = candidate;
            } else if ("LESSON_REPAIR".equals(scene) && targetType == LessonCandidateDTO.class) {
                repairCalls.incrementAndGet();
                if (failRepairCallsRemaining.getAndUpdate(current -> current > 0 ? current - 1 : 0) > 0) {
                    throw new IllegalStateException("模拟定向修复调用失败");
                }
                result = defaultCandidate(input, true);
            } else {
                result = objectMapper.readValue("{}", targetType);
            }
            return (T) result;
        } catch (RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("测试模型输出构造失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public String chat(ChatRequest request) {
        chatRequests.add(request);
        if (!"HISTORY_SUMMARY".equals(request.scene())) {
            return "[test-chat] 已收到";
        }
        summaryCalls.incrementAndGet();
        try {
            JsonNode input = objectMapper.readTree(request.messages().getFirst().content());
            summaryInputs.add(input);
            int messages = input.path("messages").size();
            return "历史摘要（累计压缩 " + messages + " 条早期消息）：教师已确认二叉树教学意图。";
        } catch (Exception exception) {
            throw new IllegalStateException("测试摘要输入不是合法 JSON", exception);
        }
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        return List.of();
    }

    @Override
    public TranscriptResultDTO transcribeAudio(String localFilePath) {
        return new TranscriptResultDTO("", 0.0, "zh", List.of());
    }

    @Override
    public List<FrameSummaryDTO> analyzeKeyframes(String localMediaPath) {
        return List.of();
    }

    private IntentSnapshotDTO defaultIntent(JsonNode input) {
        IntentSnapshotDTO current = objectMapper.treeToValue(
                input.path("currentIntent"), IntentSnapshotDTO.class
        );
        String text = input.path("latestUserMessage").asString("");

        String topic = current.topic();
        if ((topic == null || topic.isBlank()) && text.contains("二叉树")) {
            topic = "二叉树";
        } else if (text.contains("单链表")) {
            topic = "单链表";
        }

        String audience = current.targetAudience();
        if (text.contains("大二")) {
            audience = "大二计算机专业";
        }

        Integer duration = current.durationMinutes();
        Matcher matcher = DURATION.matcher(text);
        if (matcher.find()) {
            duration = Integer.parseInt(matcher.group(1));
        }

        List<String> keyPoints = new ArrayList<>(current.keyPoints() == null ? List.of() : current.keyPoints());
        if (text.contains("遍历") && !keyPoints.contains("二叉树遍历")) {
            keyPoints.add("二叉树遍历");
        }
        if (text.contains("先序") && !keyPoints.contains("先序遍历")) {
            keyPoints.add("先序遍历");
        }

        boolean needCode = current.needCodeDemo();
        if (text.contains("纯讲义") || text.contains("不需要代码")) {
            needCode = false;
        } else if (text.contains("代码") || text.contains("Python")) {
            needCode = true;
        }

        List<String> bound = new ArrayList<>();
        JsonNode boundNode = input.path("boundMaterialIds");
        if (boundNode.isArray()) {
            boundNode.forEach(node -> bound.add(node.asString()));
        }

        return new IntentSnapshotDTO(
                topic, audience, duration, keyPoints, bound, needCode, List.of(),
                current.priorKnowledge(), current.painPoint(), current.expectedOutcome()
        );
    }

    private LessonCandidateDTO defaultCandidate(JsonNode input, boolean repair) {
        IntentSnapshotDTO intent = objectMapper.treeToValue(input.path("intent"), IntentSnapshotDTO.class);
        List<String> chunkIds = new ArrayList<>();
        JsonNode evidence = input.path("evidence");
        if (evidence.isArray()) {
            evidence.forEach(chunk -> {
                String chunkId = chunk.path("chunkId").asString("");
                if (!chunkId.isBlank()) {
                    chunkIds.add(chunkId);
                }
            });
        }
        String topic = intent.topic() == null || intent.topic().isBlank() ? "未命名课题" : intent.topic();
        List<String> knowledgeCitations = chunkIds.isEmpty() ? List.of() : List.of(chunkIds.getFirst());
        List<LessonBlockDTO> blocks = new ArrayList<>();
        blocks.add(new LessonBlockDTO(
                "blk_intro_01", BlockType.INTRO, "课堂导入",
                "从生活中的情境导入《" + topic + "》，明确本节课的学习任务。", null, List.of()
        ));
        blocks.add(new LessonBlockDTO(
                "blk_kp_01", BlockType.KNOWLEDGE, "核心知识：" + topic,
                "围绕核心知识点展开讲解，并结合课件证据说明关键概念与例子。", null, knowledgeCitations
        ));
        if (intent.needCodeDemo()) {
            blocks.add(new LessonBlockDTO(
                    "blk_code_01", BlockType.CODE, "代码实验：先序遍历",
                    "在第 4 行设置断点，观察先序遍历的访问顺序。",
                    new CodePayloadDTO("python", PYTHON_PREORDER, List.of(4, 5, 6), List.of(), "python demo.py"),
                    List.of(), "03 / 断点实验", "TIP", null, List.of()
            ));
            blocks.add(new LessonBlockDTO(
                    "blk_ex_01", BlockType.EXERCISE, "随堂自测",
                    "选择正确的先序遍历顺序。",
                    null, List.of(), "04 / 随堂自测", null,
                    new ExercisePayloadDTO(
                            "先序遍历的访问顺序是什么？",
                            List.of(new ExerciseOptionDTO("A", "根、左、右"), new ExerciseOptionDTO("B", "左、根、右")),
                            "A", "先序遍历先访问根，再访问左子树与右子树。", "对照代码第 4 行。"
                    ), List.of()
            ));
        }
        blocks.add(new LessonBlockDTO(
                "blk_summary_01", BlockType.SUMMARY, "课堂小结",
                "梳理《" + topic + "》的关键概念，并请学生用自己的话复述。", null, List.of()
        ));
        String titleSuffix = repair ? "（定向修复版）" : "（测试候选课时）";
        return new LessonCandidateDTO(
                topic + " 教学设计" + titleSuffix,
                List.of("能解释" + topic + "的核心概念", "能运用" + topic + "解决一个基础问题"),
                intent.targetAudience(),
                intent.durationMinutes(),
                blocks
        );
    }

    private LessonCandidateDTO withUnknownCitation(LessonCandidateDTO candidate) {
        List<LessonBlockDTO> blocks = candidate.blocks().stream().map(block -> {
            if (block.blockType() != BlockType.KNOWLEDGE) {
                return block;
            }
            return new LessonBlockDTO(
                    block.blockId(), block.blockType(), block.title(), block.markdownContent(),
                    block.codePayload(), List.of("chunk-ghost-999"),
                    block.sectionLabel(), block.calloutType(), block.exercisePayload(), block.terms()
            );
        }).toList();
        return new LessonCandidateDTO(
                candidate.title(), candidate.learningObjectives(),
                candidate.targetAudience(), candidate.durationMinutes(), blocks
        );
    }
}
