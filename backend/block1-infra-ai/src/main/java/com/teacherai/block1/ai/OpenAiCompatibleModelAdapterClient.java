package com.teacherai.block1.ai;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.FrameSummaryDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.model.TranscriptResultDTO;
import com.teacherai.contract.model.TranscriptSegmentDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 统一 OpenAI 兼容协议大模型与语音转写适配器（支持 DeepSeek / 通义千问 / 智谱 / OpenAI）。
 * 当 {@code app.ai.mock=false} 时激活。
 *
 * <p>聊天模型与 Embedding 模型采用独立客户端、独立地址、独立凭证与独立配置：
 * 当未单独配置外部 Embedding 服务地址且处于 {@code auto} 模式时，自动使用确定性本地双语 N-gram 向量引擎
 * {@link LocalTextEmbeddingEngine}，避免向不支持 {@code /embeddings} 的聊天供应商（如 DeepSeek）误发请求。</p>
 */
@Service
@ConditionalOnProperty(name = "app.ai.mock", havingValue = "false")
public class OpenAiCompatibleModelAdapterClient implements ModelAdapterClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleModelAdapterClient.class);

    /** 多模态 Base64 编码单帧体积保护上限（10MB），防止误传大体积原始视频导致堆内存溢出。 */
    private static final long MAX_VISION_MEDIA_BYTES = 10L * 1024 * 1024;

    private final AiProperties aiProperties;
    private final ModelLogService modelLogService;
    private final ObjectMapper objectMapper;
    private final RestClient chatRestClient;
    private final HttpClient streamClient;
    private final RestClient embeddingRestClient;
    private final LocalTextEmbeddingEngine localEmbeddingEngine;

    @Autowired
    public OpenAiCompatibleModelAdapterClient(AiProperties aiProperties,
                                              ModelLogService modelLogService,
                                              ObjectMapper objectMapper) {
        this(aiProperties, modelLogService, objectMapper, buildChatClient(aiProperties), buildEmbeddingClient(aiProperties));
    }

    OpenAiCompatibleModelAdapterClient(AiProperties aiProperties,
                                       ModelLogService modelLogService,
                                       ObjectMapper objectMapper,
                                       RestClient chatRestClient,
                                       RestClient embeddingRestClient) {
        this.aiProperties = aiProperties;
        this.modelLogService = modelLogService;
        this.objectMapper = objectMapper;
        this.chatRestClient = chatRestClient;
        this.streamClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(aiProperties.getConnectTimeoutMs()))
                .build();
        this.embeddingRestClient = embeddingRestClient;
        this.localEmbeddingEngine = new LocalTextEmbeddingEngine(aiProperties.getEmbedding().getLocalDimension());
    }

    private static RestClient buildChatClient(AiProperties aiProperties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(aiProperties.getConnectTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(aiProperties.getReadTimeoutMs()));

        return RestClient.builder()
                .baseUrl(chatBaseUrl(aiProperties))
                .requestFactory(factory)
                .build();
    }

    private static String chatBaseUrl(AiProperties properties) {
        return properties.getBaseUrl() == null ? "https://api.openai.com/v1"
                : properties.getBaseUrl().replaceAll("/+$", "");
    }

    private static RestClient buildEmbeddingClient(AiProperties aiProperties) {
        AiProperties.EmbeddingProperties emb = aiProperties.getEmbedding();
        if (emb == null || emb.getBaseUrl() == null || emb.getBaseUrl().isBlank()) {
            return null;
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(emb.getConnectTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(emb.getReadTimeoutMs()));

        String baseUrl = emb.getBaseUrl().trim().replaceAll("/+$", "");
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    @Override
    public String chat(ChatRequest req) {
        return invokeChatCompletion(req, false).content();
    }

    @Override
    public String streamChat(ChatRequest request, Consumer<String> onDelta) {
        String model = chatModel(request);
        String scene = request.scene() == null || request.scene().isBlank() ? "STREAM_CHAT" : request.scene();
        try {
            return executeAudited(request.projectId(), scene, model, ErrorCode.MODEL_CALL_FAILED,
                    "流式对话失败", () -> {
                Map<String, Object> body = chatBody(request, model);
                body.put("stream", true);
                String content = readStream(body, onDelta);
                if (content.isEmpty()) {
                    throw new StreamUnavailableException("流式响应无内容");
                }
                return new AuditedResult<>(content, estimateTokens(body.get("messages").toString()));
            });
        } catch (StreamUnavailableException ex) {
            return ModelAdapterClient.super.streamChat(request, onDelta);
        }
    }

    private static final class StreamUnavailableException extends BusinessException {
        StreamUnavailableException(String message) {
            super(ErrorCode.MODEL_CALL_FAILED, message);
        }
    }

    private String readStream(Map<String, Object> body, Consumer<String> onDelta) {
        int timeout = aiProperties.getReadTimeoutMs();
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(chatBaseUrl(aiProperties) + "/chat/completions"))
                    .timeout(Duration.ofMillis(timeout))
                    .header(HttpHeaders.AUTHORIZATION, bearerHeader())
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(body)))
                    .build();
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "流式请求配置无效");
        }

        StringBuilder output = new StringBuilder();
        try {
            HttpResponse<InputStream> response = streamClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            // JDK 21 的请求超时只覆盖到响应头，逐行读取还需要独立的超时控制。
            try (var reader = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
                 var input = response.body()) {
                if (response.statusCode() / 100 != 2) {
                    throw new StreamUnavailableException("流式接口返回 HTTP " + response.statusCode());
                }
                var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
                while (true) {
                    String line = reader.submit(lines::readLine).get(timeout, TimeUnit.MILLISECONDS);
                    if (line == null) {
                        break;
                    }
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String data = line.substring(5).trim();
                    if ("[DONE]".equals(data)) {
                        break;
                    }
                    if (data.isEmpty()) {
                        continue;
                    }
                    JsonNode event;
                    try {
                        event = objectMapper.readTree(data);
                    } catch (tools.jackson.core.JacksonException ex) {
                        // 解析异常可能包含上游原文，不能直接写入审计日志。
                        throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "流式事件 JSON 格式无效");
                    }
                    if (event.hasNonNull("error")) {
                        throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "流式接口返回错误事件");
                    }
                    String delta = event.path("choices").path(0).path("delta").path("content").asString("");
                    if (!delta.isEmpty()) {
                        output.append(delta);
                        if (onDelta != null) {
                            onDelta.accept(delta);
                        }
                    }
                }
            }
            return output.toString();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "流式请求中断", ex);
        } catch (HttpTimeoutException | TimeoutException ex) {
            throw new BusinessException(ErrorCode.MODEL_OR_SANDBOX_TIMEOUT, "流式请求超时", ex);
        } catch (IOException | ExecutionException ex) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "流式请求读取失败", ex);
        }
    }

    @Override
    public <T> T generateStructured(StructuredPrompt req, Class<T> targetType) {
        String model = (req.model() != null && !req.model().isBlank()) ? req.model() : aiProperties.getChatModel();
        String scene = req.scene() == null ? "STRUCTURED" : req.scene();
        boolean expectObject = expectsJsonObject(targetType);
        int maxTokens = resolveStructuredMaxTokens(scene);
        int totalAttempts = 1 + aiProperties.getStructuredMaxRetries();

        StringBuilder sysPrompt = new StringBuilder();
        if (req.systemPrompt() != null && !req.systemPrompt().isBlank()) {
            sysPrompt.append(req.systemPrompt()).append("\n\n");
        }
        if (expectObject) {
            sysPrompt.append("【强制结构化输出约束】请只输出一个严格合法的顶层 JSON 对象（以 { 开头、以 } 结尾），严禁输出顶层 JSON 数组、Markdown 代码块围栏或任何多余解释。");
        } else {
            sysPrompt.append("【强制结构化输出约束】请只输出严格合法的 JSON，不要包含 Markdown 代码块标记或任何多余解释。");
        }
        if (req.jsonSchemaHint() != null && !req.jsonSchemaHint().isBlank()) {
            sysPrompt.append("\n目标 JSON Schema / 字段说明：\n").append(req.jsonSchemaHint());
        }

        String baseUserPrompt = req.userPrompt() == null ? "" : req.userPrompt();
        FailureDiagnosis lastFailure = null;
        boolean allowJsonMode = expectObject && aiProperties.isUseJsonObjectResponseFormat();

        for (int attempt = 1; attempt <= totalAttempts; attempt++) {
            String currentUserPrompt = buildAttemptUserPrompt(baseUserPrompt, attempt, lastFailure, expectObject);
            String attemptScene = attempt == 1 ? scene : scene + "_RETRY_" + (attempt - 1);
            ChatRequest chatReq = new ChatRequest(
                    req.projectId(),
                    attemptScene,
                    sysPrompt.toString(),
                    List.of(new ChatMessageInput("user", currentUserPrompt)),
                    req.temperature() != null ? req.temperature() : 0.2,
                    maxTokens,
                    model
            );

            ChatCompletionResult completion = invokeChatCompletionWithJsonModeFallback(chatReq, allowJsonMode);
            if (!completion.usedJsonMode()) {
                allowJsonMode = false;
            }

            String rawOutput = completion.content() == null ? "" : completion.content();
            String cleaned = JsonPayloadCleaner.cleanToJson(rawOutput, expectObject);
            String finishReason = completion.finishReason();

            try {
                JsonNode rootNode = objectMapper.readTree(cleaned);
                if (rootNode == null || rootNode.isMissingNode() || rootNode.isNull()) {
                    throw new StructuredContractException(FailureKind.EMPTY_OR_MALFORMED, "$", "输出为空或非合法 JSON");
                }
                if (expectObject && !rootNode.isObject()) {
                    throw new StructuredContractException(
                            FailureKind.ROOT_NOT_OBJECT,
                            "$",
                            "期望顶层 JSON 对象，但收到 " + rootNode.getNodeType()
                    );
                }
                validateRequiredStructure(rootNode, targetType);
                return objectMapper.treeToValue(rootNode, targetType);
            } catch (Exception ex) {
                lastFailure = diagnoseFailure(ex, finishReason, rawOutput, cleaned, expectObject);
                log.warn(
                        "Structured JSON parse failed: scene={}, target={}, attempt={}/{}, kind={}, finishReason={}, rawLen={}, cleanedLen={}, rootShape={}, errorPath={}, reason={}",
                        scene,
                        targetType.getSimpleName(),
                        attempt,
                        totalAttempts,
                        lastFailure.kind(),
                        finishReason,
                        rawOutput.length(),
                        cleaned.length(),
                        lastFailure.rootShape(),
                        lastFailure.errorPath(),
                        lastFailure.sanitizedMessage()
                );
            }
        }

        String summary = lastFailure == null
                ? "unknown"
                : String.format("[%s finish_reason=%s path=%s shape=%s] %s",
                lastFailure.kind(), lastFailure.finishReason(), lastFailure.errorPath(),
                lastFailure.rootShape(), lastFailure.sanitizedMessage());
        throw new BusinessException(
                ErrorCode.MODEL_CALL_FAILED,
                "结构化输出反序列化失败（已重试" + (totalAttempts - 1) + "次）: " + summary
        );
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        AiProperties.EmbeddingProperties emb = aiProperties.getEmbedding();
        String provider = resolveEmbeddingProvider(emb);

        if ("disabled".equals(provider)) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                    "向量服务已禁用（app.ai.embedding.provider=disabled），请配置独立 Embedding 服务或启用本地向量引擎");
        }

        if ("local".equals(provider)) {
            long start = System.currentTimeMillis();
            String model = localEmbeddingEngine.modelId();
            try {
                List<float[]> vectors = localEmbeddingEngine.embed(texts);
                modelLogService.recordSuccess(null, "EMBED", model,
                        System.currentTimeMillis() - start, estimateTokens(String.join(" ", texts)));
                return vectors;
            } catch (Exception ex) {
                modelLogService.recordFailure(null, "EMBED", model,
                        System.currentTimeMillis() - start, 0, ex.getMessage());
                throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "本地文本向量化失败: " + ex.getMessage(), ex);
            }
        }

        // 独立 OpenAI 兼容 Embedding 服务（绝不回退到聊天模型的 baseUrl / apiKey）
        if (embeddingRestClient == null || emb.getBaseUrl() == null || emb.getBaseUrl().isBlank()) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                    "未配置独立的 Embedding 服务地址（app.ai.embedding.base-url / AI_EMBEDDING_BASE_URL），"
                            + "且未启用本地向量模式（app.ai.embedding.provider=local 或 auto）");
        }
        String embeddingApiKey = emb.getApiKey() == null ? "" : emb.getApiKey().trim();
        if (embeddingApiKey.isEmpty() && !isLocalEndpoint(emb.getBaseUrl())) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                    "未配置独立的 Embedding API Key（app.ai.embedding.api-key / AI_EMBEDDING_API_KEY）");
        }
        String model = (emb.getModel() != null && !emb.getModel().isBlank())
                ? emb.getModel().trim()
                : aiProperties.getEmbeddingModel();
        Map<String, Object> body = Map.of("model", model, "input", texts);

        long start = System.currentTimeMillis();
        try {
            String raw = executeWithRetry(() -> {
                RestClient.RequestBodySpec spec = embeddingRestClient.post()
                        .uri("/embeddings")
                        .contentType(MediaType.APPLICATION_JSON);
                if (!embeddingApiKey.isEmpty()) {
                    spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + embeddingApiKey);
                }
                return spec.body(body).retrieve().body(String.class);
            });
            JsonNode root = objectMapper.readTree(raw);
            JsonNode dataArr = root.path("data");
            if (!dataArr.isArray() || dataArr.size() != texts.size()) {
                throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                        "Embedding 服务返回条数异常：期望 " + texts.size() + " 条，实际 " + (dataArr.isArray() ? dataArr.size() : 0) + " 条");
            }
            List<float[]> vectors = new ArrayList<>(dataArr.size());
            for (JsonNode item : dataArr) {
                JsonNode embNode = item.path("embedding");
                if (!embNode.isArray() || embNode.isEmpty()) {
                    throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "Embedding 服务返回了空向量");
                }
                float[] vec = new float[embNode.size()];
                for (int i = 0; i < embNode.size(); i++) {
                    vec[i] = (float) embNode.get(i).asDouble();
                }
                vectors.add(vec);
            }
            int promptTokens = root.path("usage").path("prompt_tokens").asInt(estimateTokens(String.join(" ", texts)));
            modelLogService.recordSuccess(null, "EMBED", model, System.currentTimeMillis() - start, promptTokens);
            return vectors;
        } catch (BusinessException ex) {
            String msg = "Embedding 服务调用失败（" + sanitizeEndpoint(emb.getBaseUrl()) + " / " + model + "）: " + ex.getMessage();
            modelLogService.recordFailure(null, "EMBED", model, System.currentTimeMillis() - start, 0, msg);
            throw new BusinessException(ex.getErrorCode(), msg, ex);
        } catch (Exception ex) {
            String msg = "Embedding 服务调用失败（" + sanitizeEndpoint(emb.getBaseUrl()) + " / " + model + "）: " + ex.getMessage();
            modelLogService.recordFailure(null, "EMBED", model, System.currentTimeMillis() - start, 0, msg);
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, msg, ex);
        }
    }

    @Override
    public TranscriptResultDTO transcribeAudio(String localFilePath) {
        String model = aiProperties.getAsrModel();
        Path path = Path.of(localFilePath);
        if (!Files.exists(path)) {
            throw new BusinessException(ErrorCode.TRANSCRIBE_FAILED, "音频文件不存在: " + localFilePath);
        }

        MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
        multipart.add("model", model);
        multipart.add("response_format", "verbose_json");
        multipart.add("file", new FileSystemResource(path));

        return executeAudited(null, "ASR", model, ErrorCode.TRANSCRIBE_FAILED, "云端语音转写失败", () -> {
            String raw = executeWithRetry(() -> chatRestClient.post()
                    .uri("/audio/transcriptions")
                    .header(HttpHeaders.AUTHORIZATION, bearerHeader())
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(multipart)
                    .retrieve()
                    .body(String.class));

            JsonNode root = objectMapper.readTree(raw);
            String text = root.path("text").asString("");
            double duration = root.path("duration").asDouble(0.0);
            String language = root.path("language").asString("zh");
            List<TranscriptSegmentDTO> segments = new ArrayList<>();
            JsonNode segNodes = root.path("segments");
            if (segNodes.isArray()) {
                for (JsonNode s : segNodes) {
                    segments.add(new TranscriptSegmentDTO(
                            s.path("start").asDouble(0.0),
                            s.path("end").asDouble(0.0),
                            s.path("text").asString("")
                    ));
                }
            }
            if (segments.isEmpty() && !text.isBlank()) {
                segments.add(new TranscriptSegmentDTO(0.0, duration, text));
            }
            return new AuditedResult<>(new TranscriptResultDTO(text, duration, language, segments), 0);
        });
    }

    @Override
    public List<FrameSummaryDTO> analyzeKeyframes(String localMediaPath) {
        String model = aiProperties.getVisionModel();
        Path path = Path.of(localMediaPath);
        if (!Files.exists(path)) {
            throw new BusinessException(ErrorCode.PARSE_FAILED, "媒体文件不存在: " + localMediaPath);
        }

        return executeAudited(null, "VISION", model, ErrorCode.MODEL_CALL_FAILED, "多模态关键帧理解失败", () -> {
            try {
                long fileSize = Files.size(path);
                if (fileSize > MAX_VISION_MEDIA_BYTES) {
                    throw new BusinessException(ErrorCode.UNSUPPORTED_FILE,
                            "关键帧单图超过 10MB 上限，请先抽帧压缩后再调用视觉模型");
                }
                String mime = Files.probeContentType(path);
                if (mime == null) {
                    mime = "image/jpeg";
                }
                if (!mime.startsWith("image/")) {
                    throw new BusinessException(ErrorCode.UNSUPPORTED_FILE,
                            "当前 OpenAI 兼容视觉接口仅支持图片关键帧（检测到类型: " + mime + "）");
                }
                byte[] bytes = Files.readAllBytes(path);
                String base64 = Base64.getEncoder().encodeToString(bytes);
                List<Map<String, Object>> contentParts = List.of(
                        Map.of("type", "text", "text", "请提取该教学画面中的关键知识点摘要与可见文字（OCR）。"),
                        Map.of("type", "image_url", "image_url", Map.of("url", "data:" + mime + ";base64," + base64))
                );
                Map<String, Object> body = Map.of(
                        "model", model,
                        "messages", List.of(Map.of("role", "user", "content", contentParts)),
                        "temperature", 0.2
                );
                String raw = postChatJson("/chat/completions", body);
                JsonNode root = objectMapper.readTree(raw);
                String summary = root.path("choices").path(0).path("message").path("content").asString("");
                return new AuditedResult<>(List.of(new FrameSummaryDTO("00:00:00", summary, summary)), 0);
            } catch (IOException ex) {
                throw new BusinessException(ErrorCode.PARSE_FAILED, "读取媒体文件失败: " + ex.getMessage(), ex);
            }
        });
    }

    /** 解析生效的 Embedding 供应商模式，便于配置检查与测试断言。 */
    public String resolvedEmbeddingProvider() {
        return resolveEmbeddingProvider(aiProperties.getEmbedding());
    }

    private ChatCompletionResult invokeChatCompletionWithJsonModeFallback(ChatRequest req, boolean jsonObjectMode) {
        if (!jsonObjectMode) {
            return invokeChatCompletion(req, false);
        }
        try {
            return invokeChatCompletion(req, true);
        } catch (BusinessException ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
            if (msg.contains("http 400") && (msg.contains("response_format") || msg.contains("json_object"))) {
                log.warn("Upstream rejected response_format=json_object, falling back to prompt-only JSON mode for scene={}", req.scene());
                return invokeChatCompletion(req, false);
            }
            throw ex;
        }
    }

    private String chatModel(ChatRequest req) {
        return (req.model() != null && !req.model().isBlank()) ? req.model() : aiProperties.getChatModel();
    }

    private Map<String, Object> chatBody(ChatRequest req, String model) {
        List<Map<String, Object>> messages = new ArrayList<>();
        if (req.systemPrompt() != null && !req.systemPrompt().isBlank()) {
            messages.add(Map.of("role", "system", "content", req.systemPrompt()));
        }
        if (req.messages() != null) {
            for (ChatMessageInput m : req.messages()) {
                messages.add(Map.of("role", m.role(), "content", m.content()));
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("temperature", req.temperature() != null ? req.temperature() : 0.3);
        if (req.maxTokens() != null) {
            body.put("max_tokens", req.maxTokens());
        }
        return body;
    }

    private ChatCompletionResult invokeChatCompletion(ChatRequest req, boolean jsonObjectMode) {
        String model = chatModel(req);
        String scene = req.scene() == null ? "CHAT" : req.scene();
        Map<String, Object> body = chatBody(req, model);
        if (jsonObjectMode) {
            body.put("response_format", Map.of("type", "json_object"));
        }

        return executeAudited(req.projectId(), scene, model, ErrorCode.MODEL_CALL_FAILED, "大模型对话调用失败", () -> {
            String raw = postChatJson("/chat/completions", body);
            JsonNode root = objectMapper.readTree(raw);
            JsonNode firstChoice = root.path("choices").path(0);
            String content = firstChoice.path("message").path("content").asString("");
            String finishReason = firstChoice.path("finish_reason").asString("unknown");
            int promptTokens = root.path("usage").path("prompt_tokens").asInt(estimateTokens(body.get("messages").toString()));
            int completionTokens = root.path("usage").path("completion_tokens").asInt(estimateTokens(content));
            return new AuditedResult<>(
                    new ChatCompletionResult(content, finishReason, promptTokens, completionTokens, jsonObjectMode),
                    promptTokens
            );
        });
    }

    private int resolveStructuredMaxTokens(String scene) {
        if (scene == null) {
            return aiProperties.getStructuredMaxTokens();
        }
        String upper = scene.toUpperCase(Locale.ROOT);
        if (upper.startsWith("LESSON_GENERATE") || upper.startsWith("LESSON_REPAIR")) {
            return aiProperties.getLessonMaxTokens();
        }
        if (upper.startsWith("INTENT_EXTRACT")) {
            return aiProperties.getIntentMaxTokens();
        }
        if (upper.startsWith("LESSON_PATCH")) {
            return aiProperties.getPatchMaxTokens();
        }
        return aiProperties.getStructuredMaxTokens();
    }

    private boolean expectsJsonObject(Class<?> targetType) {
        return targetType != null
                && !targetType.isArray()
                && !Collection.class.isAssignableFrom(targetType)
                && !List.class.isAssignableFrom(targetType);
    }

    private void validateRequiredStructure(JsonNode rootNode, Class<?> targetType) {
        if (targetType == LessonCandidateDTO.class) {
            if (!rootNode.has("title") || rootNode.path("title").isNull() || rootNode.path("title").asString("").isBlank()) {
                throw new StructuredContractException(FailureKind.MISSING_REQUIRED_FIELD, "$.title", "缺少非空 title 字段");
            }
            JsonNode blocks = rootNode.path("blocks");
            if (!blocks.isArray() || blocks.isEmpty()) {
                throw new StructuredContractException(FailureKind.MISSING_REQUIRED_FIELD, "$.blocks", "blocks 必须为非空 JSON 数组");
            }
        }
    }

    private String buildAttemptUserPrompt(String baseUserPrompt,
                                          int attempt,
                                          FailureDiagnosis lastFailure,
                                          boolean expectObject) {
        if (attempt <= 1 || lastFailure == null) {
            return baseUserPrompt;
        }
        return switch (lastFailure.kind()) {
            case TRUNCATED -> baseUserPrompt
                    + "\n\n【上一次输出因超过长度限制在末尾截断（finish_reason=" + lastFailure.finishReason()
                    + "，错误路径=" + lastFailure.errorPath() + "），请重新生成完整可解析的 JSON】\n"
                    + "要求：保留全部核心知识点、必填结构字段、必要代码/变体/练习与引用，适度精简冗长说明文字，确保输出在 token 预算内完整闭合。";
            case ROOT_NOT_OBJECT -> baseUserPrompt
                    + "\n\n【上一次输出根节点类型错误（收到 " + lastFailure.rootShape() + "，而非 JSON 对象）】\n"
                    + "请严格输出单个顶层 JSON 对象（以 { 开头，以 } 结尾），严禁用 JSON 数组 [...] 包裹，也不要附加任何说明文字或代码块围栏。";
            case MISSING_REQUIRED_FIELD, SCHEMA_MISMATCH, EMPTY_OR_MALFORMED -> baseUserPrompt
                    + "\n\n【上一次结构化输出解析失败，请修正为严格合法的 JSON"
                    + (expectObject ? " 对象" : "") + "】\n"
                    + "失败类型：" + lastFailure.kind()
                    + "\n错误路径：" + lastFailure.errorPath()
                    + "\n输出结构形状：" + lastFailure.rootShape()
                    + "\n错误原因：" + lastFailure.sanitizedMessage();
        };
    }

    private FailureDiagnosis diagnoseFailure(Exception ex,
                                             String finishReason,
                                             String rawOutput,
                                             String cleaned,
                                             boolean expectObject) {
        String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        String lowerMsg = msg.toLowerCase(Locale.ROOT);
        String rootShape = inspectShape(cleaned);
        String errorPath = extractErrorPath(ex);

        if (ex instanceof StructuredContractException sce) {
            return new FailureDiagnosis(sce.kind(), finishReason, sce.path(), rootShape, sce.getMessage());
        }
        if ("length".equalsIgnoreCase(finishReason)
                || lowerMsg.contains("unexpected end-of-input")
                || lowerMsg.contains("eof")) {
            return new FailureDiagnosis(
                    FailureKind.TRUNCATED,
                    finishReason,
                    errorPath,
                    rootShape,
                    "输出在未闭合前被截断（rawLen=" + rawOutput.length() + ", finish_reason=" + finishReason + "）"
            );
        }
        if (expectObject && (lowerMsg.contains("start_array") || rootShape.startsWith("ARRAY"))) {
            return new FailureDiagnosis(
                    FailureKind.ROOT_NOT_OBJECT,
                    finishReason,
                    errorPath,
                    rootShape,
                    "期望 JSON 对象但模型返回了 JSON 数组"
            );
        }
        if (cleaned == null || cleaned.isBlank()) {
            return new FailureDiagnosis(
                    FailureKind.EMPTY_OR_MALFORMED,
                    finishReason,
                    "$",
                    "EMPTY",
                    "模型返回内容为空"
            );
        }
        return new FailureDiagnosis(
                FailureKind.SCHEMA_MISMATCH,
                finishReason,
                errorPath,
                rootShape,
                sanitizeErrorMessage(msg)
        );
    }

    private String inspectShape(String cleaned) {
        if (cleaned == null || cleaned.isBlank()) {
            return "EMPTY";
        }
        try {
            JsonNode node = objectMapper.readTree(cleaned);
            if (node == null || node.isMissingNode()) {
                return "MISSING";
            }
            if (node.isObject()) {
                List<String> keys = new ArrayList<>();
                node.propertyNames().forEach(k -> {
                    if (keys.size() < 8) {
                        keys.add(k);
                    }
                });
                return "OBJECT(keys=" + keys + ")";
            }
            if (node.isArray()) {
                return "ARRAY(size=" + node.size() + ")";
            }
            return node.getNodeType().name();
        } catch (Exception ignored) {
            char first = cleaned.trim().charAt(0);
            if (first == '{') {
                return "UNCLOSED_OBJECT";
            }
            if (first == '[') {
                return "UNCLOSED_ARRAY";
            }
            return "TEXT";
        }
    }

    private String extractErrorPath(Exception ex) {
        if (ex instanceof DatabindException dbe) {
            String ref = dbe.getPathReference();
            if (ref != null && !ref.isBlank()) {
                return sanitizeErrorMessage(ref);
            }
        }
        return "$";
    }

    private String sanitizeErrorMessage(String msg) {
        if (msg == null || msg.isBlank()) {
            return "unknown";
        }
        // 去掉 Jackson 冗余的 Source/REDACTED 噪音，保留核心错误定位
        String compact = msg.replaceAll("\\s+at\\s+\\[Source:[^\\]]*\\]", "").replaceAll("\\s+", " ").trim();
        return compact.length() <= 240 ? compact : compact.substring(0, 240) + "...";
    }

    private String resolveEmbeddingProvider(AiProperties.EmbeddingProperties emb) {
        String configured = emb == null || emb.getProvider() == null
                ? "auto"
                : emb.getProvider().trim().toLowerCase(Locale.ROOT);
        if ("local".equals(configured) || "local-ngram".equals(configured)) {
            return "local";
        }
        if ("disabled".equals(configured) || "none".equals(configured)) {
            return "disabled";
        }
        if ("openai-compatible".equals(configured) || "remote".equals(configured)) {
            return "openai-compatible";
        }
        // auto: 仅当显式配置了独立的 embedding baseUrl 时才走外部向量服务，否则使用本地向量引擎
        boolean hasSeparateUrl = emb != null && emb.getBaseUrl() != null && !emb.getBaseUrl().isBlank();
        return hasSeparateUrl ? "openai-compatible" : "local";
    }

    private boolean isLocalEndpoint(String baseUrl) {
        try {
            String host = URI.create(baseUrl.trim()).getHost();
            return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host);
        } catch (Exception ex) {
            return false;
        }
    }

    private String sanitizeEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "<unconfigured>";
        }
        try {
            URI uri = URI.create(baseUrl.trim());
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "") + uri.getPath();
        } catch (Exception ex) {
            return "<invalid-url>";
        }
    }

    private <R> R executeAudited(String projectId,
                                 String scene,
                                 String model,
                                 ErrorCode fallbackErrorCode,
                                 String errorPrefix,
                                 Supplier<AuditedResult<R>> invocation) {
        requireApiKey();
        long start = System.currentTimeMillis();
        try {
            AuditedResult<R> result = invocation.get();
            modelLogService.recordSuccess(projectId, scene, model, System.currentTimeMillis() - start, result.promptTokens());
            return result.value();
        } catch (BusinessException ex) {
            modelLogService.recordFailure(projectId, scene, model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            modelLogService.recordFailure(projectId, scene, model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw new BusinessException(fallbackErrorCode, errorPrefix + ": " + ex.getMessage(), ex);
        }
    }

    private String postChatJson(String uri, Object body) {
        return executeWithRetry(() -> chatRestClient.post()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, bearerHeader())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class));
    }

    private String bearerHeader() {
        return "Bearer " + aiProperties.getApiKey();
    }

    private <R> R executeWithRetry(Supplier<R> action) {
        int maxRetries = aiProperties.getMaxRetries();
        long backoffMs = 500L;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                return action.get();
            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                boolean retryable = status == 429 || status >= 500;
                if (retryable && attempt < maxRetries) {
                    log.warn("AI upstream returned HTTP {}, retrying attempt {}/{} after {}ms", status, attempt + 1, maxRetries, backoffMs);
                    sleepQuietly(backoffMs);
                    backoffMs *= 2;
                    continue;
                }
                String key = aiProperties.getApiKey();
                String responseBody = ex.getResponseBodyAsString();
                if (key != null && !key.isBlank() && responseBody.contains(key)) {
                    throw new BusinessException(status == 504 ? ErrorCode.MODEL_OR_SANDBOX_TIMEOUT : ErrorCode.MODEL_CALL_FAILED,
                            "大模型接口返回 HTTP " + status);
                }
                if (status == 504) {
                    throw new BusinessException(ErrorCode.MODEL_OR_SANDBOX_TIMEOUT, "大模型服务网关超时 (504)", ex);
                }
                throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                        "大模型接口返回 HTTP " + status + ": " + responseBody, ex);
            } catch (ResourceAccessException ex) {
                boolean isTimeout = ex.getCause() instanceof SocketTimeoutException
                        || (ex.getMessage() != null && ex.getMessage().toLowerCase(Locale.ROOT).contains("timed out"));
                if (attempt < maxRetries) {
                    log.warn("AI upstream IO error ({}), retrying attempt {}/{} after {}ms", ex.getMessage(), attempt + 1, maxRetries, backoffMs);
                    sleepQuietly(backoffMs);
                    backoffMs *= 2;
                    continue;
                }
                if (isTimeout) {
                    throw new BusinessException(ErrorCode.MODEL_OR_SANDBOX_TIMEOUT, "大模型调用超时: " + ex.getMessage(), ex);
                }
                throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "无法连接大模型服务: " + ex.getMessage(), ex);
            }
        }
        throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "大模型调用重试耗尽");
    }

    private void requireApiKey() {
        if (aiProperties.getApiKey() == null || aiProperties.getApiKey().isBlank()) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                    "未配置 AI API Key：请通过环境变量 AI_API_KEY 或 application-local.yml 注入，或开启 app.ai.mock=true");
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return Math.max(1, text.length() / 2);
    }

    private record AuditedResult<R>(R value, int promptTokens) {
    }

    private record ChatCompletionResult(String content, String finishReason,
                                        int promptTokens, int completionTokens,
                                        boolean usedJsonMode) {
    }

    private enum FailureKind {
        TRUNCATED,
        ROOT_NOT_OBJECT,
        MISSING_REQUIRED_FIELD,
        SCHEMA_MISMATCH,
        EMPTY_OR_MALFORMED
    }

    private record FailureDiagnosis(FailureKind kind, String finishReason, String errorPath,
                                    String rootShape, String sanitizedMessage) {
    }

    private static final class StructuredContractException extends RuntimeException {
        private final FailureKind kind;
        private final String path;

        private StructuredContractException(FailureKind kind, String path, String message) {
            super(message);
            this.kind = kind;
            this.path = path;
        }

        private FailureKind kind() {
            return kind;
        }

        private String path() {
            return path;
        }
    }
}
