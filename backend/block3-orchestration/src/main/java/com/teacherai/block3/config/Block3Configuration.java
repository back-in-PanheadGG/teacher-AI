package com.teacherai.block3.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 区块 3 真实实现的基础设施装配：仅在有界线程池与持久化会话实现启用时创建。
 */
@Configuration
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
@EnableConfigurationProperties(Block3Properties.class)
public class Block3Configuration {

    public static final String ORCHESTRATION_EXECUTOR_BEAN = "block3OrchestrationExecutor";

    private static final Logger log = LoggerFactory.getLogger(Block3Configuration.class);

    /**
     * 有界线程池。队列满时直接拒绝（AbortPolicy），由控制器入口负责回滚会话并标记任务失败，
     * 绝不在 HTTP 请求线程中偷偷执行整条生成链路。
     */
    @Bean(name = ORCHESTRATION_EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor block3OrchestrationExecutor(Block3Properties properties) {
        int core = Math.max(1, properties.getCorePoolSize());
        int max = Math.max(core, properties.getMaxPoolSize());
        int queueCapacity = Math.max(1, properties.getQueueCapacity());

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(core);
        executor.setMaxPoolSize(max);
        executor.setQueueCapacity(queueCapacity);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("chat-orch-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(Math.max(1, properties.getAwaitTerminationSeconds()));
        executor.initialize();
        log.info("Block3 编排线程池已初始化: core={}, max={}, queue={}", core, max, queueCapacity);
        return executor;
    }
}
