package com.teacherai.block1.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 区块 1 大模型与语音适配层配置参数（前缀 {@code app.ai}）。
 */
@ConfigurationProperties(prefix = "app.ai")
public class AiProperties {

    private static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
    private static final String DEFAULT_CHAT_MODEL = "deepseek-chat";

    /**
     * 全局 AI Mock 开关；为 true 时零网络调用，返回离线合法测试数据。
     */
    private volatile boolean mock = true;

    /**
     * 原子运行时聊天端点快照，确保并发热更新与读取时 (provider, baseUrl, apiKey, chatModel) 绝不发生撕裂读。
     */
    private final AtomicReference<EffectiveChatEndpoint> chatEndpointRef = new AtomicReference<>(
            new EffectiveChatEndpoint(inferProvider(DEFAULT_BASE_URL), DEFAULT_BASE_URL, "", DEFAULT_CHAT_MODEL)
    );

    private String embeddingModel = "text-embedding-3-small";
    private String visionModel = "gpt-4o-mini";
    private String asrModel = "whisper-1";

    /**
     * 连接超时 <= 5000ms，读取超时默认 60000ms（长课时生成最高可配置至 300000ms）。
     */
    private int connectTimeoutMs = 5000;
    private int readTimeoutMs = 60000;

    /**
     * 针对 429/5xx 的最大重试次数（默认 2 次，指数退避）。
     */
    private int maxRetries = 2;

    /**
     * 结构化输出场景 Token 预算与 JSON 约束开关。
     */
    private int structuredMaxTokens = 4096;
    private int lessonMaxTokens = 8192;
    private int intentMaxTokens = 2048;
    private int patchMaxTokens = 4096;
    private boolean useJsonObjectResponseFormat = true;
    private int structuredMaxRetries = 2;

    /**
     * Mock 向量固定维度。
     */
    private int mockEmbeddingDim = 128;

    /**
     * 独立的 Embedding 向量化配置，与聊天模型地址/凭证/客户端解耦。
     */
    private EmbeddingProperties embedding = new EmbeddingProperties();

    /**
     * 独立的 ASR 语音转写配置，与聊天模型地址/凭证/客户端解耦（避免向不支持 /audio/transcriptions 的 DeepSeek 发送请求）。
     */
    private AsrProperties asr = new AsrProperties();

    /**
     * 教师端运行时大模型 API 配置修改权限与安全开关（前缀 {@code app.ai.runtime-config}）。
     */
    private RuntimeConfigProperties runtimeConfig = new RuntimeConfigProperties();

    public EffectiveChatEndpoint getEffectiveChatEndpoint() {
        return chatEndpointRef.get();
    }

    public void updateChatEndpoint(String provider, String baseUrl, String apiKey, String chatModel) {
        String safeBaseUrl = baseUrl == null ? "" : baseUrl;
        String safeProvider = (provider == null || provider.isBlank()) ? inferProvider(safeBaseUrl) : provider.trim().toLowerCase(Locale.ROOT);
        String safeApiKey = apiKey == null ? "" : apiKey;
        String safeChatModel = chatModel == null ? "" : chatModel;
        chatEndpointRef.set(new EffectiveChatEndpoint(safeProvider, safeBaseUrl, safeApiKey, safeChatModel));
    }

    public boolean isMock() {
        return mock;
    }

    public void setMock(boolean mock) {
        this.mock = mock;
    }

    public String getBaseUrl() {
        return chatEndpointRef.get().baseUrl();
    }

    public void setBaseUrl(String baseUrl) {
        String safe = baseUrl == null ? "" : baseUrl;
        chatEndpointRef.updateAndGet(cur -> new EffectiveChatEndpoint(inferProvider(safe), safe, cur.apiKey(), cur.chatModel()));
    }

    public String getApiKey() {
        return chatEndpointRef.get().apiKey();
    }

