package com.teacherai.block1.ai;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 教师端大模型 API 运行时配置与持久化服务（首期仅适配 DeepSeek 官方与 OpenAI 接口）。
 *
 * <ul>
 *     <li>配置持久化至 {@code ${app.infra.storage-root}/config/ai-runtime-settings.json}，重启后自动加载；</li>
 *     <li>对外永远只返回脱敏后的 API Key（如 {@code sk-****1234}），绝不在接口或日志中回显明文密钥；</li>
 *     <li>保存后即时热更新 {@link AiProperties}，{@link OpenAiCompatibleModelAdapterClient} 自动切换端点与凭证，无需重启。</li>
 * </ul>
 */
@Service
public class AiRuntimeConfigService {

    private static final Logger log = LoggerFactory.getLogger(AiRuntimeConfigService.class);

    public static final String PROVIDER_DEEPSEEK = "deepseek";
    public static final String PROVIDER_OPENAI = "openai";

    public static final String DEEPSEEK_OFFICIAL_BASE_URL = "https://api.deepseek.com/v1";
    public static final String OPENAI_DEFAULT_BASE_URL = "https://api.openai.com/v1";

    private static final Set<String> DEEPSEEK_ALLOWED_HOSTS = Set.of("api.deepseek.com");
    private static final List<ProviderMetadata> SUPPORTED_PROVIDERS = List.of(
            new ProviderMetadata(
                    PROVIDER_DEEPSEEK,
                    "DeepSeek 官方",
                    DEEPSEEK_OFFICIAL_BASE_URL,
                    true,
                    "deepseek-chat",
                    List.of("deepseek-chat", "deepseek-reasoner"),
                    "仅允许 DeepSeek 官方接口（https://api.deepseek.com/v1）"
            ),
            new ProviderMetadata(
                    PROVIDER_OPENAI,
                    "OpenAI 接口",
                    OPENAI_DEFAULT_BASE_URL,
                    false,
                    "gpt-4o-mini",
                    List.of("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini", "gpt-4.1"),
                    "默认使用 OpenAI 官方地址，也可填写 OpenAI 兼容协议接口地址"
            )
    );

    private final AiProperties aiProperties;
    private final InfraProperties infraProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient testHttpClient;

    private volatile String activeProvider;
    private volatile String configSource = "environment";
    private volatile Instant lastUpdatedAt;
    private volatile String lastUpdatedBy;

    public AiRuntimeConfigService(AiProperties aiProperties,
                                  InfraProperties infraProperties,
                                  ObjectMapper objectMapper) {
        this.aiProperties = aiProperties;
        this.infraProperties = infraProperties;
        this.objectMapper = objectMapper;
        this.testHttpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.activeProvider = inferProvider(aiProperties.getBaseUrl());
    }

    @PostConstruct
    public synchronized void loadPersistedIfPresent() {
        Path file = configFilePath();
        if (!Files.exists(file)) {
            this.activeProvider = inferProvider(aiProperties.getBaseUrl());
            this.configSource = aiProperties.isMock() ? "mock" : "environment";
            return;
        }
        try {
            PersistedAiConfig saved = objectMapper.readValue(Files.readString(file, StandardCharsets.UTF_8), PersistedAiConfig.class);
            if (saved == null) {
                return;
            }
            String provider = normalizeProvider(saved.provider());
            String baseUrl = validateAndNormalizeBaseUrl(provider, saved.baseUrl());
            String chatModel = validateChatModel(saved.chatModel());
            aiProperties.setBaseUrl(baseUrl);
            aiProperties.setChatModel(chatModel);
            if (saved.apiKey() != null) {
                aiProperties.setApiKey(saved.apiKey().trim());
            }
            this.activeProvider = provider;
            this.configSource = "teacher-settings";
            this.lastUpdatedAt = saved.updatedAt();
            this.lastUpdatedBy = saved.updatedBy();
            log.info("已加载教师端持久化 AI 配置: provider={}, baseUrl={}, chatModel={}, hasApiKey={}",
                    provider, baseUrl, chatModel, hasEffectiveKey(aiProperties.getApiKey()));
        } catch (Exception ex) {
            log.warn("读取持久化 AI 配置文件失败（已回退至环境配置）: {}", ex.getMessage());
            this.activeProvider = inferProvider(aiProperties.getBaseUrl());
            this.configSource = aiProperties.isMock() ? "mock" : "environment";
        }
    }

