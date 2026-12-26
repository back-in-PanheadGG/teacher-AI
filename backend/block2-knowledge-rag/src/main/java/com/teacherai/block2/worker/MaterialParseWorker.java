package com.teacherai.block2.worker;

import com.teacherai.block2.config.ConditionalOnRealKnowledgeRag;
import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.config.KnowledgeRagConfiguration;
import com.teacherai.block2.index.VectorIndexService;
import com.teacherai.block2.parser.MaterialParseException;
import com.teacherai.block2.parser.MaterialParser;
import com.teacherai.block2.parser.MaterialParserRegistry;
import com.teacherai.block2.parser.ParsedDocument;
import com.teacherai.block2.parser.TextNormalizer;
import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.service.ChunkDraft;
import com.teacherai.block2.service.MaterialStorageService;
import com.teacherai.block2.service.SlidingWindowChunker;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.knowledge.MaterialStatus;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 区块 2 后台异步解析工作器：驱动「解析(20%) -> 切片(25%) -> 批量向量化(60%) -> 就绪(100%)」全流水线并兜底异常。 */
@Component
@ConditionalOnRealKnowledgeRag
public class MaterialParseWorker {

    private static final Logger log = LoggerFactory.getLogger(MaterialParseWorker.class);
    private static final int PROGRESS_PARSE_DONE = 20;
    private static final int PROGRESS_CHUNK_DONE = 25;
    private static final int PROGRESS_EMBED_DONE = 60;

    private final ThreadPoolTaskExecutor executor;
    private final KbMaterialRepository materialRepository;
    private final KbChunkRepository chunkRepository;
    private final MaterialParserRegistry parserRegistry;
    private final MaterialStorageService storageService;
    private final SlidingWindowChunker chunker;
    private final VectorIndexService vectorIndexService;
    private final TaskEventPublisher taskEventPublisher;
    private final KnowledgeProperties properties;
    private final ConcurrentHashMap<String, String> activeTasksByMaterialId = new ConcurrentHashMap<>();

    public MaterialParseWorker(@Qualifier(KnowledgeRagConfiguration.PARSE_EXECUTOR_BEAN) ThreadPoolTaskExecutor executor,
                               KbMaterialRepository materialRepository,
                               KbChunkRepository chunkRepository,
                               MaterialParserRegistry parserRegistry,
                               MaterialStorageService storageService,
                               SlidingWindowChunker chunker,
                               VectorIndexService vectorIndexService,
                               TaskEventPublisher taskEventPublisher,
                               KnowledgeProperties properties) {
        this.executor = executor;
        this.materialRepository = materialRepository;
        this.chunkRepository = chunkRepository;
        this.parserRegistry = parserRegistry;
        this.storageService = storageService;
        this.chunker = chunker;
        this.vectorIndexService = vectorIndexService;
        this.taskEventPublisher = taskEventPublisher;
        this.properties = properties;
    }

    /** 登记在途解析任务 ID（事务提交前由 MaterialService 原子占位，供并发重复上传直接复用真实原任务）。 */
    public void registerActiveTask(String materialId, String taskId) {
        if (materialId != null && taskId != null) {
            activeTasksByMaterialId.put(materialId, taskId);
        }
    }

    /** 查询指定资料当前正在执行的真实解析任务 ID。 */
    public Optional<String> findActiveTaskId(String materialId) {
        return materialId == null ? Optional.empty() : Optional.ofNullable(activeTasksByMaterialId.get(materialId));
    }

    /** 原子尝试登记在途任务（幂等恢复用）：若尚未有活跃任务则登记并返回 true。 */
    public boolean tryRegisterActiveTask(String materialId, String taskId) {
        if (materialId == null || taskId == null) {
            return false;
        }
        return activeTasksByMaterialId.putIfAbsent(materialId, taskId) == null;
    }

