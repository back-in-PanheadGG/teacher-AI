package com.teacherai.block3.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 区块 3 可调参数。默认值保证不修改全局配置文件也能开箱运行。
 */
@ConfigurationProperties(prefix = "teacherai.block3")
public class Block3Properties {

    /** 已保存对话超过该轮数后，下次发言前必须把早期对话压缩为摘要。 */
    private int historyTurnThreshold = 10;

    /** 摘要压缩后，始终保留原文的最近完整对话轮数。 */
    private int recentTurnCount = 4;

    /** 候选课时校验失败后，最多自动执行的定向修复生成次数。 */
    private int maxRepairAttempts = 2;

    /** 每次编排检索的证据条数上限。 */
    private int evidenceTopK = 6;

    /** 编排有界线程池参数。 */
    private int corePoolSize = 2;
    private int maxPoolSize = 4;
    private int queueCapacity = 100;
    private int awaitTerminationSeconds = 30;

    public int getHistoryTurnThreshold() {
        return historyTurnThreshold;
    }

    public void setHistoryTurnThreshold(int historyTurnThreshold) {
        this.historyTurnThreshold = historyTurnThreshold;
    }

    public int getRecentTurnCount() {
        return recentTurnCount;
    }

    public void setRecentTurnCount(int recentTurnCount) {
        this.recentTurnCount = recentTurnCount;
    }

    public int getMaxRepairAttempts() {
        return maxRepairAttempts;
    }

    public void setMaxRepairAttempts(int maxRepairAttempts) {
        // 任务书硬上限为 2 次，配置越界时在绑定期就收敛到合法范围。
        this.maxRepairAttempts = Math.min(2, Math.max(0, maxRepairAttempts));
    }

    public int getEvidenceTopK() {
        return evidenceTopK;
    }

    public void setEvidenceTopK(int evidenceTopK) {
        this.evidenceTopK = evidenceTopK;
    }

    public int getCorePoolSize() {
        return corePoolSize;
    }

    public void setCorePoolSize(int corePoolSize) {
        this.corePoolSize = corePoolSize;
    }

    public int getMaxPoolSize() {
        return maxPoolSize;
    }

    public void setMaxPoolSize(int maxPoolSize) {
        this.maxPoolSize = maxPoolSize;
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
    }

    public int getAwaitTerminationSeconds() {
        return awaitTerminationSeconds;
    }

    public void setAwaitTerminationSeconds(int awaitTerminationSeconds) {
        this.awaitTerminationSeconds = awaitTerminationSeconds;
    }
}
