package com.teacherai.block1.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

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
     * 连接超时 <= 5000ms，读取超时 <= 60000ms。
     */
    private int connectTimeoutMs = 5000;
    private int readTimeoutMs = 60000;

    /**
     * 针对 429/5xx 的最大重试次数（默认 2 次，指数退避）。
     */
    private int maxRetries = 2;

    /**
     * Mock 向量固定维度。
     */
    private int mockEmbeddingDim = 128;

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
        return Math.min(Math.max(connectTimeoutMs, 500), 5000);
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return Math.min(Math.max(readTimeoutMs, 1000), 60000);
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }

    public int getMaxRetries() {
        return Math.min(Math.max(maxRetries, 0), 2);
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public int getMockEmbeddingDim() {
        return mockEmbeddingDim;
    }

    public void setMockEmbeddingDim(int mockEmbeddingDim) {
        this.mockEmbeddingDim = mockEmbeddingDim;
    }
}
