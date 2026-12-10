package com.teacherai.block2.worker;

import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.config.KnowledgeRagConfiguration;
import com.teacherai.block2.parser.MaterialParseException;
import com.teacherai.block2.parser.MaterialParser;
import com.teacherai.block2.parser.MaterialParserRegistry;
import com.teacherai.block2.parser.ParsedDocument;
import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.service.ChunkDraft;
import com.teacherai.block2.service.MaterialStorageService;
import com.teacherai.block2.service.SlidingWindowChunker;
import com.teacherai.block2.service.VectorIndexService;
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

/**
 * 异步解析 Worker：区块 2 的“后台流水线”。
 *
 * <p>完整状态机：</p>
 * <pre>
 *   kb_material:  PENDING ──► PARSING ──► READY
 *                                  └───► FAILED（写 error_msg）
 *   sys_async_task: 5% 开始 → 20% 文本提取完成 → 25%~60% 批量向量化 → 100% 索引就绪
 * </pre>
 *
 * <p>两条硬性纪律：</p>
 * <ol>
 *   <li><b>绝不把异常抛出线程</b>：整个 {@code process} 只有一层 try-catch 兜底，
 *       任何异常都会转成 FAILED + SSE 推送，线程池不会因为一个坏文件而丢掉线程。</li>
 *   <li><b>业务异常与系统异常分开措辞</b>：{@link BusinessException} 的 message 可以直接给教师看，
 *       其余异常统一包成“解析失败：xxx”，避免把堆栈信息泄露到前端。</li>
 * </ol>
 */
@Component
public class MaterialParseWorker {

    private static final Logger log = LoggerFactory.getLogger(MaterialParseWorker.class);

    /** 向量化阶段在整体进度中的区间：25% → 60%（任务书要求 60% 时切片向量化完成）。 */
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

    /**
     * 把解析任务投递到有界线程池。调用点必须保证 kb_material 已提交（见 MaterialService）。
     */
    public void submit(String materialId, String taskId) {
        try {
            executor.execute(() -> process(materialId, taskId));
        } catch (RuntimeException ex) {
            // 线程池关闭或队列拒绝（CallerRunsPolicy 一般不会走到这里），兜底标记失败
            log.error("解析任务投递失败 materialId={}: {}", materialId, ex.getMessage());
            failGracefully(materialId, taskId, 0, "解析任务投递失败: " + ex.getMessage());
        }
    }

