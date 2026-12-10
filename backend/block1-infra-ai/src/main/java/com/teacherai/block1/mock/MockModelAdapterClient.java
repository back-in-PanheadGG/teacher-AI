package com.teacherai.block1.mock;

import com.teacherai.block1.config.AiProperties;
import com.teacherai.block1.service.ModelLogService;
import com.teacherai.contract.chat.IntentSnapshotDTO;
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
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 全局 Mock 模型与语音适配器：
 * 当 app.ai.mock=true（默认开启）时激活，零网络依赖、零 API 费用，返回合法测试数据。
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
            lastUserMsg = req.messages().get(req.messages().size() - 1).content();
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
    @SuppressWarnings("unchecked")
    public <T> T generateStructured(StructuredPrompt req, Class<T> targetType) {
        long start = System.currentTimeMillis();
        Object result;
        if (targetType == IntentSnapshotDTO.class) {
            result = new IntentSnapshotDTO(
                    "数据结构：单链表的基本操作",
                    "大二计算机专业本科生",
                    45,
                    List.of("单链表结点结构与头指针", "头插法与尾插法", "链表按位查找与删除的时间复杂度"),
                    List.of("mat-demo-001"),
                    true,
                    List.of()
            );
        } else if (targetType == LessonCandidateDTO.class) {
            result = buildMockLessonCandidate();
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

    private LessonCandidateDTO buildMockLessonCandidate() {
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
        return new LessonCandidateDTO(
                "数据结构：单链表原理与操作（45 分钟教案）",
                List.of("掌握单链表结点的逻辑结构与存储特征", "理解插入和删除时的指针修改顺序", "能够通过断点调试观察链表遍历过程"),
                "大二计算机专业本科生",
                45,
                List.of(
                        new LessonBlockDTO(
                                "blk_intro_01",
                                BlockType.INTRO,
                                "一、课堂导入：从数组扩容痛点引出链表",
                                "顺序表在中间插入/删除需要大量搬移元素（时间复杂度 O(n)）。本节课通过单链表解决动态内存与高效插删问题。",
                                null,
                                List.of("chunk-demo-01")
                        ),
                        new LessonBlockDTO(
                                "blk_kp_01",
                                BlockType.KNOWLEDGE,
                                "二、核心讲授：单链表结点定义与插删指针顺序",
                                "每个结点由数据域 `val` 与后继指针域 `next` 构成。插入新结点 `s` 到 `p` 之后时，务必先执行 `s.next = p.next`，再执行 `p.next = s`。",
                                null,
                                List.of("chunk-demo-01", "chunk-demo-02")
                        ),
                        new LessonBlockDTO(
                                "blk_code_01",
                                BlockType.CODE,
                                "三、课堂代码互动：单链表遍历求和",
                                "在第 10 行暂停，单步观察累加器 `total` 如何保留之前的求和结果。",
                                new CodePayloadDTO("python", pythonCode, List.of(10, 13),
                                        List.of(replaceTotal), "python demo.py"),
                                List.of("chunk-demo-03"), "03 / 断点实验", "TIP", null, List.of(accumulator)
                        ),
                        new LessonBlockDTO(
                                "blk_predict_01",
                                BlockType.EXERCISE,
                                "预测遍历输出",
                                "先根据基准代码和变体预测输出，再用断点验证。",
                                null,
                                List.of(), "04 / 预测自测", null,
                                new ExercisePayloadDTO("把第 10 行改为普通赋值时，程序输出的总和是多少？",
                                        List.of(new ExerciseOptionDTO("A", "60"), new ExerciseOptionDTO("B", "30")),
                                        "B", "每次迭代都会覆盖 total，最后只剩下结点 30 的值。", "对照代码第 10 行。"),
                                List.of()
                        ),
                        new LessonBlockDTO(
                                "blk_summary_01",
                                BlockType.SUMMARY,
                                "四、课堂小结与思考题",
                                "1. 思考：若颠倒插入两行指针赋值语句会发生什么？\n2. 课后练习：实现带头结点的单链表反转函数。",
                                null,
                                List.of("chunk-demo-02")
                        )
                )
        );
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
