package com.teacherai.block2.service;

import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.parser.MaterialParserRegistry;
import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbChunkEntity;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.worker.MaterialParseWorker;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.PageResult;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.MaterialStatus;
import com.teacherai.contract.knowledge.MaterialSummaryDTO;
import com.teacherai.contract.knowledge.MaterialUploadResponse;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 资料上传 / 列表 / 切片查看 / 删除 的应用服务。
 *
 * <p>上传接口的设计目标：<b>100ms 内秒回 materialId + taskId</b>。因此这里只做
 * “校验 → 落盘 → 写库(PENDING) → 建任务 → 投递线程池”，真正的解析全部异步进行。</p>
 *
 * <p>关键实现细节：<b>必须在事务提交之后再投递 Worker</b>。否则 Worker 抢到线程时
 * kb_material 的 INSERT 还没提交，Worker 会查不到资料而直接丢弃任务。
 * 这里用 {@link TransactionTemplate} 把“写库”与“投递”显式分成两步，规避该竞态。</p>
 */
@Service
public class MaterialService {

    private static final Logger log = LoggerFactory.getLogger(MaterialService.class);

    private static final String DEFAULT_USAGE_TAG = "参考课件";
    private static final String ID_PREFIX_MATERIAL = "mat-";
    private static final int MAX_USAGE_TAG_LENGTH = 32;
    /** 与 kb_material.file_name 列宽一致（VARCHAR(255)）。 */
    private static final int MAX_FILE_NAME_LENGTH = 255;
    private static final int MAX_PAGE_SIZE = 100;

    private final KbMaterialRepository materialRepository;
    private final KbChunkRepository chunkRepository;
    private final MaterialStorageService storageService;
    private final MaterialParserRegistry parserRegistry;
    private final VectorIndexService vectorIndexService;
    private final MaterialParseWorker parseWorker;
    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final TaskEventPublisher taskEventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final KnowledgeProperties properties;

    public MaterialService(KbMaterialRepository materialRepository,
                           KbChunkRepository chunkRepository,
                           MaterialStorageService storageService,
                           MaterialParserRegistry parserRegistry,
                           VectorIndexService vectorIndexService,
                           MaterialParseWorker parseWorker,
                           ProjectOwnershipChecker projectOwnershipChecker,
                           TaskEventPublisher taskEventPublisher,
                           TransactionTemplate transactionTemplate,
                           KnowledgeProperties properties) {
        this.materialRepository = materialRepository;
        this.chunkRepository = chunkRepository;
        this.storageService = storageService;
        this.parserRegistry = parserRegistry;
        this.vectorIndexService = vectorIndexService;
        this.parseWorker = parseWorker;
        this.projectOwnershipChecker = projectOwnershipChecker;
        this.taskEventPublisher = taskEventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;
    }