    /** 幂等投递：仅当该资料尚未处于本进程活跃解析中时才提交，避免重复恢复或重复启动产生重复解析。 */
    public boolean submitIfNotActive(String materialId, String taskId) {
        if (!tryRegisterActiveTask(materialId, taskId)) {
            return false;
        }
        try {
            executor.execute(() -> process(materialId, taskId));
            return true;
        } catch (RuntimeException ex) {
            log.error("恢复解析任务投递失败 materialId={}: {}", materialId, ex.getMessage());
            failGracefully(materialId, taskId, 0, "解析任务投递失败: " + ex.getMessage());
            clearActiveTask(materialId, taskId);
            return false;
        }
    }

    /** 清理异常路径或任务结束后的在途映射。 */
    public void clearActiveTask(String materialId, String taskId) {
        if (materialId != null && taskId != null) {
            activeTasksByMaterialId.remove(materialId, taskId);
        }
    }

    /** 投递解析任务至有界线程池（需在 kb_material 事务提交后调用）。 */
    public void submit(String materialId, String taskId) {
        registerActiveTask(materialId, taskId);
        try {
            executor.execute(() -> process(materialId, taskId));
        } catch (RuntimeException ex) {
            log.error("解析任务投递失败 materialId={}: {}", materialId, ex.getMessage());
            failGracefully(materialId, taskId, 0, "解析任务投递失败: " + ex.getMessage());
            clearActiveTask(materialId, taskId);
        }
    }

