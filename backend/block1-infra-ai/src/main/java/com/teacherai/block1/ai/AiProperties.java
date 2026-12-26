package com.teacherai.block1.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 区块 1 大模型与语音适配层配置参数（前缀 {@code app.ai}）。
 */
@ConfigurationProperties(prefix = "app.ai")
public class AiProperties {

    /**
     * 全局 AI Mock 开关；为 true 时零网络调用，返回离线合法测试数据。
     */
    private boolean mock = true;

    /**
     * OpenAI 兼容协议 BaseURL（支持 DeepSeek、通义千问、智谱、OpenAI 等）。
     */
    private String baseUrl = "https://api.openai.com/v1";

    /**
     * 通过环境变量或 application-local.yml 注入，严禁硬编码提交至仓库。
     */
    private String apiKey = "";

    private String chatModel = "deepseek-chat";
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

    public boolean isMock() {
        return mock;
    }

    public void setMock(boolean mock) {
        this.mock = mock;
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

    public String getChatModel() {
        return chatModel;
    }

    public void setChatModel(String chatModel) {
        this.chatModel = chatModel;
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
