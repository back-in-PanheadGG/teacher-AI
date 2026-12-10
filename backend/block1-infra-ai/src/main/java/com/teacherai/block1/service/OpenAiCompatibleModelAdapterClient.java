package com.teacherai.block1.service;

import com.teacherai.block1.config.AiProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.FrameSummaryDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.model.TranscriptResultDTO;
import com.teacherai.contract.model.TranscriptSegmentDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 统一 OpenAI 兼容协议大模型与语音转写适配器（支持 DeepSeek / 通义千问 / 智谱 / OpenAI）。
 * 当 app.ai.mock=false 时激活。
 */
@Service
@ConditionalOnProperty(name = "app.ai.mock", havingValue = "false")
public class OpenAiCompatibleModelAdapterClient implements ModelAdapterClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleModelAdapterClient.class);

    private final AiProperties aiProperties;
    private final ModelLogService modelLogService;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public OpenAiCompatibleModelAdapterClient(AiProperties aiProperties,
                                              ModelLogService modelLogService,
                                              ObjectMapper objectMapper) {
        this.aiProperties = aiProperties;
        this.modelLogService = modelLogService;
        this.objectMapper = objectMapper;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(aiProperties.getConnectTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(aiProperties.getReadTimeoutMs()));

        String baseUrl = aiProperties.getBaseUrl() == null ? "https://api.openai.com/v1" : aiProperties.getBaseUrl().replaceAll("/+$", "");
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    @Override
    public String chat(ChatRequest req) {
        requireApiKey();
        String model = (req.model() != null && !req.model().isBlank()) ? req.model() : aiProperties.getChatModel();
        String scene = req.scene() == null ? "CHAT" : req.scene();
        long start = System.currentTimeMillis();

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

        try {
            String raw = executeWithRetry(() -> restClient.post()
                    .uri("/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + aiProperties.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class));

            JsonNode root = objectMapper.readTree(raw);
            String content = root.path("choices").path(0).path("message").path("content").asString("");
            int promptTokens = root.path("usage").path("prompt_tokens").asInt(estimateTokens(messages.toString()));
            modelLogService.recordSuccess(req.projectId(), scene, model, System.currentTimeMillis() - start, promptTokens);
            return content;
        } catch (BusinessException ex) {
            modelLogService.recordFailure(req.projectId(), scene, model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            modelLogService.recordFailure(req.projectId(), scene, model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "大模型对话调用失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public <T> T generateStructured(StructuredPrompt req, Class<T> targetType) {
        String model = (req.model() != null && !req.model().isBlank()) ? req.model() : aiProperties.getChatModel();
        String scene = req.scene() == null ? "STRUCTURED" : req.scene();

        StringBuilder sysPrompt = new StringBuilder();
        if (req.systemPrompt() != null && !req.systemPrompt().isBlank()) {
            sysPrompt.append(req.systemPrompt()).append("\n\n");
        }
        sysPrompt.append("【强制结构化输出约束】请只输出严格合法的 JSON，不要包含 Markdown 代码块标记或任何多余解释。");
        if (req.jsonSchemaHint() != null && !req.jsonSchemaHint().isBlank()) {
            sysPrompt.append("\n目标 JSON Schema / 字段说明：\n").append(req.jsonSchemaHint());
        }

        String userPrompt = req.userPrompt() == null ? "" : req.userPrompt();
        Exception lastParseError = null;
        String lastRawOutput = null;

        // 首次调用 + 反序列化失败自动重试 1 次
        for (int attempt = 1; attempt <= 2; attempt++) {
            String currentUserPrompt = userPrompt;
            if (attempt == 2 && lastParseError != null) {
                currentUserPrompt = userPrompt + "\n\n【上一次输出解析失败，请修正为合法 JSON】\n错误信息："
                        + lastParseError.getMessage() + "\n上一次输出：" + lastRawOutput;
            }
            ChatRequest chatReq = new ChatRequest(
                    req.projectId(),
                    scene + (attempt == 2 ? "_RETRY" : ""),
                    sysPrompt.toString(),
                    List.of(new ChatMessageInput("user", currentUserPrompt)),
                    req.temperature() != null ? req.temperature() : 0.2,
                    4096,
                    model
            );
            lastRawOutput = chat(chatReq);
            String cleaned = JsonPayloadCleaner.cleanToJson(lastRawOutput);
            try {
                return objectMapper.readValue(cleaned, targetType);
            } catch (Exception ex) {
                lastParseError = ex;
                log.warn("Structured JSON parse failed on attempt {} for {}: {}", attempt, targetType.getSimpleName(), ex.getMessage());
            }
        }
        throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                "结构化输出反序列化失败（已重试1次）: " + (lastParseError == null ? "unknown" : lastParseError.getMessage()));
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        requireApiKey();
        String model = aiProperties.getEmbeddingModel();
        long start = System.currentTimeMillis();

        Map<String, Object> body = Map.of(
                "model", model,
                "input", texts
        );
        try {
            String raw = executeWithRetry(() -> restClient.post()
                    .uri("/embeddings")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + aiProperties.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class));

            JsonNode root = objectMapper.readTree(raw);
            JsonNode dataArr = root.path("data");
            List<float[]> vectors = new ArrayList<>();
            for (JsonNode item : dataArr) {
                JsonNode emb = item.path("embedding");
                float[] vec = new float[emb.size()];
                for (int i = 0; i < emb.size(); i++) {
                    vec[i] = (float) emb.get(i).asDouble();
                }
                vectors.add(vec);
            }
            int promptTokens = root.path("usage").path("prompt_tokens").asInt(estimateTokens(String.join(" ", texts)));
            modelLogService.recordSuccess(null, "EMBED", model, System.currentTimeMillis() - start, promptTokens);
            return vectors;
        } catch (BusinessException ex) {
            modelLogService.recordFailure(null, "EMBED", model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            modelLogService.recordFailure(null, "EMBED", model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "文本向量化失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public TranscriptResultDTO transcribeAudio(String localFilePath) {
        requireApiKey();
        String model = aiProperties.getAsrModel();
        long start = System.currentTimeMillis();
        Path path = Path.of(localFilePath);
        if (!Files.exists(path)) {
            throw new BusinessException(ErrorCode.TRANSCRIBE_FAILED, "音频文件不存在: " + localFilePath);
        }

        MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
        multipart.add("model", model);
        multipart.add("response_format", "verbose_json");
        multipart.add("file", new FileSystemResource(path));

        try {
            String raw = executeWithRetry(() -> restClient.post()
                    .uri("/audio/transcriptions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + aiProperties.getApiKey())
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
            modelLogService.recordSuccess(null, "ASR", model, System.currentTimeMillis() - start, 0);
            return new TranscriptResultDTO(text, duration, language, segments);
        } catch (BusinessException ex) {
            modelLogService.recordFailure(null, "ASR", model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            modelLogService.recordFailure(null, "ASR", model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw new BusinessException(ErrorCode.TRANSCRIBE_FAILED, "云端语音转写失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public List<FrameSummaryDTO> analyzeKeyframes(String localMediaPath) {
        requireApiKey();
        String model = aiProperties.getVisionModel();
        long start = System.currentTimeMillis();
        Path path = Path.of(localMediaPath);
        if (!Files.exists(path)) {
            throw new BusinessException(ErrorCode.PARSE_FAILED, "媒体文件不存在: " + localMediaPath);
        }
        try {
            byte[] bytes = Files.readAllBytes(path);
            String base64 = Base64.getEncoder().encodeToString(bytes);
            String mime = Files.probeContentType(path);
            if (mime == null) {
                mime = "image/jpeg";
            }
            List<Map<String, Object>> contentParts = List.of(
                    Map.of("type", "text", "text", "请提取该教学画面中的关键知识点摘要与可见文字（OCR）。"),
                    Map.of("type", "image_url", "image_url", Map.of("url", "data:" + mime + ";base64," + base64))
            );
            Map<String, Object> body = Map.of(
                    "model", model,
                    "messages", List.of(Map.of("role", "user", "content", contentParts)),
                    "temperature", 0.2
            );
            String raw = executeWithRetry(() -> restClient.post()
                    .uri("/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + aiProperties.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class));

            JsonNode root = objectMapper.readTree(raw);
            String summary = root.path("choices").path(0).path("message").path("content").asString("");
            modelLogService.recordSuccess(null, "VISION", model, System.currentTimeMillis() - start, 0);
            return List.of(new FrameSummaryDTO("00:00:00", summary, summary));
        } catch (IOException ex) {
            modelLogService.recordFailure(null, "VISION", model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw new BusinessException(ErrorCode.PARSE_FAILED, "读取媒体文件失败: " + ex.getMessage(), ex);
        } catch (BusinessException ex) {
            modelLogService.recordFailure(null, "VISION", model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw ex;
        } catch (Exception ex) {
            modelLogService.recordFailure(null, "VISION", model, System.currentTimeMillis() - start, 0, ex.getMessage());
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "多模态关键帧理解失败: " + ex.getMessage(), ex);
        }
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
                if (status == 504) {
                    throw new BusinessException(ErrorCode.MODEL_OR_SANDBOX_TIMEOUT, "大模型服务网关超时 (504)", ex);
                }
                throw new BusinessException(ErrorCode.MODEL_CALL_FAILED,
                        "大模型接口返回 HTTP " + status + ": " + ex.getResponseBodyAsString(), ex);
            } catch (ResourceAccessException ex) {
                boolean isTimeout = ex.getCause() instanceof SocketTimeoutException
                        || (ex.getMessage() != null && ex.getMessage().toLowerCase().contains("timed out"));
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
}