    /** 执行单份资料解析流水线，所有异常就地转为 FAILED 不逃逸线程。 */
    void process(String materialId, String taskId) {
        int progress = 0;
        long startedAt = System.currentTimeMillis();
        try {
            Optional<KbMaterialEntity> found = materialRepository.findById(materialId);
            if (found.isEmpty()) {
                publish(taskId, 0, TaskStatus.FAILED, "资料已被删除，解析任务取消", Map.of("materialId", materialId));
                return;
            }
            KbMaterialEntity material = found.get();
            String fileName = material.getFileName();

            updateStatus(materialId, MaterialStatus.PARSING, null, 0);
            publish(taskId, 5, TaskStatus.RUNNING, "开始解析《" + fileName + "》", null);

            MaterialParser parser = parserRegistry.require(material.getFileType());
            Path file = storageService.resolve(material.getFilePath());
            if (!Files.exists(file)) {
                throw new MaterialParseException("原件文件已丢失: " + material.getFilePath());
            }

            ParsedDocument document = parser.parse(file, material.getFileType());
            progress = PROGRESS_PARSE_DONE;
            publish(taskId, progress, TaskStatus.RUNNING,
                    "已从《" + fileName + "》提取 " + document.segments().size() + " 段原文（约 "
                            + document.totalChars() + " 字），并保留页码/时间定位", null);

            List<ChunkDraft> drafts = chunker.chunkDocument(document);
            if (drafts.isEmpty()) {
                throw new MaterialParseException("切片后没有有效正文，请检查资料内容是否为空");
            }
            progress = PROGRESS_CHUNK_DONE;
            publish(taskId, progress, TaskStatus.RUNNING,
                    "滑动窗口切片完成，共 " + drafts.size() + " 片（窗口 "
                            + properties.getChunkMaxChars() + " 字 / 重叠 "
                            + properties.getChunkOverlapChars() + " 字），开始批量向量化", null);

            int chunkCount;
            boolean degradedKeywordOnly = false;
            String degradedReason = null;
            try {
                chunkCount = vectorIndexService.buildAndIndex(drafts, material, percent -> {
                    int overall = PROGRESS_CHUNK_DONE
                            + (int) Math.round(percent * (PROGRESS_EMBED_DONE - PROGRESS_CHUNK_DONE) / 100.0);
                    publish(taskId, overall, TaskStatus.RUNNING, "批量向量化进度 " + percent + "%", null);
                });
            } catch (Exception embedEx) {
                if (!properties.isKeywordFallbackOnEmbedError()) {
                    throw embedEx;
                }
                degradedKeywordOnly = true;
                degradedReason = describe(embedEx);
                log.warn("向量服务不可用，按配置降级为关键词索引 materialId={}: {}", materialId, degradedReason);
                publish(taskId, PROGRESS_EMBED_DONE, TaskStatus.RUNNING,
                        "向量服务不可用，已显式降级为关键词索引模式",
                        Map.of("materialId", materialId, "degradedMode", "KEYWORD_ONLY"));
                chunkCount = vectorIndexService.buildKeywordOnlyIndex(drafts, material);
            }
            progress = PROGRESS_EMBED_DONE;

            // 解析途中资料若已被并发删除，立即清理孤儿切片
            if (materialRepository.findById(materialId).isEmpty()) {
                chunkRepository.deleteAllByMaterialId(materialId);
                vectorIndexService.removeMaterial(materialId);
                publish(taskId, progress, TaskStatus.FAILED, "资料在解析过程中被删除，已回滚切片", Map.of("materialId", materialId));
                return;
            }

            updateStatus(materialId, MaterialStatus.READY,
                    degradedKeywordOnly ? TextNormalizer.truncate("已降级为关键词索引（向量服务不可用：" + degradedReason + "）", 1000) : null,
                    chunkCount);

            long elapsedSeconds = (System.currentTimeMillis() - startedAt) / 1000;
            if (elapsedSeconds > properties.getSlowParseWarnSeconds()) {
                log.warn("资料 {} 解析耗时 {}s，已超过性能红线 {}s", materialId, elapsedSeconds, properties.getSlowParseWarnSeconds());
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("materialId", materialId);
            payload.put("chunkCount", chunkCount);
            payload.put("status", MaterialStatus.READY.name());
            payload.put("elapsedSeconds", elapsedSeconds);
            if (degradedKeywordOnly) {
                payload.put("degradedMode", "KEYWORD_ONLY");
                payload.put("warning", degradedReason);
            }
            String doneMsg = degradedKeywordOnly
                    ? "《" + fileName + "》已建立 " + chunkCount + " 条切片（向量服务不可用，当前为关键词检索降级模式）"
                    : "《" + fileName + "》解析完成，共建立 " + chunkCount + " 条带定位证据切片";
            publish(taskId, 100, TaskStatus.SUCCEEDED, doneMsg, payload);
            log.info("资料解析完成 materialId={}, 切片={}, 降级关键词={}, 耗时={}ms",
                    materialId, chunkCount, degradedKeywordOnly, System.currentTimeMillis() - startedAt);
        } catch (Exception ex) {
            failGracefully(materialId, taskId, progress, describe(ex));
        } finally {
            clearActiveTask(materialId, taskId);
        }
    }

    private void failGracefully(String materialId, String taskId, int progress, String reason) {
        log.warn("资料解析失败 materialId={}: {}", materialId, reason);
        try {
            updateStatus(materialId, MaterialStatus.FAILED, TextNormalizer.truncate(reason, 1000), 0);
        } catch (Exception dbError) {
            log.error("写入解析失败状态时出错 materialId={}: {}", materialId, dbError.getMessage());
        }
        chunkRepository.deleteAllByMaterialId(materialId);
        vectorIndexService.removeMaterial(materialId);
        publish(taskId, progress, TaskStatus.FAILED, "解析失败: " + reason,
                materialId == null ? null : Map.of("materialId", materialId));
    }

    private void updateStatus(String materialId, MaterialStatus status, String errorMsg, int chunkCount) {
        materialRepository.findById(materialId).ifPresent(entity -> {
            entity.setStatus(status);
            entity.setErrorMsg(errorMsg);
            entity.setChunkCount(status == MaterialStatus.READY ? chunkCount : 0);
            entity.setUpdatedAt(Instant.now());
            materialRepository.save(entity);
        });
    }

    private void publish(String taskId, int progress, TaskStatus status, String message, Object payload) {
        if (taskId == null || taskId.isBlank()) {
            return;
        }
        try {
            taskEventPublisher.updateProgress(taskId, status, progress, message, payload);
        } catch (Exception ex) {
            log.debug("推送任务进度失败 taskId={}, status={}: {}", taskId, status, ex.getMessage());
        }
    }

    private String describe(Exception ex) {
        if (ex instanceof BusinessException || (ex instanceof MaterialParseException && ex.getMessage() != null)) {
            return ex.getMessage();
        }
        String message = ex.getMessage();
        return (message == null || message.isBlank()) ? ex.getClass().getSimpleName() : message;
    }
}