    public synchronized AiConfigView getConfig() {
        String provider = activeProvider != null ? activeProvider : inferProvider(aiProperties.getBaseUrl());
        String baseUrl = normalizeDisplayBaseUrl(provider, aiProperties.getBaseUrl());
        String chatModel = (aiProperties.getChatModel() == null || aiProperties.getChatModel().isBlank())
                ? defaultModelFor(provider)
                : aiProperties.getChatModel().trim();
        String rawKey = aiProperties.getApiKey();
        boolean hasKey = hasEffectiveKey(rawKey);
        return new AiConfigView(
                provider,
                baseUrl,
                chatModel,
                hasKey,
                maskApiKey(rawKey),
                aiProperties.isMock(),
                aiProperties.isMock() ? "mock" : configSource,
                lastUpdatedAt,
                lastUpdatedBy,
                SUPPORTED_PROVIDERS
        );
    }

    public synchronized AiConfigView updateConfig(UpdateAiConfigRequest request, String actorId) {
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        String provider = normalizeProvider(request.provider());
        String baseUrl = validateAndNormalizeBaseUrl(provider, request.baseUrl());
        String chatModel = validateChatModel(request.chatModel());

        String nextApiKey;
        if (Boolean.TRUE.equals(request.clearApiKey())) {
            nextApiKey = "";
        } else if (request.apiKey() != null && !request.apiKey().isBlank()) {
            nextApiKey = validateApiKey(request.apiKey());
        } else {
            nextApiKey = aiProperties.getApiKey() == null ? "" : aiProperties.getApiKey().trim();
        }

        Instant now = Instant.now();
        String safeActor = (actorId == null || actorId.isBlank()) ? "teacher" : actorId.trim();
        PersistedAiConfig persisted = new PersistedAiConfig(provider, baseUrl, nextApiKey, chatModel, now, safeActor);
        persistAtomically(persisted);

        aiProperties.setBaseUrl(baseUrl);
        aiProperties.setChatModel(chatModel);
        aiProperties.setApiKey(nextApiKey);
        this.activeProvider = provider;
        this.configSource = "teacher-settings";
        this.lastUpdatedAt = now;
        this.lastUpdatedBy = safeActor;

        log.info("教师更新 AI 接口配置成功: actor={}, provider={}, baseUrl={}, chatModel={}, hasApiKey={}",
                safeActor, provider, baseUrl, chatModel, hasEffectiveKey(nextApiKey));
        return getConfig();
    }

