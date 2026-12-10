package com.teacherai.block2.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 区块 2 基础设施装配：参数绑定 + 自定义有界线程池。
 *
 * <p>红线要求：异步解析必须使用自定义 {@link ThreadPoolTaskExecutor}（显式核心/最大线程数、
 * 有界队列、明确的拒绝策略与线程命名），严禁 {@code new Thread()} 或直接使用无界默认线程池。</p>
 */
@Configuration
@EnableConfigurationProperties(KnowledgeProperties.class)
public class KnowledgeRagConfiguration {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeRagConfiguration.class);

    public static final String PARSE_EXECUTOR_BEAN = "materialParseExecutor";

    /**
     * 资料解析专用线程池。
     *
     * <ul>
     *   <li>核心 2 / 最大 4：解析是 IO + CPU 混合型任务，线程数不宜过多，避免同时打开过多文件句柄；</li>
     *   <li>有界队列 200：超出容量后触发 {@link ThreadPoolExecutor.CallerRunsPolicy}，
     *       由提交线程（HTTP 线程）自己执行，形成天然背压，绝不静默丢任务；</li>
     *   <li>线程名固定前缀便于线程栈排障；关闭时等待在途任务完成，避免解析到一半被中断。</li>
     * </ul>
     */
    @Bean(name = PARSE_EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor materialParseExecutor(KnowledgeProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(Math.max(1, properties.getParseCorePoolSize()));
        executor.setMaxPoolSize(Math.max(properties.getParseCorePoolSize(), properties.getParseMaxPoolSize()));
        executor.setQueueCapacity(Math.max(1, properties.getParseQueueCapacity()));
        executor.setKeepAliveSeconds(Math.max(1, properties.getParseKeepAliveSeconds()));
        executor.setThreadNamePrefix("kb-parse-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        log.info("Block2 解析线程池已初始化: core={}, max={}, queue={}",
                executor.getCorePoolSize(), executor.getMaxPoolSize(), properties.getParseQueueCapacity());
        return executor;
    }
}