    /**
     * 上传一份资料并异步派发解析任务。
     *
     * @param projectId 项目 ID（调用前已校验归属）
     * @param file      上传文件
     * @param usageTag  引用用途标签（主教材 / 参考课件 / 实验指导 / 课堂视频）
     */
    public MaterialUploadResponse upload(String projectId, MultipartFile file, String usageTag) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_FILE, "上传资料文件不能为空");
        }
        if (file.getSize() > properties.getMaxFileSizeBytes()) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_FILE,
                    "单份资料不得超过 " + (properties.getMaxFileSizeBytes() / 1024 / 1024) + "MB");
        }

        String originalName = sanitizeFileName(file.getOriginalFilename());
        String extension = extractExtension(originalName);
        if (!parserRegistry.supports(extension)) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_FILE,
                    "不支持的文件格式 ." + extension + "，当前支持: " + String.join("/", parserRegistry.supportedExtensions()));
        }

        String tag = normalizeUsageTag(usageTag);
        String materialId = ID_PREFIX_MATERIAL + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        // ① 落盘 + 一次读流算 SHA-256（供秒传去重）
        MaterialStorageService.StoredFile stored = storageService.store(projectId, materialId, extension, file);
        try {
            // ② 事务内写库 + 建任务（提交后才会继续往下走）
            PreUploadResult prepared = transactionTemplate.execute(status ->
                    persistAndCreateTask(projectId, materialId, originalName, extension, tag, stored));
            if (prepared == null) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "资料入库失败");
            }
            if (prepared.reusedExisting()) {
                // 秒传命中：刚落的这份副本是多余的，删掉避免留下孤儿文件
                storageService.delete(stored.relativePath());
                return prepared.response();
            }
            // 事务已提交，此时再投递解析任务，Worker 一定读得到资料
            if (prepared.needsParse()) {
                parseWorker.submit(prepared.response().materialId(), prepared.response().taskId());
            }
            return prepared.response();
        } catch (RuntimeException ex) {
            // 入库或派发失败：把刚落盘的文件清理掉，不留下孤儿文件
            storageService.delete(stored.relativePath());
            throw ex;
        }
    }

    /**
     * 项目下的资料列表（按上传时间倒序）。
     */
    public List<MaterialSummaryDTO> listMaterials(String projectId) {
        List<MaterialSummaryDTO> result = new ArrayList<>();
        for (KbMaterialEntity entity : materialRepository.findByProjectIdOrderByCreatedAtDesc(projectId)) {
            result.add(toSummary(entity));
        }
        return result;
    }

    /**
     * 分页查看某份资料的切片（调试 / 前端“知识库切片”画布用）。
     */
    public PageResult<EvidenceChunkDTO> listChunks(String materialId, int page, int size) {
        KbMaterialEntity material = requireMaterial(materialId);
        projectOwnershipChecker.requireOwnedProject(material.getProjectId());

        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(MAX_PAGE_SIZE, size));
        Page<KbChunkEntity> chunkPage = chunkRepository.findByMaterialIdOrderByChunkIndexAsc(
                materialId, PageRequest.of(safePage, safeSize));
        List<EvidenceChunkDTO> items = chunkPage.getContent().stream()
                .map(chunk -> new EvidenceChunkDTO(
                        chunk.getChunkId(),
                        chunk.getMaterialId(),
                        material.getFileName(),
                        chunk.getChunkIndex(),
                        chunk.getContent(),
                        chunk.getSourceLocator(),
                        0.0))
                .toList();
        return new PageResult<>(items, chunkPage.getTotalElements(), safePage, safeSize);
    }

    /**
     * 删除资料：同步清理 原件文件 + kb_material + kb_chunk + 内存向量索引。
     *
     * <p>解析中的资料拒绝删除（40902），避免 Worker 写到一半文件被删导致状态错乱。</p>
     */
    public boolean deleteMaterial(String materialId) {
        // 主线程先做归属校验（需要教师上下文）与一次快速失败，真正的一致性判断放进事务内
        KbMaterialEntity material = requireMaterial(materialId);
        projectOwnershipChecker.requireOwnedProject(material.getProjectId());
        String filePath = material.getFilePath();

        Boolean committed = transactionTemplate.execute(status -> {
            // 事务内重新查询并复核状态：避免「查询后、删库前」Worker 恰好切到 PARSING 的竞态
            KbMaterialEntity current = materialRepository.findById(materialId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.MATERIAL_NOT_FOUND,
                            "资料不存在: " + materialId));
            if (current.getStatus() == MaterialStatus.PARSING) {
                throw new BusinessException(ErrorCode.MATERIAL_PARSING_LOCKED,
                        "资料《" + current.getFileName() + "》正在解析中，请等待完成后再删除");
            }
            chunkRepository.deleteAllByMaterialId(materialId);
            materialRepository.delete(current);
            return Boolean.TRUE;
        });

        // 事务提交后再做不可回滚的副作用（删文件、清缓存）
        boolean fileDeleted = storageService.delete(filePath);
        vectorIndexService.removeMaterial(materialId);
        log.info("资料已删除: materialId={}, 原件删除={}", materialId, fileDeleted);
        return Boolean.TRUE.equals(committed);
    }

    /**
     * 供 Worker 使用：按 ID 取资料，不存在时返回空（资料可能已被并发删除）。
     */
    public Optional<KbMaterialEntity> findMaterial(String materialId) {
        return materialRepository.findById(materialId);
    }

    /**
     * 取资料，不存在抛 40403。
     */
    public KbMaterialEntity requireMaterial(String materialId) {
        if (materialId == null || materialId.isBlank()) {
            throw new BusinessException(ErrorCode.MATERIAL_NOT_FOUND, "资料 ID 不能为空");
        }
        return materialRepository.findById(materialId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MATERIAL_NOT_FOUND, "资料不存在: " + materialId));
    }

    private PreUploadResult persistAndCreateTask(String projectId, String materialId, String fileName,
                                                 String extension, String usageTag,
                                                 MaterialStorageService.StoredFile stored) {
        // 秒传：同项目内已存在同 SHA-256 且 READY 的资料时直接复用，不再重复解析
        Optional<KbMaterialEntity> duplicate = materialRepository
                .findFirstByProjectIdAndSha256AndStatusOrderByCreatedAtAsc(projectId, stored.sha256(), MaterialStatus.READY);
        if (duplicate.isPresent()) {
            KbMaterialEntity existing = duplicate.get();
            String reusedTaskId = taskEventPublisher.createTask(projectId, TaskType.PARSE,
                    "检测到与《" + existing.getFileName() + "》内容完全一致（SHA-256 相同），直接复用已有解析结果");
            taskEventPublisher.updateProgress(reusedTaskId, TaskStatus.SUCCEEDED, 100,
                    "秒传命中：复用《" + existing.getFileName() + "》的 " + existing.getChunkCount() + " 条证据切片",
                    Map.of("materialId", existing.getMaterialId(),
                            "chunkCount", existing.getChunkCount(),
                            "deduplicated", true,
                            "status", "READY"));
            log.info("秒传命中: projectId={}, 新文件={} 复用资料={}", projectId, fileName, existing.getMaterialId());
            return new PreUploadResult(
                    new MaterialUploadResponse(existing.getMaterialId(), reusedTaskId, MaterialStatus.READY),
                    true, false);
        }

        Instant now = Instant.now();
        KbMaterialEntity entity = new KbMaterialEntity();
        entity.setMaterialId(materialId);
        entity.setProjectId(projectId);
        entity.setFileName(fileName);
        entity.setFileType(extension);
        entity.setUsageTag(usageTag);
        entity.setFilePath(stored.relativePath());
        entity.setSha256(stored.sha256());
        entity.setStatus(MaterialStatus.PENDING);
        entity.setChunkCount(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        materialRepository.save(entity);

        String taskId = taskEventPublisher.createTask(projectId, TaskType.PARSE,
                "收到资料《" + fileName + "》，排队解析中");
        return new PreUploadResult(
                new MaterialUploadResponse(materialId, taskId, MaterialStatus.PENDING), false, true);
    }

    private MaterialSummaryDTO toSummary(KbMaterialEntity entity) {
        return new MaterialSummaryDTO(
                entity.getMaterialId(),
                entity.getProjectId(),
                entity.getFileName(),
                entity.getFileType(),
                entity.getUsageTag(),
                entity.getStatus(),
                entity.getChunkCount(),
                entity.getErrorMsg(),
                entity.getCreatedAt()
        );
    }

    /**
     * 事务内准备结果。
     *
     * @param response       直接回前端的响应体
     * @param reusedExisting 是否命中 SHA-256 秒传（命中时刚落的副本文件要删掉）
     * @param needsParse     事务提交后是否需要投递解析 Worker
     */
    private record PreUploadResult(MaterialUploadResponse response, boolean reusedExisting, boolean needsParse) {
    }

    private String normalizeUsageTag(String usageTag) {
        String tag = (usageTag == null || usageTag.isBlank()) ? DEFAULT_USAGE_TAG : usageTag.strip();
        return tag.length() <= MAX_USAGE_TAG_LENGTH ? tag : tag.substring(0, MAX_USAGE_TAG_LENGTH);
    }

    /**
     * 归一化文件名：去掉客户端可能带上的路径前缀，并截断到 kb_material.file_name 的列宽（255）。
     *
     * <p>截断时必须保留扩展名：扩展名决定了用哪个解析器，丢了扩展名就等于把资料变成不可解析的
     * 垃圾数据。所以策略是“截主干、留后缀”。</p>
     */
    private String sanitizeFileName(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            return "unnamed-material";
        }
        String name = originalName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.strip();
        if (name.isBlank()) {
            return "unnamed-material";
        }
        if (name.length() <= MAX_FILE_NAME_LENGTH) {
            return name;
        }
        int dot = name.lastIndexOf('.');
        String extension = (dot > 0 && dot < name.length() - 1) ? name.substring(dot) : "";
        // 防止出现「扩展名本身就把列宽占满」的极端情况
        if (extension.length() >= MAX_FILE_NAME_LENGTH) {
            return name.substring(0, MAX_FILE_NAME_LENGTH);
        }
        int keep = MAX_FILE_NAME_LENGTH - extension.length();
        String truncated = name.substring(0, keep) + extension;
        log.warn("文件名超长已截断({} -> {}): {}", name.length(), truncated.length(), truncated);
        return truncated;
    }

    private String extractExtension(String fileName) {
        int idx = fileName.lastIndexOf('.');
        if (idx < 0 || idx == fileName.length() - 1) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_FILE, "文件缺少扩展名，无法判定格式: " + fileName);
        }
        return fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }
}