    public AiConnectionTestResult testConnection(TestAiConfigRequest request) {
        String provider;
        String baseUrl;
        String chatModel;
        String apiKey;

        synchronized (this) {
            String rawProvider = (request != null && request.provider() != null && !request.provider().isBlank())
                    ? request.provider()
                    : (activeProvider != null ? activeProvider : inferProvider(aiProperties.getBaseUrl()));
            provider = normalizeProvider(rawProvider);
            String rawUrl = (request != null && request.baseUrl() != null && !request.baseUrl().isBlank())
                    ? request.baseUrl()
                    : (PROVIDER_DEEPSEEK.equals(provider) ? DEEPSEEK_OFFICIAL_BASE_URL : aiProperties.getBaseUrl());
            baseUrl = validateAndNormalizeBaseUrl(provider, rawUrl);
            String rawModel = (request != null && request.chatModel() != null && !request.chatModel().isBlank())
                    ? request.chatModel()
                    : aiProperties.getChatModel();
            chatModel = validateChatModel(rawModel);
            apiKey = (request != null && request.apiKey() != null && !request.apiKey().isBlank())
                    ? validateApiKey(request.apiKey())
                    : (aiProperties.getApiKey() == null ? "" : aiProperties.getApiKey().trim());
        }

        if (!hasEffectiveKey(apiKey)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先填写有效的 API Key 再测试连通性");
        }

        long start = System.currentTimeMillis();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", chatModel);
            body.put("messages", List.of(Map.of("role", "user", "content", "ping")));
            body.put("max_tokens", 1);
            body.put("temperature", 0);

            HttpRequest httpReq = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(12))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(body)))
                    .build();

            HttpResponse<String> resp = testHttpClient.send(httpReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latencyMs = Math.max(1L, System.currentTimeMillis() - start);
            int status = resp.statusCode();
            if (status >= 200 && status < 300) {
                return new AiConnectionTestResult(true, provider, baseUrl, chatModel, status, latencyMs,
                        "接口连通成功，凭据与模型校验通过");
            }
            if (status == 401 || status == 403) {
                return new AiConnectionTestResult(false, provider, baseUrl, chatModel, status, latencyMs,
                        "鉴权失败（HTTP " + status + "），请检查 API Key 是否正确或已失效");
            }
            if (status == 404) {
                return new AiConnectionTestResult(false, provider, baseUrl, chatModel, status, latencyMs,
                        "接口地址或模型不存在（HTTP 404），请检查 Base URL 与模型名称");
            }
            if (status == 429) {
                return new AiConnectionTestResult(false, provider, baseUrl, chatModel, status, latencyMs,
                        "触发上游限流或账户余额不足（HTTP 429）");
            }
            return new AiConnectionTestResult(false, provider, baseUrl, chatModel, status, latencyMs,
                    "上游接口返回异常状态码 HTTP " + status);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            long latencyMs = Math.max(1L, System.currentTimeMillis() - start);
            return new AiConnectionTestResult(false, provider, baseUrl, chatModel, 0, latencyMs, "连通性测试被中断");
        } catch (Exception ex) {
            long latencyMs = Math.max(1L, System.currentTimeMillis() - start);
            return new AiConnectionTestResult(false, provider, baseUrl, chatModel, 0, latencyMs,
                    "无法连接到上游接口，请检查网络连通性与接口地址（" + ex.getClass().getSimpleName() + "）");
        }
    }

    private void persistAtomically(PersistedAiConfig config) {
        Path target = configFilePath();
        try {
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(config);
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "持久化 AI 接口配置失败: " + ex.getMessage());
        }
    }

    Path configFilePath() {
        return Path.of(infraProperties.getStorageRoot())
                .toAbsolutePath()
                .normalize()
                .resolve("config")
                .resolve("ai-runtime-settings.json");
    }

    static String inferProvider(String baseUrl) {
        if (baseUrl != null && baseUrl.toLowerCase(Locale.ROOT).contains("deepseek.com")) {
            return PROVIDER_DEEPSEEK;
        }
        return PROVIDER_OPENAI;
    }

    static String normalizeProvider(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型接口类型不能为空，仅支持 deepseek 或 openai");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!PROVIDER_DEEPSEEK.equals(normalized) && !PROVIDER_OPENAI.equals(normalized)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "当前仅适配 DeepSeek 官方（deepseek）和 OpenAI 接口（openai），暂不支持: " + raw);
        }
        return normalized;
    }

    static String validateAndNormalizeBaseUrl(String provider, String rawBaseUrl) {
        if (PROVIDER_DEEPSEEK.equals(provider)) {
            if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
                return DEEPSEEK_OFFICIAL_BASE_URL;
            }
            URI uri = parseSafeHttpUri(rawBaseUrl);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !DEEPSEEK_ALLOWED_HOSTS.contains(host)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST,
                        "DeepSeek 官方模式仅支持官方地址 https://api.deepseek.com/v1");
            }
            String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
            if (path.isEmpty() || "/v1".equalsIgnoreCase(path)) {
                return DEEPSEEK_OFFICIAL_BASE_URL;
            }
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "DeepSeek 官方模式地址路径无效，请使用 https://api.deepseek.com/v1");
        }
        // OpenAI 接口模式
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            return OPENAI_DEFAULT_BASE_URL;
        }
        URI uri = parseSafeHttpUri(rawBaseUrl);
        String trimmed = rawBaseUrl.trim().replaceAll("/+$", "");
        if (trimmed.endsWith("/chat/completions")) {
            trimmed = trimmed.substring(0, trimmed.length() - "/chat/completions".length());
        }
        return trimmed;
    }

    private static URI parseSafeHttpUri(String raw) {
        String trimmed = raw.trim();
        if (trimmed.contains(" ") || trimmed.contains("\n") || trimmed.contains("\r")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址不能包含空白或换行字符");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址格式不合法: " + trimmed);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址仅支持 https:// 或 http:// 协议");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址缺少有效主机名");
        }
        if (uri.getUserInfo() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址中不得内嵌账号或口令");
        }
        return uri;
    }

    private static String validateChatModel(String rawModel) {
        if (rawModel == null || rawModel.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型名称不能为空");
        }
        String trimmed = rawModel.trim();
        if (trimmed.length() > 120 || trimmed.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7F)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "模型名称长度或格式不合法");
        }
        return trimmed;
    }

    private static String validateApiKey(String rawKey) {
        String trimmed = rawKey.trim();
        if (trimmed.length() < 8 || trimmed.length() > 512) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "API Key 长度不合法（需 8~512 位）");
        }
        if (trimmed.chars().anyMatch(ch -> ch <= 0x20 || ch == 0x7F)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "API Key 不能包含空白或控制字符");
        }
        return trimmed;
    }

    private static String normalizeDisplayBaseUrl(String provider, String currentBaseUrl) {
        if (currentBaseUrl == null || currentBaseUrl.isBlank()) {
            return PROVIDER_DEEPSEEK.equals(provider) ? DEEPSEEK_OFFICIAL_BASE_URL : OPENAI_DEFAULT_BASE_URL;
        }
        return currentBaseUrl.trim().replaceAll("/+$", "");
    }

    private static String defaultModelFor(String provider) {
        return PROVIDER_DEEPSEEK.equals(provider) ? "deepseek-chat" : "gpt-4o-mini";
    }

    static boolean hasEffectiveKey(String key) {
        return key != null && !key.isBlank();
    }

    static String maskApiKey(String rawKey) {
        if (!hasEffectiveKey(rawKey)) {
            return "";
        }
        String k = rawKey.trim();
        if (k.length() <= 8) {
            return "****";
        }
        String prefix = k.startsWith("sk-") ? k.substring(0, Math.min(6, k.length() - 4)) : k.substring(0, 3);
        String suffix = k.substring(k.length() - 4);
        return prefix + "****" + suffix;
    }

    public record ProviderMetadata(
            String id,
            String label,
            String defaultBaseUrl,
            boolean lockBaseUrl,
            String defaultModel,
            List<String> presetModels,
            String hint
    ) {
    }

    public record AiConfigView(
            String provider,
            String baseUrl,
            String chatModel,
            boolean hasApiKey,
            String maskedApiKey,
            boolean aiMock,
            String source,
            Instant updatedAt,
            String updatedBy,
            List<ProviderMetadata> supportedProviders
    ) {
    }

    public record UpdateAiConfigRequest(
            String provider,
            String baseUrl,
            String apiKey,
            String chatModel,
            Boolean clearApiKey
    ) {
    }

    public record TestAiConfigRequest(
            String provider,
            String baseUrl,
            String apiKey,
            String chatModel
    ) {
    }

    public record AiConnectionTestResult(
            boolean ok,
            String provider,
            String baseUrl,
            String chatModel,
            int httpStatus,
            long latencyMs,
            String message
    ) {
    }

    record PersistedAiConfig(
            String provider,
            String baseUrl,
            String apiKey,
            String chatModel,
            Instant updatedAt,
            String updatedBy
    ) {
    }
}
