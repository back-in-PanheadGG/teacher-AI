package com.teacherai.block1.ai;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.block1.system.StartupConfigValidator;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 教师端大模型 API 运行时配置与持久化服务（首期仅适配 DeepSeek 官方与 OpenAI 接口）。
 *
 * <ul>
 *     <li>配置持久化至 {@code ${app.infra.storage-root}/config/ai-runtime-settings.json}，在 POSIX 文件系统上以 0700 目录与 0600 文件权限落盘；</li>
 *     <li>对外永远只返回脱敏后的 API Key（如 {@code sk-****1234}），绝不在接口或日志中回显明文密钥；</li>
 *     <li>严格阻断跨端点/跨供应商复用旧 API Key、SSRF 内网探测与 3xx 重定向泄露，并在生产模式锁定运行时修改；</li>
 *     <li>通过 {@link AiProperties#updateChatEndpoint} 原子发布不可变端点快照，避免并发撕裂读。</li>
 * </ul>
 */
@Service
public class AiRuntimeConfigService {

    private static final Logger log = LoggerFactory.getLogger(AiRuntimeConfigService.class);

    public static final String PROVIDER_DEEPSEEK = "deepseek";
    public static final String PROVIDER_OPENAI = "openai";

    public static final String DEEPSEEK_OFFICIAL_BASE_URL = "https://api.deepseek.com/v1";
    public static final String OPENAI_DEFAULT_BASE_URL = "https://api.openai.com/v1";

    private static final String LOCKED_PROD_MESSAGE =
            "当前生产环境已锁定大模型 API 运行时修改，请通过服务端环境变量/密钥管理配置";
    private static final String KEY_REQUIRED_ON_ENDPOINT_CHANGE_MESSAGE =
            "切换接口类型或修改 Base URL 时必须重新填写对应的 API Key";
    private static final Set<PosixFilePermission> DIR_PERMS_0700 = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE_PERMS_0600 = PosixFilePermissions.fromString("rw-------");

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
                    "默认使用 OpenAI 官方地址，也可填写 OpenAI 兼容协议 HTTPS 接口地址"
            )
    );

    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final AiProperties aiProperties;
    private final InfraProperties infraProperties;
    private final ObjectMapper objectMapper;
    private final Environment environment;
    private final HostResolver hostResolver;
    private final HttpClient testHttpClient;

    private volatile String activeProvider;
    private volatile String configSource = "environment";
    private volatile Instant lastUpdatedAt;
    private volatile String lastUpdatedBy;

    @Autowired
    public AiRuntimeConfigService(AiProperties aiProperties,
                                  InfraProperties infraProperties,
                                  ObjectMapper objectMapper,
                                  Environment environment) {
        this(aiProperties, infraProperties, objectMapper, environment, InetAddress::getAllByName);
    }

    public AiRuntimeConfigService(AiProperties aiProperties,
                                  InfraProperties infraProperties,
                                  ObjectMapper objectMapper) {
        this(aiProperties, infraProperties, objectMapper, new StandardEnvironment(), InetAddress::getAllByName);
    }

    AiRuntimeConfigService(AiProperties aiProperties,
                           InfraProperties infraProperties,
                           ObjectMapper objectMapper,
                           Environment environment,
                           HostResolver hostResolver) {
        this.aiProperties = aiProperties;
        this.infraProperties = infraProperties;
        this.objectMapper = objectMapper;
        this.environment = environment == null ? new StandardEnvironment() : environment;
        this.hostResolver = hostResolver == null ? InetAddress::getAllByName : hostResolver;
        this.testHttpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.activeProvider = inferProvider(aiProperties.getEffectiveChatEndpoint().baseUrl());
    }

    @PostConstruct
    public synchronized void loadPersistedIfPresent() {
        AiProperties.EffectiveChatEndpoint current = aiProperties.getEffectiveChatEndpoint();
        if (isProdProfile() && !isGloballyMutable()) {
            Path file = configFilePath();
            if (Files.exists(file)) {
                log.info("正式生产环境已锁定运行时 AI 配置（mutable=false），已忽略磁盘持久化文件 {}，以受控环境变量为唯一可信来源",
                        file.getFileName());
            }
            this.activeProvider = inferProvider(current.baseUrl());
            this.configSource = aiProperties.isMock() ? "mock" : "environment";
            return;
        }
        Path file = configFilePath();
        if (!Files.exists(file)) {
            this.activeProvider = inferProvider(current.baseUrl());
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
            String nextKey = current.apiKey() == null ? "" : current.apiKey().trim();
            if (saved.apiKey() != null) {
                String trimmedSavedKey = saved.apiKey().trim();
                if (trimmedSavedKey.isEmpty()) {
                    if (isProdProfile()) {
                        log.warn("生产环境忽略包含空 API Key 的持久化配置文件，回退至环境配置");
                        this.activeProvider = inferProvider(current.baseUrl());
                        this.configSource = aiProperties.isMock() ? "mock" : "environment";
                        return;
                    }
                    nextKey = "";
                } else {
                    nextKey = validateApiKey(trimmedSavedKey);
                }
            }
            aiProperties.updateChatEndpoint(provider, baseUrl, nextKey, chatModel);
            this.activeProvider = provider;
            this.configSource = "teacher-settings";
            this.lastUpdatedAt = saved.updatedAt();
            this.lastUpdatedBy = saved.updatedBy();
            log.info("已加载教师端持久化 AI 配置: provider={}, baseUrl={}, chatModel={}, hasApiKey={}",
                    provider, baseUrl, chatModel, hasEffectiveKey(nextKey));
        } catch (Exception ex) {
            log.warn("读取持久化 AI 配置文件失败（已回退至环境配置）: {}", ex.getMessage());
            this.activeProvider = inferProvider(current.baseUrl());
            this.configSource = aiProperties.isMock() ? "mock" : "environment";
        }
    }

    public synchronized AiConfigView getConfig() {
        return getConfig(null);
    }

    public synchronized AiConfigView getConfig(String actorId) {
        AiProperties.EffectiveChatEndpoint endpoint = aiProperties.getEffectiveChatEndpoint();
        String provider = activeProvider != null ? activeProvider : inferProvider(endpoint.baseUrl());
        String baseUrl = normalizeDisplayBaseUrl(provider, endpoint.baseUrl());
        String chatModel = (endpoint.chatModel() == null || endpoint.chatModel().isBlank())
                ? defaultModelFor(provider)
                : endpoint.chatModel().trim();
        String rawKey = endpoint.apiKey();
        boolean hasKey = hasEffectiveKey(rawKey);
        boolean mutable = canActorMutate(actorId);
        String readOnlyReason = resolveReadOnlyReason(actorId);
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
                mutable,
                readOnlyReason,
                SUPPORTED_PROVIDERS
        );
    }

    public synchronized AiConfigView updateConfig(UpdateAiConfigRequest request, String actorId) {
        assertCanMutate(actorId);
        if (request == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        boolean clearApiKey = Boolean.TRUE.equals(request.clearApiKey());
        if (clearApiKey && isProdProfile()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "生产环境禁止清空大模型 API Key");
        }

        String provider = normalizeProvider(request.provider());
        String baseUrl = validateAndNormalizeBaseUrl(provider, request.baseUrl());
        String chatModel = validateChatModel(request.chatModel());

        AiProperties.EffectiveChatEndpoint current = aiProperties.getEffectiveChatEndpoint();
        String currentProvider = activeProvider != null ? activeProvider : inferProvider(current.baseUrl());
        String currentBaseUrl = normalizeComparableBaseUrl(currentProvider, current.baseUrl());

        String nextApiKey;
        if (clearApiKey) {
            nextApiKey = "";
        } else if (request.apiKey() != null && !request.apiKey().isBlank()) {
            nextApiKey = validateApiKey(request.apiKey());
        } else {
            if (!provider.equals(currentProvider) || !baseUrl.equals(currentBaseUrl)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, KEY_REQUIRED_ON_ENDPOINT_CHANGE_MESSAGE);
            }
            nextApiKey = current.apiKey() == null ? "" : current.apiKey().trim();
            if (hasEffectiveKey(nextApiKey) && StartupConfigValidator.isPlaceholderSecret(nextApiKey)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "API Key 不能使用示例占位符，请填写有效密钥");
            }
        }

        Instant now = Instant.now();
        String safeActor = (actorId == null || actorId.isBlank()) ? "teacher" : actorId.trim();
        PersistedAiConfig persisted = new PersistedAiConfig(provider, baseUrl, nextApiKey, chatModel, now, safeActor);
        persistAtomically(persisted);

        aiProperties.updateChatEndpoint(provider, baseUrl, nextApiKey, chatModel);
        this.activeProvider = provider;
        this.configSource = "teacher-settings";
        this.lastUpdatedAt = now;
        this.lastUpdatedBy = safeActor;

        log.info("教师更新 AI 接口配置成功: actor={}, provider={}, baseUrl={}, chatModel={}, hasApiKey={}",
                safeActor, provider, baseUrl, chatModel, hasEffectiveKey(nextApiKey));
        return getConfig(actorId);
    }

    public AiConnectionTestResult testConnection(TestAiConfigRequest request) {
        return testConnection(request, null);
    }

    public AiConnectionTestResult testConnection(TestAiConfigRequest request, String actorId) {
        assertCanMutate(actorId);

        String provider;
        String baseUrl;
        String chatModel;
        String apiKey;

        synchronized (this) {
            AiProperties.EffectiveChatEndpoint current = aiProperties.getEffectiveChatEndpoint();
            String currentProvider = activeProvider != null ? activeProvider : inferProvider(current.baseUrl());
            String currentBaseUrl = normalizeComparableBaseUrl(currentProvider, current.baseUrl());

            String rawProvider = (request != null && request.provider() != null && !request.provider().isBlank())
                    ? request.provider()
                    : currentProvider;
            provider = normalizeProvider(rawProvider);
            String rawUrl = (request != null && request.baseUrl() != null && !request.baseUrl().isBlank())
                    ? request.baseUrl()
                    : (PROVIDER_DEEPSEEK.equals(provider) ? DEEPSEEK_OFFICIAL_BASE_URL : current.baseUrl());
            baseUrl = validateAndNormalizeBaseUrl(provider, rawUrl);
            String rawModel = (request != null && request.chatModel() != null && !request.chatModel().isBlank())
                    ? request.chatModel()
                    : current.chatModel();
            chatModel = validateChatModel(rawModel);

            if (request != null && request.apiKey() != null && !request.apiKey().isBlank()) {
                apiKey = validateApiKey(request.apiKey());
            } else {
                if (!provider.equals(currentProvider) || !baseUrl.equals(currentBaseUrl)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, KEY_REQUIRED_ON_ENDPOINT_CHANGE_MESSAGE);
                }
                apiKey = current.apiKey() == null ? "" : current.apiKey().trim();
            }
        }

        if (!hasEffectiveKey(apiKey) || StartupConfigValidator.isPlaceholderSecret(apiKey)) {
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
            if (status >= 300 && status < 400) {
                return new AiConnectionTestResult(false, provider, baseUrl, chatModel, status, latencyMs,
                        "上游接口返回重定向响应（HTTP " + status + "），出于安全策略已禁止自动跟随重定向");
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
            log.warn("AI 接口连通性测试失败: provider={}, baseUrl={}, reason={}",
                    provider, baseUrl, ex.getClass().getSimpleName());
            return new AiConnectionTestResult(false, provider, baseUrl, chatModel, 0, latencyMs,
                    "无法连接到上游接口，请检查网络连通性与接口地址");
        }
    }

    private boolean isProdProfile() {
        return environment != null && environment.acceptsProfiles(Profiles.of("prod", "production"));
    }

    private boolean isGloballyMutable() {
        AiProperties.RuntimeConfigProperties rc = aiProperties.getRuntimeConfig();
        return rc == null || rc.isMutable();
    }

    private boolean isInsecureLocalUrlAllowed() {
        if (isProdProfile()) {
            return false;
        }
        AiProperties.RuntimeConfigProperties rc = aiProperties.getRuntimeConfig();
        return rc != null && rc.isAllowInsecureLocalUrl();
    }

    private Set<String> normalizedAdminTeacherIds() {
        AiProperties.RuntimeConfigProperties rc = aiProperties.getRuntimeConfig();
        if (rc == null || rc.getAdminTeacherIds() == null || rc.getAdminTeacherIds().isEmpty()) {
            return Set.of();
        }
        Set<String> whitelist = new LinkedHashSet<>();
        for (String item : rc.getAdminTeacherIds()) {
            if (item == null || item.isBlank()) {
                continue;
            }
            for (String part : item.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    whitelist.add(trimmed);
                }
            }
        }
        return whitelist;
    }

    private boolean canActorMutate(String actorId) {
        if (!isGloballyMutable()) {
            return false;
        }
        Set<String> whitelist = normalizedAdminTeacherIds();
        if (whitelist.isEmpty()) {
            return true;
        }
        return actorId != null && !actorId.isBlank() && whitelist.contains(actorId.trim());
    }

    private String resolveReadOnlyReason(String actorId) {
        if (!isGloballyMutable()) {
            return LOCKED_PROD_MESSAGE;
        }
        Set<String> whitelist = normalizedAdminTeacherIds();
        if (!whitelist.isEmpty() && (actorId == null || actorId.isBlank() || !whitelist.contains(actorId.trim()))) {
            return "当前教师账号不在全局大模型配置管理员白名单内，仅支持只读查看";
        }
        return "";
    }

    private void assertCanMutate(String actorId) {
        if (!isGloballyMutable()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, LOCKED_PROD_MESSAGE);
        }
        Set<String> whitelist = normalizedAdminTeacherIds();
        if (!whitelist.isEmpty()) {
            if (actorId == null || actorId.isBlank() || !whitelist.contains(actorId.trim())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "当前教师账号无权修改或测试全局大模型 API 配置");
            }
        }
    }

    private void persistAtomically(PersistedAiConfig config) {
        Path target = configFilePath();
        Path parent = target.getParent();
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            boolean posixSupported = supportsPosix(target);
            if (parent != null) {
                Files.createDirectories(parent);
                if (posixSupported) {
                    applyPosixPermissions(parent, DIR_PERMS_0700);
                }
            }
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(config);
            Files.deleteIfExists(tmp);
            if (posixSupported) {
                Files.createFile(tmp, PosixFilePermissions.asFileAttribute(FILE_PERMS_0600));
                Files.writeString(tmp, json, StandardCharsets.UTF_8,
                        StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                applyPosixPermissions(tmp, FILE_PERMS_0600);
            } else {
                Files.writeString(tmp, json, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (posixSupported) {
                applyPosixPermissions(target, FILE_PERMS_0600);
            }
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "持久化 AI 接口配置失败: " + ex.getMessage());
        }
    }

    private static boolean supportsPosix(Path path) {
        try {
            return path.getFileSystem().supportedFileAttributeViews().contains("posix");
        } catch (Exception ex) {
            return false;
        }
    }

    private static void applyPosixPermissions(Path path, Set<PosixFilePermission> permissions) throws IOException {
        try {
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem (e.g., Windows NTFS)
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

    String validateAndNormalizeBaseUrl(String provider, String rawBaseUrl) {
        if (PROVIDER_DEEPSEEK.equals(provider)) {
            if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
                validateResolvedTargetHost("api.deepseek.com", false);
                return DEEPSEEK_OFFICIAL_BASE_URL;
            }
            URI uri = parseSafeHttpUri(rawBaseUrl, false);
            String host = normalizeHost(uri.getHost());
            int port = uri.getPort();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !DEEPSEEK_ALLOWED_HOSTS.contains(host)
                    || (port != -1 && port != 443)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST,
                        "DeepSeek 官方模式仅支持官方地址 https://api.deepseek.com/v1");
            }
            String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
            if (path.isEmpty() || "/v1".equalsIgnoreCase(path)) {
                validateResolvedTargetHost(host, false);
                return DEEPSEEK_OFFICIAL_BASE_URL;
            }
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "DeepSeek 官方模式地址路径无效，请使用 https://api.deepseek.com/v1");
        }

        // OpenAI 接口模式
        boolean allowLocalHttp = isInsecureLocalUrlAllowed();
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            validateResolvedTargetHost("api.openai.com", false);
            return OPENAI_DEFAULT_BASE_URL;
        }
        URI uri = parseSafeHttpUri(rawBaseUrl, allowLocalHttp);
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = normalizeHost(uri.getHost());
        boolean httpScheme = "http".equals(scheme);
        validateOutboundHost(host, allowLocalHttp, httpScheme);
        return canonicalizeBaseUrl(scheme, uri.getHost().toLowerCase(Locale.ROOT), uri.getPort(), uri.getPath());
    }

    private URI parseSafeHttpUri(String raw, boolean allowLocalHttp) {
        String trimmed = raw.trim();
        if (trimmed.chars().anyMatch(ch -> ch <= 0x20 || ch == 0x7F)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址不能包含空白或控制字符");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址格式不合法");
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址仅支持 https:// 协议");
        }
        if ("http".equalsIgnoreCase(scheme)) {
            if (!allowLocalHttp) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "出于安全策略，接口地址仅支持 https:// 协议");
            }
        } else if (!"https".equalsIgnoreCase(scheme)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址仅支持 https:// 协议");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址缺少有效主机名");
        }
        if (uri.getUserInfo() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址中不得内嵌账号或口令");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址不得包含查询参数或锚点片段");
        }
        return uri;
    }

    private void validateOutboundHost(String host, boolean allowLocalHttp, boolean httpScheme) {
        if (host.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "接口地址缺少有效主机名");
        }
        if (host.endsWith(".local") || host.endsWith(".internal")
                || host.endsWith(".localdomain") || host.endsWith(".home.arpa")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "出于安全策略，禁止配置内网或保留域名地址");
        }
        boolean isLocalhostName = "localhost".equals(host) || host.endsWith(".localhost");
        if (isLocalhostName && !allowLocalHttp) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "出于安全策略，禁止配置本机或内网地址");
        }
        boolean isIpLiteral = host.contains(":") || isIpv4Literal(host);
        if (!isLocalhostName && !isIpLiteral && !host.contains(".")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "出于安全策略，禁止配置无域名的内网主机名");
        }
        boolean allowLoopback = allowLocalHttp && (httpScheme || isLocalhostName || isLoopbackLiteral(host));
        InetAddress[] addresses = resolveAddresses(host);
        for (InetAddress address : addresses) {
            if (httpScheme && !address.isLoopbackAddress()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "非本机回环地址仅允许使用 https:// 协议，且禁止访问内网地址");
            }
            if (allowLoopback && address.isLoopbackAddress()) {
                continue;
            }
            if (isDisallowedIpAddress(address)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "出于安全策略，禁止配置本机、内网或保留网段地址");
            }
        }
    }

    private void validateResolvedTargetHost(String host, boolean allowLoopback) {
        InetAddress[] addresses = resolveAddresses(host);
        for (InetAddress address : addresses) {
            if (allowLoopback && address.isLoopbackAddress()) {
                continue;
            }
            if (isDisallowedIpAddress(address)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "出于安全策略，禁止配置本机、内网或保留网段地址");
            }
        }
    }

    private InetAddress[] resolveAddresses(String host) {
        try {
            InetAddress[] addresses = hostResolver.resolve(host);
            if (addresses == null || addresses.length == 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "无法解析目标接口主机名");
            }
            return addresses;
        } catch (UnknownHostException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "无法解析目标接口主机名");
        }
    }

    static boolean isDisallowedIpAddress(InetAddress address) {
        if (address == null) {
            return true;
        }
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isDisallowedIpv4(bytes, 0);
        }
        if (bytes.length == 16) {
            // IPv6 Unique Local Address (fc00::/7)
            if ((bytes[0] & 0xFE) == 0xFC) {
                return true;
            }
            // IPv4-mapped IPv6 (::ffff:a.b.c.d)
            if (isIpv4MappedIpv6(bytes)) {
                return isDisallowedIpv4(bytes, 12);
            }
        }
        return false;
    }

    private static boolean isDisallowedIpv4(byte[] bytes, int offset) {
        int b0 = bytes[offset] & 0xFF;
        int b1 = bytes[offset + 1] & 0xFF;
        int b2 = bytes[offset + 2] & 0xFF;
        if (b0 == 0 || b0 == 10 || b0 == 127) {
            return true;
        }
        if (b0 == 100 && (b1 & 0xC0) == 64) { // 100.64.0.0/10 CGNAT
            return true;
        }
        if (b0 == 169 && b1 == 254) { // 169.254.0.0/16 Link-local / cloud metadata
            return true;
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) { // 172.16.0.0/12
            return true;
        }
        if (b0 == 192 && b1 == 168) { // 192.168.0.0/16
            return true;
        }
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) {
            return true;
        }
        if (b0 == 198 && (b1 == 18 || b1 == 19)) {
            return true;
        }
        return b0 >= 224; // Multicast & reserved/broadcast
    }

    private static boolean isIpv4MappedIpv6(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF;
    }

    private static boolean isIpv4Literal(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return false;
            }
            for (int i = 0; i < p.length(); i++) {
                if (!Character.isDigit(p.charAt(i))) {
                    return false;
                }
            }
            int val = Integer.parseInt(p);
            if (val < 0 || val > 255) {
                return false;
            }
        }
        return true;
    }

    private static boolean isLoopbackLiteral(String host) {
        return "127.0.0.1".equals(host) || "::1".equals(host) || host.startsWith("127.");
    }

    private static String normalizeHost(String rawHost) {
        if (rawHost == null) {
            return "";
        }
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host;
    }

    private static String canonicalizeBaseUrl(String scheme, String hostWithOptionalBrackets, int port, String rawPath) {
        String path = rawPath == null ? "" : rawPath.replaceAll("/+$", "");
        if (path.endsWith("/chat/completions")) {
            path = path.substring(0, path.length() - "/chat/completions".length());
        }
        StringBuilder sb = new StringBuilder();
        sb.append(scheme).append("://").append(hostWithOptionalBrackets);
        if (port > 0) {
            sb.append(':').append(port);
        }
        sb.append(path);
        return sb.toString();
    }

    private static String normalizeComparableBaseUrl(String provider, String rawBaseUrl) {
        if (PROVIDER_DEEPSEEK.equals(provider)) {
            return DEEPSEEK_OFFICIAL_BASE_URL;
        }
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            return OPENAI_DEFAULT_BASE_URL;
        }
        try {
            URI uri = URI.create(rawBaseUrl.trim());
            if (uri.getScheme() != null && uri.getHost() != null) {
                return canonicalizeBaseUrl(
                        uri.getScheme().toLowerCase(Locale.ROOT),
                        uri.getHost().toLowerCase(Locale.ROOT),
                        uri.getPort(),
                        uri.getPath());
            }
        } catch (IllegalArgumentException ignored) {
        }
        String trimmed = rawBaseUrl.trim().replaceAll("/+$", "");
        if (trimmed.endsWith("/chat/completions")) {
            trimmed = trimmed.substring(0, trimmed.length() - "/chat/completions".length());
        }
        return trimmed;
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
        if (StartupConfigValidator.isPlaceholderSecret(trimmed)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "API Key 不能使用示例占位符，请填写有效密钥");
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
            boolean mutable,
            String readOnlyReason,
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
