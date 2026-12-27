package com.teacherai.block1.ai.mock;

import com.teacherai.block1.ai.AiProperties;
import com.teacherai.block1.ai.ModelLogService;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.CodeVariantDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.TermGlossDTO;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.FrameSummaryDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.model.TranscriptResultDTO;
import com.teacherai.contract.model.TranscriptSegmentDTO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 全局 Mock 模型与语音适配器：
 * 当 {@code app.ai.mock=true}（默认开启）时激活，零网络依赖、零 API 费用，返回合法确定性测试数据。
 */
@Service
@ConditionalOnProperty(name = "app.ai.mock", havingValue = "true", matchIfMissing = true)
public class MockModelAdapterClient implements ModelAdapterClient {

    private static final String MOCK_MODEL_NAME = "mock-llm-v1";

    private final AiProperties aiProperties;
    private final ModelLogService modelLogService;
    private final ObjectMapper objectMapper;

    public MockModelAdapterClient(AiProperties aiProperties,
                                  ModelLogService modelLogService,
                                  ObjectMapper objectMapper) {
        this.aiProperties = aiProperties;
        this.modelLogService = modelLogService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String chat(ChatRequest req) {
        long start = System.currentTimeMillis();
        String lastUserMsg = "";
        if (req != null && req.messages() != null && !req.messages().isEmpty()) {
            var last = req.messages().get(req.messages().size() - 1);
            if (last != null && last.content() != null) lastUserMsg = last.content();
        }
        String reply = "[Mock AI] 已收到您的教学备课需求（" + abbreviate(lastUserMsg, 40)
                + "）。建议结合课件中的核心定义与图解案例展开，并安排 10 分钟课堂代码演示互动。";
        modelLogService.recordSuccess(
                req == null ? null : req.projectId(),
                req == null ? "CHAT" : req.scene(),
                MOCK_MODEL_NAME,
                System.currentTimeMillis() - start,
                Math.max(16, lastUserMsg.length())
        );
        return reply;
    }

    @Override
    public String streamChat(ChatRequest request, Consumer<String> onDelta) {
        long start = System.currentTimeMillis();
        String question = "";
        if (request != null && request.messages() != null) {
            for (int i = request.messages().size() - 1; i >= 0; i--) {
                var message = request.messages().get(i);
                if (message != null && "user".equalsIgnoreCase(message.role()) && message.content() != null) {
                    question = message.content().strip();
                    break;
                }
            }
        }
        String scene = request == null || request.scene() == null ? "CHAT" : request.scene();
        String reply = teachingAnswer(scene, question);
        if (reply == null) {
            reply = chat(request); // chat already records the call.
        } else {
            modelLogService.recordSuccess(request.projectId(), scene, MOCK_MODEL_NAME,
                    System.currentTimeMillis() - start, Math.max(16, question.length()));
        }
        if (onDelta != null) {
            for (String clause : reply.split("(?<=[，。！？；\\n])")) {
                onDelta.accept(clause);
            }
        }
        return reply;
    }

    private static String teachingAnswer(String scene, String question) {
        if (question.contains("二分查找") || question.contains("折半查找")
                || question.matches("(?is).*(?<![a-z_])mid(?![a-z_]).*") || question.contains("死循环")) {
            return """
                    **结论** 在升序数组中用闭区间 [left, right] 查找目标，循环条件是 left <= right。
                    **原因** 若 nums[mid] < target，索引不超过 mid 的值都太小，所以令 left = mid + 1。若中点值太大，就令 right = mid - 1。相等时直接返回 mid。
                    **反例** 在 [2, 5] 中找 5，left=0，right=1，向下取整得到 mid=0。写成 left = mid 会重复同一区间，导致死循环。改用 mid+1 后下一轮就能命中下标 1。
                    **前提与复杂度** 数组必须有序。每轮排除约一半候选元素，最坏时间复杂度为 O(log n)，迭代版额外空间为 O(1)。
                    **自检** 每次未命中都要缩小区间，当 left > right 时说明目标不存在。""";
        }
        if (isNonProgramming(question) || question.contains("意象") || question.contains("比喻")
                || question.contains("静夜思") || question.contains("求导")) {
            var example = subjectExample(question);
            return "**要点** " + example.explanation() + "\n**试一试** " + example.question()
                    + "\n**解析** " + example.correct() + "。" + example.reason();
        }
        if (scene.matches("(?i).*(QA|Q_A|TUTOR|答疑).*")) {
            return "请补充原题或课文片段，并标出卡住的步骤。\n可以先列出已知条件和目标，再指出哪一步缺少依据。";
        }
        return null;
    }

    private static final Pattern SUBJECT = Pattern.compile(
            "数学|语文|古诗|诗词|文学|历史|英语|微积分|线性代数|概率|哲学|思政|物理|化学|生物|地理|散文|红楼梦|函数|导数");
    private static final Pattern PROGRAMMING = Pattern.compile(
            "代码|编程|Python|Java|C\\+\\+|算法|数据结构|链表|排序|查找|调试|沙箱|程序|二叉树|线性表", Pattern.CASE_INSENSITIVE);

    private static boolean isNonProgramming(String topic) {
        return topic != null && SUBJECT.matcher(topic).find() && !PROGRAMMING.matcher(topic).find();
    }

    private record Example(String explanation, String question, String correct, String distractor, String reason) {}

    private static Example subjectExample(String topic) {
        if (topic.matches("(?s).*(导数|微积分|求导).*")) {
            return new Example("导数是平均变化率的极限。例如 f(x)=x² 在 x=2 处的差商为 ((2+h)²−4)/h=4+h（h≠0）。",
                    "当 h 趋于 0 时，切线斜率是多少？", "4", "0", "4+h 趋于 4，这就是该点的瞬时变化率。");
        }
        if (topic.contains("线性代数")) {
            return new Example("若一个向量可由其余向量线性表示，这组向量就线性相关。",
                    "(1,2) 与 (2,4) 是否线性相关？", "相关", "无关", "第二个向量是第一个向量的两倍。");
        }
        if (topic.contains("概率")) {
            return new Example("等可能的有限样本空间中，事件概率等于有利结果数除以全部结果数。",
                    "掷一次均匀六面骰子，出现偶数的概率是多少？", "1/2", "1/6", "2、4、6 共占六种结果中的三种。");
        }
        if (topic.contains("二次函数")) {
            return new Example("二次函数可以通过配方找顶点。例如 y=x²−4x+5=(x−2)²+1。",
                    "当 x 为实数时，这个函数的最小值是多少？", "1", "0", "平方项非负，且在 x=2 时为零。");
        }
        if (topic.contains("函数") || topic.contains("数学")) {
            return new Example("函数要求定义域中的每个输入都有唯一的输出。不同输入可以对应相同输出。",
                    "在实数范围内，y=x² 是 x 的函数吗？", "是", "否", "虽然 2 和 −2 的平方都是 4，但每个输入的平方都是唯一的。");
        }
        if (topic.contains("英语")) {
            return new Example("一般现在时的肯定句中，主语为第三人称单数时，实义动词通常加 s 或 es。",
                    "She ___ to school every day. 应填什么？", "goes", "go", "She 是第三人称单数，go 的对应形式是 goes。");
        }
        if (topic.contains("历史")) {
            return new Example("解读史料时，要核对记录者、成文时间与写作目的，并用独立材料交叉验证。",
                    "两篇文章转引同一本日记，能算两份独立证据吗？", "不能", "能", "两者共用同一来源，可能重复相同的偏差。");
        }
        if (topic.contains("红楼梦")) {
            return new Example("《红楼梦》中，林黛玉葬花的动作把惜花之情与对自身命运的感慨联系起来。",
                    "分析葬花情节时，哪种依据更直接？", "人物的动作和诗句", "读者对花色的偏好", "动作和语言能为人物心理的解读提供文本依据。");
        }
        if (topic.contains("比喻")) {
            return new Example("比喻借两种事物的相似之处来描写对象。例如“月亮像银盘”突出了圆润和明亮。",
                    "“他像他哥哥”一定是比喻吗？", "不一定", "一定是", "这句话可能只在比较两个人的相貌。");
        }
        if (topic.contains("散文")) {
            return new Example("分析散文线索时，可以追踪反复出现的事物，比较它在不同段落中承载的情感。",
                    "判断某个物件是否为全文线索，哪条证据更有力？", "它串联了多个场景和情感变化", "它只在标题中出现", "线索要能解释段落之间的联系。");
        }
        if (topic.matches("(?s).*(语文|古诗|诗词|文学|意象|静夜思).*")) {
            return new Example("意象是融入情感的具体形象。读《静夜思》时，把“明月”和“低头思故乡”连起来，才能看出月色引发的思乡之情。",
                    "能否只凭一个“月”字断定诗人思乡？", "不能", "能", "同一意象可传达不同情感，应结合上下文判断。");
        }
        return new Example("研究「" + topic + "」时，先区分观察到的事实与对事实的解释，再检查证据。",
                "仅凭两个现象同时出现，能确定因果关系吗？", "不能", "能", "两者可能受到同一个因素的影响。");
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T generateStructured(StructuredPrompt req, Class<T> targetType) {
        long start = System.currentTimeMillis();
        Object result;
        if (targetType == IntentSnapshotDTO.class) {
            result = req != null && "INTENT_EXTRACT".equals(req.scene())
                    ? extractDemoIntent(objectMapper.readTree(req.userPrompt()))
                    : new IntentSnapshotDTO(
                    "数据结构：单链表的基本操作",
                    "大二计算机专业本科生",
                    45,
                    List.of("单链表结点结构与头指针", "头插法与尾插法", "链表按位查找与删除的时间复杂度"),
                    List.of("mat-demo-001"),
                    true,
                    List.of()
            );
        } else if (targetType == LessonCandidateDTO.class) {
            result = buildMockLessonCandidate(req);
        } else if (req != null && "LESSON_PATCH".equals(req.scene())) {
            var input = objectMapper.readTree(req.userPrompt());
            var block = objectMapper.treeToValue(input.path("block"), LessonBlockDTO.class);
            String rewritten = (block.markdownContent() == null ? "" : block.markdownContent())
                    + "\n\n[Mock AI] " + input.path("instruction").asString();
            if (targetType == LessonBlockDTO.class) {
                result = new LessonBlockDTO(block.blockId(), block.blockType(), block.title(),
                        rewritten, block.codePayload(), block.citedChunkIds());
            } else {
                var node = objectMapper.createObjectNode();
                node.put("markdownContent", rewritten);
                node.putNull("suggestedTitle");
                node.putNull("consistencyNote");
                result = objectMapper.treeToValue(node, targetType);
            }
        } else if (targetType == LessonBlockDTO.class) {
            result = new LessonBlockDTO(
                    "blk_kp_01",
                    BlockType.KNOWLEDGE,
                    "单链表核心原理（AI 补丁优化版）",
                    "### 单链表存储特点\n- 物理存储非连续，通过 `next` 指针串联逻辑顺序\n- 插入和删除只需修改指针指向，时间复杂度 $O(1)$（定位后）\n- 引用证据：`[chunk-demo-01]`",
                    null,
                    List.of("chunk-demo-01")
            );
        } else if (Map.class.isAssignableFrom(targetType)) {
            result = Map.of("mock", true, "scene", req == null ? "STRUCTURED" : String.valueOf(req.scene()));
        } else {
            result = objectMapper.readValue("{}", targetType);
        }

        modelLogService.recordSuccess(
                req == null ? null : req.projectId(),
                req == null ? "STRUCTURED" : req.scene(),
                MOCK_MODEL_NAME,
                System.currentTimeMillis() - start,
                64
        );
        return (T) result;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        long start = System.currentTimeMillis();
        int dim = Math.max(8, aiProperties.getMockEmbeddingDim());
        List<float[]> vectors = new ArrayList<>();
        if (texts != null) {
            for (String text : texts) {
                vectors.add(deterministicVector(text == null ? "" : text, dim));
            }
        }
        modelLogService.recordSuccess(null, "EMBED", "mock-embedding-" + dim + "d",
                System.currentTimeMillis() - start, texts == null ? 0 : texts.size() * 12);
        return vectors;
    }

    @Override
    public TranscriptResultDTO transcribeAudio(String localFilePath) {
        long start = System.currentTimeMillis();
        String preset = "帮我备一节大二计算机专业的数据结构单链表课，课时45分钟，重点讲解单链表的结点定义、插入与删除操作，并附带一个Python互动代码示例。";
        TranscriptResultDTO dto = new TranscriptResultDTO(
                preset,
                14.6,
                "zh",
                List.of(
                        new TranscriptSegmentDTO(0.0, 6.2, "帮我备一节大二计算机专业的数据结构单链表课，课时45分钟，"),
                        new TranscriptSegmentDTO(6.2, 14.6, "重点讲解单链表的结点定义、插入与删除操作，并附带一个Python互动代码示例。")
                )
        );
        modelLogService.recordSuccess(null, "ASR", "mock-whisper-v1", System.currentTimeMillis() - start, 0);
        return dto;
    }

    @Override
    public List<FrameSummaryDTO> analyzeKeyframes(String localMediaPath) {
        long start = System.currentTimeMillis();
        List<FrameSummaryDTO> frames = List.of(
                new FrameSummaryDTO("00:00:15", "板书展示了单链表结点 data 域与 next 指针域的结构示意图", "struct Node { int data; Node* next; }"),
                new FrameSummaryDTO("00:02:10", "演示在结点 p 后插入新结点 s 时必须先改 s->next 再改 p->next，避免断链", "s->next = p->next; p->next = s;")
        );
        modelLogService.recordSuccess(null, "VISION", "mock-vision-v1", System.currentTimeMillis() - start, 0);
        return frames;
    }

    /** Read the same wizard fields as the UI and retain earlier answers for follow-up turns. */
    private IntentSnapshotDTO extractDemoIntent(JsonNode context) {
        var draft = objectMapper.createObjectNode().put("needCodeDemo", false);
        if (context.path("currentIntent") instanceof tools.jackson.databind.node.ObjectNode current) {
            draft.setAll(current);
        }
        IntentSnapshotDTO previous = objectMapper.treeToValue(draft, IntentSnapshotDTO.class);
        String text = context.path("latestUserMessage").asString("").strip();
        Map<String, String> fields = new java.util.HashMap<>();
        text.lines().forEach(line -> {
            int split = line.indexOf('：');
            if (split > 0) fields.put(line.substring(0, split).strip(), line.substring(split + 1).strip());
        });
        String topic = fields.get("课题");
        if (topic == null) {
            topic = previous.topic();
            if (text.contains("二分查找")) topic = "二分查找";
            else if (text.contains("二叉树")) topic = text.contains("遍历") ? "二叉树遍历" : "二叉树";
            else if (text.contains("线性表对比")) topic = "线性表对比";
            else if (text.contains("单链表")) topic = "单链表的基本操作";
            else if (topic == null || (fields.isEmpty() && isNonProgramming(text))) {
                topic = text.lines().findFirst().orElse("");
            }
        }
        String audience = fields.get("授课对象");
        if (audience == null) {
            audience = previous.targetAudience();
            if (text.contains("高中")) audience = "高中学生";
            else if (text.contains("大二") || text.contains("本科")) audience = "本科二年级学生";
            else if (text.contains("大一")) audience = "本科一年级学生";
        }
        Integer duration = previous.durationMinutes();
        var minutes = Pattern.compile("(?<!\\d)(\\d{1,6})\\s*(?:分钟|min)")
                .matcher(fields.getOrDefault("课时时长", text));
        if (minutes.find()) duration = Integer.parseInt(minutes.group(1));
        String lab = fields.getOrDefault("课堂实验", text);
        boolean binary = topic.contains("二分查找");
        boolean needCode = (previous.needCodeDemo() && !isNonProgramming(topic))
                || (binary && !topic.equals(previous.topic()))
                || lab.contains("代码") || lab.contains("调试")
                || (fields.containsKey("课堂实验") && lab.matches(".*(开启|启用|需要|是).*"))
                || lab.toLowerCase(java.util.Locale.ROOT).contains("python");
        if (lab.matches("(?is).*(纯讲义|(?:无需|不用|不需要|不要|无|关闭|不开启)\\s*(?:互动|课堂|Python)?\\s*(?:代码|实验|调试)).*")
                || (fields.containsKey("课堂实验") && lab.matches("(?:否|关闭|不需要|不开启|无)[。！]?"))) {
            needCode = false;
        }
        List<String> points = binary ? List.of("有序数组与闭区间", "中点比较与边界更新", "死循环排查")
                : topic.isBlank() ? List.of() : List.of(topic + "的核心概念", topic + "的应用实例");
        return new IntentSnapshotDTO(topic, audience, duration, points, List.of(), needCode, List.of(),
                fields.get("学生起点"), fields.get("课堂易错点"), fields.get("预期学习成果"));
    }

    private LessonCandidateDTO buildMockLessonCandidate(StructuredPrompt req) {
        if (req == null || (!"LESSON_GENERATE".equals(req.scene()) && !"LESSON_REPAIR".equals(req.scene()))) {
            return buildMockLessonCandidate("数据结构：单链表原理与操作", "大二计算机专业本科生", 45, true, List.of(),
                    null, null, null, null);
        }
        JsonNode context = objectMapper.readTree(req.userPrompt());
        IntentSnapshotDTO intent = objectMapper.treeToValue(context.get("intent"), IntentSnapshotDTO.class);
        List<EvidenceChunkDTO> evidence = new ArrayList<>();
        JsonNode evidenceNode = context.get("evidence");
        if (evidenceNode != null && evidenceNode.isArray()) {
            for (JsonNode chunk : evidenceNode) {
                evidence.add(objectMapper.treeToValue(chunk, EvidenceChunkDTO.class));
            }
        }
        int duration = intent.durationMinutes() == null || intent.durationMinutes() <= 0 ? 45 : intent.durationMinutes();
        return buildMockLessonCandidate(intent.topic(), intent.targetAudience(), duration,
                intent.needCodeDemo(), evidence, intent.priorKnowledge(), intent.painPoint(),
                intent.expectedOutcome(), intent.needExercise());
    }

    private LessonCandidateDTO buildMockLessonCandidate(String topic, String audience, int duration,
                                                        boolean needCodeDemo, List<EvidenceChunkDTO> evidence,
                                                        String priorKnowledge, String painPoint,
                                                        String expectedOutcome, Boolean needExercise) {
        boolean binary = topic != null && topic.contains("二分查找");
        if (binary || (isNonProgramming(topic) && !needCodeDemo)) {
            return exampleLesson(topic, audience, duration, binary, needCodeDemo, evidence);
        }
        String pythonCode = """
                class Node:
                    def __init__(self, val, nxt=None):
                        self.val = val
                        self.next = nxt

                head = Node(10, Node(20, Node(30)))
                curr = head
                total = 0
                while curr is not None:
                    total += curr.val
                    print("visit:", curr.val, "total:", total)
                    curr = curr.next
                print("done, sum =", total)
                """;
        TermGlossDTO accumulator = new TermGlossDTO("累加器", "保存遍历中已处理元素的累计值。",
                "像记账本的当前余额，每记一笔都在原余额上加。");
        CodeVariantDTO replaceTotal = new CodeVariantDTO(
                "replace-total", "覆盖总和",
                "第 10 行把累加改为赋值。",
                pythonCode.replace("total += curr.val", "total = curr.val"),
                List.of(10),
                "基准代码输出 60。改为覆盖后，只会保留最后一个结点的值 30。");
        boolean linkedListTopic = topic != null && topic.contains("链表");
        var objectives = new ArrayList<>(linkedListTopic
                ? List.of("掌握单链表结点的逻辑结构与存储特征", "理解插入和删除时的指针修改顺序")
                : List.of("归纳「" + topic + "」的核心概念", "尝试将所学应用于一个实例"));
        List<LessonBlockDTO> blocks = new ArrayList<>();
        blocks.add(new LessonBlockDTO("blk_intro_01", BlockType.INTRO,
                linkedListTopic ? "一、课堂导入：从数组扩容痛点引出链表" : "一、课堂导入：" + topic,
                linkedListTopic
                        ? "顺序表在中间插入或删除需要搬移元素。本节课比较顺序表和单链表的存储方式。"
                        : "从一个贴近" + audience + "的实例引出课题。这是一份 Mock 教学框架，具体讲解和案例需备课时补充。",
                null, List.of()));
        String knowledge = linkedListTopic
                ? "每个结点由数据域 `val` 与后继指针域 `next` 构成。插入新结点 `s` 到 `p` 之后时，先执行 `s.next = p.next`，再执行 `p.next = s`。"
                : "选取核心概念，依次介绍定义、适用条件和例子。";
        blocks.add(knowledgeBlock(
                linkedListTopic ? "二、核心讲授：单链表结点定义与插删指针顺序" : "二、核心讲授：" + topic,
                knowledge, evidence));
        if (needCodeDemo) {
            objectives.add("能够通过断点调试观察遍历中的累加过程");
            blocks.add(new LessonBlockDTO("blk_code_01", BlockType.CODE,
                    linkedListTopic ? "三、课堂代码互动：单链表遍历求和" : "三、Python 调试示例：单链表遍历求和",
                    (linkedListTopic ? "" : "Mock 使用固定的单链表示例演示调试流程。")
                            + "在第 10 行暂停，单步观察累加器 `total` 如何保留之前的求和结果。",
                    new CodePayloadDTO("python", pythonCode, List.of(10, 13), List.of(replaceTotal), "python demo.py"),
                    List.of(), "03 / 断点实验", "TIP", null, List.of(accumulator)));
            blocks.add(new LessonBlockDTO("blk_predict_01", BlockType.EXERCISE, "预测遍历输出",
                    "先根据基准代码和变体预测输出，再用断点验证。",
                    null, List.of(), "04 / 预测自测", null,
                    new ExercisePayloadDTO("把第 10 行改为普通赋值时，程序输出的总和是多少？",
                            List.of(new ExerciseOptionDTO("A", "60"), new ExerciseOptionDTO("B", "30")),
                            "B", "每次迭代都会覆盖 total，最后只剩下结点 30 的值。", "对照代码第 10 行。"),
                    List.of()));
        } else if (Boolean.TRUE.equals(needExercise)) {
            blocks.add(new LessonBlockDTO("blk_exercise_01", BlockType.EXERCISE, "随堂理解自测",
                    "结合本节核心概念完成随堂检测" + (painPoint != null && !painPoint.isBlank() ? "（重点辨析：" + painPoint + "）" : "。"),
                    null, List.of(), "03 / 随堂练习", null,
                    new ExercisePayloadDTO("关于「" + topic + "」，下列理解最准确的是？",
                            List.of(new ExerciseOptionDTO("A", "抓住核心概念与适用条件，结合例题分步验证"),
                                    new ExerciseOptionDTO("B", "直接套用结论而忽略前提与边界条件")),
                            "A", "理解概念前提与核心步骤才能避免常见易错点。", "回看核心讲授与易错点辨析。"),
                    List.of()));
        }
        String extraNote = "";
        if (priorKnowledge != null && !priorKnowledge.isBlank()) {
            extraNote += "\n\n- 学情衔接：" + priorKnowledge;
        }
        if (painPoint != null && !painPoint.isBlank()) {
            extraNote += "\n- 易错点提醒：" + painPoint;
        }
        if (expectedOutcome != null && !expectedOutcome.isBlank()) {
            extraNote += "\n- 预期达成：" + expectedOutcome;
        }
        blocks.add(new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "课堂小结与思考题",
                (linkedListTopic
                        ? "若颠倒插入时两行指针赋值语句的顺序，会发生什么？"
                        : "用自己的话复述「" + topic + "」的核心概念，并给出一个应用场景。") + extraNote,
                null, List.of()));
        return new LessonCandidateDTO(topic + "（" + duration + " 分钟教案）", objectives, audience, duration, blocks);
    }

    private static LessonBlockDTO knowledgeBlock(String title, String knowledge, List<EvidenceChunkDTO> evidence) {
        if (!evidence.isEmpty()) {
            StringBuilder reference = new StringBuilder(knowledge).append("\n\n### 检索到的课件片段\n");
            for (EvidenceChunkDTO chunk : evidence) {
                reference.append("\n> ").append(chunk.content().replace("\n", "\n> ")).append("\n");
            }
            knowledge = reference.toString();
        }
        return new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, title, knowledge, null,
                evidence.stream().map(EvidenceChunkDTO::chunkId).distinct().toList());
    }