    public void setApiKey(String apiKey) {
        String safe = apiKey == null ? "" : apiKey;
        chatEndpointRef.updateAndGet(cur -> new EffectiveChatEndpoint(cur.provider(), cur.baseUrl(), safe, cur.chatModel()));
    }

    public String getChatModel() {
        return chatEndpointRef.get().chatModel();
    }

    public void setChatModel(String chatModel) {
        String safe = chatModel == null ? "" : chatModel;
        chatEndpointRef.updateAndGet(cur -> new EffectiveChatEndpoint(cur.provider(), cur.baseUrl(), cur.apiKey(), safe));
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public String getVisionModel() {
        return visionModel;
    }

    public void setVisionModel(String visionModel) {
        this.visionModel = visionModel;
    }

    public String getAsrModel() {
        return asrModel;
    }

    public void setAsrModel(String asrModel) {
        this.asrModel = asrModel;
    }

    public int getConnectTimeoutMs() {
        return Math.clamp(connectTimeoutMs, 500, 5000);
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return Math.clamp(readTimeoutMs, 1000, 300000);
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }

    public int getMaxRetries() {
        return Math.clamp(maxRetries, 0, 2);
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public int getStructuredMaxTokens() {
        return Math.clamp(structuredMaxTokens, 512, 16384);
    }

    public void setStructuredMaxTokens(int structuredMaxTokens) {
        this.structuredMaxTokens = structuredMaxTokens;
    }

    public int getLessonMaxTokens() {
        return Math.clamp(lessonMaxTokens, 2048, 16384);
    }

    public void setLessonMaxTokens(int lessonMaxTokens) {
        this.lessonMaxTokens = lessonMaxTokens;
    }

    public int getIntentMaxTokens() {
        return Math.clamp(intentMaxTokens, 512, 8192);
    }

    public void setIntentMaxTokens(int intentMaxTokens) {
        this.intentMaxTokens = intentMaxTokens;
    }

    public int getPatchMaxTokens() {
        return Math.clamp(patchMaxTokens, 1024, 16384);
    }

    public void setPatchMaxTokens(int patchMaxTokens) {
        this.patchMaxTokens = patchMaxTokens;
    }

    public boolean isUseJsonObjectResponseFormat() {
        return useJsonObjectResponseFormat;
    }

    public void setUseJsonObjectResponseFormat(boolean useJsonObjectResponseFormat) {
        this.useJsonObjectResponseFormat = useJsonObjectResponseFormat;
    }

    public int getStructuredMaxRetries() {
        return Math.clamp(structuredMaxRetries, 0, 3);
    }

    public void setStructuredMaxRetries(int structuredMaxRetries) {
        this.structuredMaxRetries = structuredMaxRetries;
    }

    public int getMockEmbeddingDim() {
        return mockEmbeddingDim;
    }

    public void setMockEmbeddingDim(int mockEmbeddingDim) {
        this.mockEmbeddingDim = mockEmbeddingDim;
    }

    public EmbeddingProperties getEmbedding() {
        return embedding;
    }

    public void setEmbedding(EmbeddingProperties embedding) {
        this.embedding = embedding == null ? new EmbeddingProperties() : embedding;
    }

    public AsrProperties getAsr() {
        return asr;
    }

    public void setAsr(AsrProperties asr) {
        this.asr = asr == null ? new AsrProperties() : asr;
    }

    public RuntimeConfigProperties getRuntimeConfig() {
        return runtimeConfig;
    }

    public void setRuntimeConfig(RuntimeConfigProperties runtimeConfig) {
        this.runtimeConfig = runtimeConfig == null ? new RuntimeConfigProperties() : runtimeConfig;
    }

    private static String inferProvider(String baseUrl) {
        if (baseUrl != null && baseUrl.toLowerCase(Locale.ROOT).contains("deepseek.com")) {
            return "deepseek";
        }
        return "openai";
    }

    /**
     * 不可变运行时聊天模型端点快照。
     */
    public record EffectiveChatEndpoint(String provider, String baseUrl, String apiKey, String chatModel) {
        public String normalizedBaseUrl() {
            String raw = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.trim();
            return raw.replaceAll("/+$", "");
        }
    }

    /**
     * 运行时大模型配置修改权限与 SSRF 安全开关（前缀 {@code app.ai.runtime-config}）。
     */
    public static class RuntimeConfigProperties {
        /**
         * 是否允许通过教师端 API 运行时修改全局大模型配置；正式 {@code prod} Profile 强制锁定为 false。
         */
        private volatile boolean mutable = true;

        /**
         * 允许修改/测试全局大模型配置的管理员教师 ID 白名单（非空时仅白名单内教师允许操作）。
         */
        private List<String> adminTeacherIds = new ArrayList<>();

        /**
         * 是否允许 http:// 本地回环地址（仅用于自动化测试或显式本机开发模拟，默认严格 false）。
         */
        private volatile boolean allowInsecureLocalUrl = false;

        public boolean isMutable() {
            return mutable;
        }

        public void setMutable(boolean mutable) {
            this.mutable = mutable;
        }

        public List<String> getAdminTeacherIds() {
            return adminTeacherIds;
        }

        public void setAdminTeacherIds(List<String> adminTeacherIds) {
            this.adminTeacherIds = adminTeacherIds == null ? new ArrayList<>() : new ArrayList<>(adminTeacherIds);
        }

        public boolean isAllowInsecureLocalUrl() {
            return allowInsecureLocalUrl;
        }

        public void setAllowInsecureLocalUrl(boolean allowInsecureLocalUrl) {
            this.allowInsecureLocalUrl = allowInsecureLocalUrl;
        }
    }

    /**
     * 独立的 Embedding 服务配置（前缀 {@code app.ai.embedding}）。
     *
     * <p>{@code provider} 支持：
     * <ul>
     *   <li>{@code auto}（默认）：当显式配置了 {@code baseUrl} 时使用独立 OpenAI 兼容向量服务，
     *       否则启用本地确定性双语 N-gram 向量引擎（适配 DeepSeek 等未提供 {@code /embeddings} 的聊天供应商）；</li>
     *   <li>{@code local}：强制使用本地确定性双语 N-gram 向量引擎；</li>
     *   <li>{@code openai-compatible}：强制调用独立配置的 {@code baseUrl + /embeddings} 服务；</li>
     *   <li>{@code disabled}：禁用向量化，交由检索层显式提示或降级关键词检索。</li>
     * </ul></p>
     */
    public static class EmbeddingProperties {
        private String provider = "auto";
        private String baseUrl = "";
        private String apiKey = "";
        private String model = "text-embedding-3-small";
        private int localDimension = 256;
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 30000;

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getLocalDimension() {
            return Math.clamp(localDimension, 64, 1024);
        }

        public void setLocalDimension(int localDimension) {
            this.localDimension = localDimension;
        }

        public int getConnectTimeoutMs() {
            return Math.clamp(connectTimeoutMs, 500, 15000);
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return Math.clamp(readTimeoutMs, 1000, 120000);
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }
    }

    /**
     * 独立的 ASR 语音转写服务配置（前缀 {@code app.ai.asr}）。
     * {@code provider}: auto（配置了独立 baseUrl 时启用）| openai-compatible | disabled。
     */
    public static class AsrProperties {
        private String provider = "auto";
        private String baseUrl = "";
        private String apiKey = "";
        private String model = "whisper-1";
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 60000;

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }

        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }

        public int getConnectTimeoutMs() { return Math.clamp(connectTimeoutMs, 500, 15000); }
        public void setConnectTimeoutMs(int connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }

        public int getReadTimeoutMs() { return Math.clamp(readTimeoutMs, 1000, 180000); }
        public void setReadTimeoutMs(int readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }
    }
}
