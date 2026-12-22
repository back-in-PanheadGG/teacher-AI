package com.teacherai.block1.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.model.StructuredPrompt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** B1（向量客户端解耦与本地双语向量引擎）与 B3（结构化输出契约稳定性）回归测试。 */
class OpenAiCompatibleModelAdapterClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void tearDown() {
        servers.forEach(s -> s.stop(0));
        servers.clear();
    }

    @Test
    void autoModeWithoutSeparateEmbeddingUrlUsesLocalSemanticVectorsAndNeverCallsChatEmbeddings() throws Exception {
        AtomicInteger chatEmbedCalls = new AtomicInteger();
        HttpServer chatServer = startServer(exchange -> {
            if ("/v1/embeddings".equals(exchange.getRequestURI().getPath())) {
                chatEmbedCalls.incrementAndGet();
                respond(exchange, 404, "{\"error\":\"Not Found\"}");
            } else {
                respond(exchange, 200, "{}");
            }
        });

        AiProperties props = baseProps("http://127.0.0.1:" + chatServer.getAddress().getPort() + "/v1");
        props.getEmbedding().setProvider("auto");
        props.getEmbedding().setBaseUrl("");
        props.getEmbedding().setLocalDimension(256);

        var client = new OpenAiCompatibleModelAdapterClient(props, mock(ModelLogService.class), objectMapper);
        assertThat(client.resolvedEmbeddingProvider()).isEqualTo("local");

        List<float[]> vectors = client.embed(List.of(
                "二分查找要求序列按非降序排列，闭区间 [left, right] 循环条件为 left <= right，未找到返回 -1。",
                "二分查找循环边界与未找到时的返回值",
                "二次函数图像、顶点坐标与对称轴公式"
        ));

        assertThat(chatEmbedCalls.get()).isZero();
        assertThat(vectors).hasSize(3);
        assertThat(vectors.get(0)).hasSize(256);
        double relatedSim = cosine(vectors.get(0), vectors.get(1));
        double unrelatedSim = cosine(vectors.get(0), vectors.get(2));
        assertThat(relatedSim).isGreaterThan(0.20);
        assertThat(unrelatedSim).isLessThan(0.10);
        assertThat(relatedSim).isGreaterThan(unrelatedSim + 0.15);
    }

    @Test
    void separateEmbeddingEndpointUsesOwnClientAndCredentials() throws Exception {
        List<String> embedAuthHeaders = new CopyOnWriteArrayList<>();
        List<String> embedBodies = new CopyOnWriteArrayList<>();

        HttpServer chatServer = startServer(exchange -> respond(exchange, 404, "{\"error\":\"chat has no embeddings\"}"));
        HttpServer embedServer = startServer(exchange -> {
            embedAuthHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
            embedBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, """
                    {"data":[{"embedding":[0.6,0.8]}],"usage":{"prompt_tokens":5}}
                    """);
        });

        AiProperties props = baseProps("http://127.0.0.1:" + chatServer.getAddress().getPort() + "/v1");
        props.setApiKey("chat-secret-key");
        props.getEmbedding().setProvider("auto");
        props.getEmbedding().setBaseUrl("http://127.0.0.1:" + embedServer.getAddress().getPort() + "/v1");
        props.getEmbedding().setApiKey("embed-only-key");
        props.getEmbedding().setModel("bge-m3");

        var client = new OpenAiCompatibleModelAdapterClient(props, mock(ModelLogService.class), objectMapper);
        assertThat(client.resolvedEmbeddingProvider()).isEqualTo("openai-compatible");

        List<float[]> vectors = client.embed(List.of("二分查找"));
        assertThat(vectors).hasSize(1);
        assertThat(vectors.get(0)).containsExactly(0.6f, 0.8f);
        assertThat(embedAuthHeaders).containsExactly("Bearer embed-only-key");
        assertThat(embedBodies.get(0)).contains("\"model\":\"bge-m3\"");
    }

    @Test
    void structuredGenerationRetriesOnStartArrayAndTruncatedOutputAndUsesLessonTokenBudget() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        List<JsonNode> capturedRequests = new CopyOnWriteArrayList<>();

        String validLessonJson = """
                {
                  "title": "二分查找：循环边界与返回值",
                  "learningObjectives": ["掌握闭区间循环条件", "理解未找到返回 -1"],
                  "targetAudience": "大二学生",
                  "durationMinutes": 30,
                  "blocks": [
                    {"blockId":"blk_intro_01","blockType":"INTRO","title":"导入","markdownContent":"导入内容","citedChunkIds":[]},
                    {"blockId":"blk_kp_01","blockType":"KNOWLEDGE","title":"循环边界","markdownContent":"闭区间 `left <= right`","citedChunkIds":[]},
                    {"blockId":"blk_summary_01","blockType":"SUMMARY","title":"总结","markdownContent":"小结","citedChunkIds":[]}
                  ]
                }
                """;

        HttpServer chatServer = startServer(exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedRequests.add(objectMapper.readTree(reqBody));
            int n = attempts.incrementAndGet();
            if (n == 1) {
                // 模拟首次输出顶层数组 START_ARRAY（严禁静默取第一个元素）
                String payload = objectMapper.writeValueAsString(java.util.Map.of(
                        "choices", List.of(java.util.Map.of(
                                "finish_reason", "stop",
                                "message", java.util.Map.of("content", "[" + validLessonJson + "]")
                        )),
                        "usage", java.util.Map.of("prompt_tokens", 100, "completion_tokens", 200)
                ));
                respond(exchange, 200, payload);
            } else if (n == 2) {
                // 模拟第二次输出被截断 finish_reason=length
                String payload = objectMapper.writeValueAsString(java.util.Map.of(
                        "choices", List.of(java.util.Map.of(
                                "finish_reason", "length",
                                "message", java.util.Map.of("content", "{\"title\":\"二分查找\",\"blocks\":[{\"blockId\":\"b1\"")
                        )),
                        "usage", java.util.Map.of("prompt_tokens", 120, "completion_tokens", 4096)
                ));
                respond(exchange, 200, payload);
            } else {
                // 第三次返回合法对象
                String payload = objectMapper.writeValueAsString(java.util.Map.of(
                        "choices", List.of(java.util.Map.of(
                                "finish_reason", "stop",
                                "message", java.util.Map.of("content", validLessonJson)
                        )),
                        "usage", java.util.Map.of("prompt_tokens", 130, "completion_tokens", 350)
                ));
                respond(exchange, 200, payload);
            }
        });

        AiProperties props = baseProps("http://127.0.0.1:" + chatServer.getAddress().getPort() + "/v1");
        props.setLessonMaxTokens(8192);
        props.setStructuredMaxRetries(2);
        var client = new OpenAiCompatibleModelAdapterClient(props, mock(ModelLogService.class), objectMapper);

        LessonCandidateDTO result = client.generateStructured(
                StructuredPrompt.of("proj-1", "LESSON_GENERATE", "生成课时", "{\"topic\":\"二分查找\"}", "{}"),
                LessonCandidateDTO.class
        );

        assertThat(attempts.get()).isEqualTo(3);
        assertThat(result.title()).isEqualTo("二分查找：循环边界与返回值");
        assertThat(result.blocks()).hasSize(3);
        // 核实请求启用了 json_object 约束和 8192 token 预算
        assertThat(capturedRequests.get(0).path("max_tokens").asInt()).isEqualTo(8192);
        assertThat(capturedRequests.get(0).path("response_format").path("type").asString()).isEqualTo("json_object");
        // 第二次重试 Prompt 明确指出了根节点类型错误；第三次指出了截断
        assertThat(capturedRequests.get(1).path("messages").get(1).path("content").asString()).contains("根节点类型错误");
        assertThat(capturedRequests.get(2).path("messages").get(1).path("content").asString()).contains("截断");
    }

    @Test
    void structuredGenerationFallsBackWhenUpstreamRejectsResponseFormat() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer chatServer = startServer(exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int n = calls.incrementAndGet();
            if (n == 1 && reqBody.contains("response_format")) {
                respond(exchange, 400, "{\"error\":{\"message\":\"response_format json_object is not supported\"}}");
                return;
            }
            respond(exchange, 200, """
                    {"choices":[{"finish_reason":"stop","message":{"content":"{\\"topic\\":\\"分数比较\\",\\"targetAudience\\":\\"四年级\\",\\"durationMinutes\\":10,\\"keyPoints\\":[\\"同分母比较\\"],\\"boundMaterialIds\\":[],\\"needCodeDemo\\":false,\\"needExercise\\":true,\\"missingFields\\":[]}"}}]}
                    """);
        });

        AiProperties props = baseProps("http://127.0.0.1:" + chatServer.getAddress().getPort() + "/v1");
        var client = new OpenAiCompatibleModelAdapterClient(props, mock(ModelLogService.class), objectMapper);

        IntentSnapshotDTO intent = client.generateStructured(
                StructuredPrompt.of("proj-1", "INTENT_EXTRACT", "提取意图", "分数比较", "{}"),
                IntentSnapshotDTO.class
        );
        assertThat(intent.topic()).isEqualTo("分数比较");
        assertThat(intent.needCodeDemo()).isFalse();
        assertThat(intent.needExercise()).isTrue();
    }

    @Test
    void disabledEmbeddingProviderFailsWithClearActionableMessage() {
        AiProperties props = baseProps("http://127.0.0.1:1/v1");
        props.getEmbedding().setProvider("disabled");
        var client = new OpenAiCompatibleModelAdapterClient(props, mock(ModelLogService.class), objectMapper,
                RestClient.builder().baseUrl("http://127.0.0.1:1/v1").build(), null);

        assertThatThrownBy(() -> client.embed(List.of("测试")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("向量服务已禁用");
    }

    private AiProperties baseProps(String chatBaseUrl) {
        AiProperties props = new AiProperties();
        props.setMock(false);
        props.setBaseUrl(chatBaseUrl);
        props.setApiKey("test-key");
        props.setChatModel("deepseek-chat");
        props.setMaxRetries(0);
        return props;
    }

    private HttpServer startServer(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        servers.add(server);
        return server;
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
