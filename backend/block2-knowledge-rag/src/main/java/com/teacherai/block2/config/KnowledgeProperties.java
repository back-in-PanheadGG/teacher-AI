package com.teacherai.block2.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 区块 2（资料解析与本地知识检索）全部可调参数。
 *
 * <p>所有字段均提供代码内默认值，因此在没有任何 application.yml 配置时也能零外部依赖启动；
 * 需要调参时在 application-local.yml 里覆盖 {@code app.kb.*} 即可（该文件已被 .gitignore 忽略）。</p>
 */
@ConfigurationProperties(prefix = "app.kb")
public class KnowledgeProperties {

    /** 单文件上传大小上限：50MB（任务书硬性要求）。 */
    private long maxFileSizeBytes = 50L * 1024 * 1024;

    /** 滑动窗口切片目标长度（字），默认 420，落在任务书要求的 300~500 区间内。 */
    private int chunkMaxChars = 420;

    /** 相邻切片重叠字数，默认 60，落在任务书要求的 50~80 区间内。 */
    private int chunkOverlapChars = 60;

    /**
     * 尾部剩余字数低于该值时并入当前窗口，避免出现只有几个字的“碎屑切片”。
     * 默认 80，与 420 + 80 = 500 配合，保证任何切片长度都落在任务书要求的 300~500 字区间内。
     */
    private int chunkMinChars = 80;

    /** 批量向量化条数（任务书要求每批 16~32 条）。 */
    private int embedBatchSize = 24;

    /** 证据检索相似度阈值，低于该分数的噪声片段会被过滤。 */
    private double similarityThreshold = 0.08;

    /** 语义相似度（余弦）在混合打分中的权重，剩余权重给关键词命中率。 */
    private double vectorWeight = 0.6;

    /** 检索默认 Top-K（任务书要求默认 5~8 条）。 */
    private int defaultTopK = 6;

    /** 检索 Top-K 上限，防止调用方传入过大值拖垮内存。 */
    private int maxTopK = 50;

    /** 解析 Worker 核心线程数。 */
    private int parseCorePoolSize = 2;

    /** 解析 Worker 最大线程数。 */
    private int parseMaxPoolSize = 4;

    /** 解析任务有界阻塞队列容量。 */
    private int parseQueueCapacity = 200;

    /** 解析 Worker 空闲线程存活秒数。 */
    private int parseKeepAliveSeconds = 120;

    /** 解析耗时超过该秒数时打 WARN 日志（对齐任务书“30~50 页 ≤ 2 分钟”的性能红线）。 */
    private int slowParseWarnSeconds = 120;

    /** 当显式配置的外部向量服务不可用时，解析阶段是否降级为仅关键词索引（默认 false，失败并提示重试）。 */
    private boolean keywordFallbackOnEmbedError = false;

    public long getMaxFileSizeBytes() {
        return maxFileSizeBytes;
    }

    public void setMaxFileSizeBytes(long maxFileSizeBytes) {
        this.maxFileSizeBytes = maxFileSizeBytes;
    }

    public int getChunkMaxChars() {
        return chunkMaxChars;
    }

    public void setChunkMaxChars(int chunkMaxChars) {
        this.chunkMaxChars = chunkMaxChars;
    }

    public int getChunkOverlapChars() {
        return chunkOverlapChars;
    }

    public void setChunkOverlapChars(int chunkOverlapChars) {
        this.chunkOverlapChars = chunkOverlapChars;
    }

    public int getChunkMinChars() {
        return chunkMinChars;
    }

    public void setChunkMinChars(int chunkMinChars) {
        this.chunkMinChars = chunkMinChars;
    }

    public int getEmbedBatchSize() {
        return embedBatchSize;
    }

    public void setEmbedBatchSize(int embedBatchSize) {
        this.embedBatchSize = embedBatchSize;
    }

    public double getSimilarityThreshold() {
        return similarityThreshold;
    }

    public void setSimilarityThreshold(double similarityThreshold) {
        this.similarityThreshold = similarityThreshold;
    }

    public double getVectorWeight() {
        return vectorWeight;
    }

    public void setVectorWeight(double vectorWeight) {
        this.vectorWeight = vectorWeight;
    }

    public int getDefaultTopK() {
        return defaultTopK;
    }

    public void setDefaultTopK(int defaultTopK) {
        this.defaultTopK = defaultTopK;
    }

    public int getMaxTopK() {
        return maxTopK;
    }

    public void setMaxTopK(int maxTopK) {
        this.maxTopK = maxTopK;
    }

    public int getParseCorePoolSize() {
        return parseCorePoolSize;
    }

    public void setParseCorePoolSize(int parseCorePoolSize) {
        this.parseCorePoolSize = parseCorePoolSize;
    }

    public int getParseMaxPoolSize() {
        return parseMaxPoolSize;
    }

    public void setParseMaxPoolSize(int parseMaxPoolSize) {
        this.parseMaxPoolSize = parseMaxPoolSize;
    }

    public int getParseQueueCapacity() {
        return parseQueueCapacity;
    }

    public void setParseQueueCapacity(int parseQueueCapacity) {
        this.parseQueueCapacity = parseQueueCapacity;
    }

    public int getParseKeepAliveSeconds() {
        return parseKeepAliveSeconds;
    }

    public void setParseKeepAliveSeconds(int parseKeepAliveSeconds) {
        this.parseKeepAliveSeconds = parseKeepAliveSeconds;
    }

    public int getSlowParseWarnSeconds() {
        return slowParseWarnSeconds;
    }

    public void setSlowParseWarnSeconds(int slowParseWarnSeconds) {
        this.slowParseWarnSeconds = slowParseWarnSeconds;
    }

    public boolean isKeywordFallbackOnEmbedError() {
        return keywordFallbackOnEmbedError;
    }

    public void setKeywordFallbackOnEmbedError(boolean keywordFallbackOnEmbedError) {
        this.keywordFallbackOnEmbedError = keywordFallbackOnEmbedError;
    }
}