    /**
     * 同步执行解析流水线（包内可见，便于集成测试直接驱动、不依赖线程调度）。
     */
    void process(String materialId, String taskId) {
        int progress = 0;
        long startedAt = System.currentTimeMillis();
        try {
            Optional<KbMaterialEntity> found = materialRepository.findById(materialId);
            if (found.isEmpty()) {
                log.info("资料 {} 已被删除，跳过解析", materialId);
                publish(taskId, 0, TaskStatus.FAILED, "资料已被删除，解析任务取消");
                return;
            }
            KbMaterialEntity material = found.get();
            String fileName = material.getFileName();

            updateStatus(materialId, MaterialStatus.PARSING, null, 0);
            publish(taskId, 5, TaskStatus.RUNNING, "开始解析《" + fileName + "》");

            MaterialParser parser = parserRegistry.require(material.getFileType());
            Path file = storageService.resolve(material.getFilePath());
            if (!Files.exists(file)) {
                throw new MaterialParseException("原件文件已丢失: " + material.getFilePath());
            }

            ParsedDocument document = parser.parse(file, material.getFileType());
            progress = PROGRESS_PARSE_DONE;
            publish(taskId, progress, TaskStatus.RUNNING,
                    "已从《" + fileName + "》提取 " + document.segments().size() + " 段原文（约 "
                            + document.totalChars() + " 字），并保留页码/时间定位");

            List<ChunkDraft> drafts = chunker.chunkDocument(document);
            if (drafts.isEmpty()) {
                throw new MaterialParseException("切片后没有有效正文，请检查资料内容是否为空");
            }
            progress = PROGRESS_CHUNK_DONE;
            publish(taskId, progress, TaskStatus.RUNNING,
                    "滑动窗口切片完成，共 " + drafts.size() + " 片（窗口 "
                            + properties.getChunkMaxChars() + " 字 / 重叠 "
                            + properties.getChunkOverlapChars() + " 字），开始批量向量化");

            int chunkCount = vectorIndexService.buildAndIndex(drafts, material, percent -> {
                int overall = PROGRESS_CHUNK_DONE
                        + (int) Math.round(percent * (PROGRESS_EMBED_DONE - PROGRESS_CHUNK_DONE) / 100.0);
                publish(taskId, overall, TaskStatus.RUNNING, "批量向量化进度 " + percent + "%");
            });
            progress = PROGRESS_EMBED_DONE;

            // 解析期间资料可能被删除：补救式清理，避免留下孤儿切片
            if (materialRepository.findById(materialId).isEmpty()) {
                chunkRepository.deleteAllByMaterialId(materialId);
                vectorIndexService.removeMaterial(materialId);
                publish(taskId, progress, TaskStatus.FAILED, "资料在解析过程中被删除，已回滚切片");
                return;
            }

            updateStatus(materialId, MaterialStatus.READY, null, chunkCount);

            long elapsedSeconds = (System.currentTimeMillis() - startedAt) / 1000;
            if (elapsedSeconds > properties.getSlowParseWarnSeconds()) {
                log.warn("资料 {} 解析耗时 {}s，已超过性能红线 {}s",
                        materialId, elapsedSeconds, properties.getSlowParseWarnSeconds());
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("materialId", materialId);
            payload.put("chunkCount", chunkCount);
            payload.put("status", MaterialStatus.READY.name());
            payload.put("elapsedSeconds", elapsedSeconds);
            publish(taskId, 100, TaskStatus.SUCCEEDED,
                    "《" + fileName + "》解析完成，共建立 " + chunkCount + " 条带定位证据切片", payload);

            log.info("资料解析完成 materialId={}, 切片={}, 耗时={}ms",
                    materialId, chunkCount, System.currentTimeMillis() - startedAt);
        } catch (Exception ex) {
            failGracefully(materialId, taskId, progress, describe(ex));
        }
    }

    /**
     * 统一失败处理：资料置 FAILED + 写 error_msg + SSE 推送。绝不重新抛出。
     */
    private void failGracefully(String materialId, String taskId, int progress, String reason) {
        log.warn("资料解析失败 materialId={}: {}", materialId, reason);
        try {
            materialRepository.findById(materialId).ifPresent(entity -> {
                entity.setStatus(MaterialStatus.FAILED);
                entity.setErrorMsg(truncate(reason, 1000));
                entity.setChunkCount(0);
                entity.setUpdatedAt(Instant.now());
                materialRepository.save(entity);
            });
        } catch (Exception dbError) {
            log.error("写入解析失败状态时出错 materialId={}: {}", materialId, dbError.getMessage());
        }
        chunkRepository.deleteAllByMaterialId(materialId);
        vectorIndexService.removeMaterial(materialId);
        publish(taskId, progress, TaskStatus.FAILED, "解析失败: " + reason);
    }

    private void updateStatus(String materialId, MaterialStatus status, String errorMsg, int chunkCount) {
        materialRepository.findById(materialId).ifPresent(entity -> {
            entity.setStatus(status);
            entity.setErrorMsg(errorMsg);
            if (status == MaterialStatus.READY) {
                entity.setChunkCount(chunkCount);
            }
            entity.setUpdatedAt(Instant.now());
            materialRepository.save(entity);
        });
    }

    /**
     * 推送 SSE 进度。任务可能因重复终态而抛异常（例如前端手动取消），
     * 这里吞掉异常并记日志，绝不让“推送失败”反过来毁掉解析主流程。
     */
    private void publish(String taskId, int progress, TaskStatus status, String message) {
        publish(taskId, progress, status, message, null);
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
        if (ex instanceof BusinessException businessException) {
            return businessException.getMessage();
        }
        if (ex instanceof MaterialParseException && ex.getMessage() != null) {
            return ex.getMessage();
        }
        String message = ex.getMessage();
        return (message == null || message.isBlank()) ? ex.getClass().getSimpleName() : message;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