    private static LessonCandidateDTO exampleLesson(String topic, String audience, int duration, boolean binary,
                                                     boolean needCode, List<EvidenceChunkDTO> evidence) {
        Example example = binary ? new Example(
                "在升序数组的闭区间 [left, right] 内比较中点值。若偏小，令 left = mid + 1；若偏大，令 right = mid - 1。相等时返回下标，区间为空时返回 -1。",
                "在 [2, 5] 中查找 5，首次比较后 left 应等于几？", "1", "0",
                "下标 0 的值 2 太小，保留它会让区间不变，导致死循环。") : subjectExample(topic);
        List<LessonBlockDTO> blocks = new ArrayList<>();
        blocks.add(new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "导入：" + topic,
                example.question() + "先独立预测，再说出你的依据。", null, List.of()));
        blocks.add(knowledgeBlock("核心讲授：" + topic, example.explanation(), evidence));
        if (binary && needCode) blocks.add(binarySearchLab());
        blocks.add(new LessonBlockDTO("blk_predict_01", BlockType.EXERCISE, "检验预测",
                example.question(), null, List.of(), "课堂自测", null,
                new ExercisePayloadDTO(example.question(),
                        List.of(new ExerciseOptionDTO("A", example.correct()), new ExerciseOptionDTO("B", example.distractor())),
                        "A", example.reason(), "回顾核心讲授中的判断条件。"), List.of()));
        blocks.add(new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "课堂小结",
                example.reason() + "请再举一个例子说明「" + topic + "」中的这一规律。", null, List.of()));
        return new LessonCandidateDTO(topic + "（" + duration + " 分钟教案）",
                List.of("解释「" + topic + "」的关键概念", "用实例验证判断并说明依据"), audience, duration, blocks);
    }

    private static LessonBlockDTO binarySearchLab() {
        String code = """
                def binary_search(nums, target):
                    left, right = 0, len(nums) - 1
                    while left <= right:
                        mid = (left + right) // 2
                        if nums[mid] == target:
                            return mid
                        if nums[mid] < target:
                            left = mid + 1
                        else:
                            right = mid - 1
                    return -1

                print(binary_search([2, 5], 5))
                """;
        CodeVariantDTO variant = new CodeVariantDTO("keep-mid", "left = mid 死循环实验",
                "第 8 行保留已经排除的中点。", code.replace("left = mid + 1", "left = mid"), List.of(8),
                "基准输出 1。变体中 left 和 mid 始终为 0，区间 [0, 1] 重复，请单步观察两轮后停止。");
        return new LessonBlockDTO("blk_code_01", BlockType.CODE, "二分查找：边界对照实验",
                "在第 4、8、10 行设置断点，记录每轮左右边界。变体会死循环，请单步执行两轮后停止。",
                new CodePayloadDTO("python", code, List.of(4, 8, 10), List.of(variant), "python demo.py"),
                List.of(), "断点实验", "TIP", null,
                List.of(new TermGlossDTO("闭区间", "左右端点都是候选下标。", "[0, 1] 包含两个下标。"),
                        new TermGlossDTO("中点 mid", "左右下标平均值向下取整。", "0 和 1 的中点下标取 0。")));
    }

    private float[] deterministicVector(String text, int dim) {
        float[] vec = new float[dim];
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0) {
            vec[0] = 1.0f;
            return vec;
        }
        for (int i = 0; i < bytes.length; i++) {
            int idx = Math.floorMod((bytes[i] & 0xFF) * 31 + i * 17, dim);
            vec[idx] += 1.0f;
        }
        double norm = 0.0;
        for (float v : vec) {
            norm += v * v;
        }
        norm = Math.sqrt(norm);
        if (norm > 0) {
            for (int i = 0; i < dim; i++) {
                vec[i] = (float) (vec[i] / norm);
            }
        }
        return vec;
    }

    private String abbreviate(String s, int max) {
        if (s == null || s.isBlank()) {
            return "默认备课主题";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
