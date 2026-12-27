package com.teacherai.block2.service;

import com.teacherai.block2.config.ConditionalOnRealKnowledgeRag;
import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.index.VectorIndexService;
import com.teacherai.block2.parser.MaterialParserRegistry;
import com.teacherai.block2.parser.TextNormalizer;
import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbChunkEntity;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.worker.MaterialParseWorker;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** 区块 2 资料应用服务：负责上传秒传去重、事务提交后投递解析、切片分页查看与一致性删除。 */
@Service
@ConditionalOnRealKnowledgeRag
public class MaterialService {

    private static final Logger log = LoggerFactory.getLogger(MaterialService.class);
    private static final String DEFAULT_USAGE_TAG = "参考课件";
    private static final int MAX_USAGE_TAG_LENGTH = 32;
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
    private final Object[] uploadLocks = java.util.stream.IntStream.range(0, 128).mapToObj(i -> new Object()).toArray();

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

    /** 上传资料：校验 -> 落盘算摘要 -> 事务入库(PENDING) -> 事务提交后投递异步 Worker。 */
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
        String materialId = IdGenerator.prefixed("mat-", 16);
        MaterialStorageService.StoredFile stored = storageService.store(projectId, materialId, extension, file);
        Object lock = uploadLocks[Math.floorMod((projectId + ":" + stored.sha256()).hashCode(), uploadLocks.length)];
        try {
            PreUploadResult prepared;
            synchronized (lock) {
                prepared = transactionTemplate.execute(status ->
                        persistAndCreateTask(projectId, materialId, originalName, extension, tag, stored));
                if (prepared == null) {
                    throw new BusinessException(ErrorCode.INTERNAL_ERROR, "资料入库失败");
                }
                if (prepared.needsParse()) {
                    // 在释放并发上传锁前先登记真实在途 taskId，确保紧随其后的并发重复上传复用该真实任务
                    parseWorker.registerActiveTask(prepared.response().materialId(), prepared.response().taskId());
                }
            }
            if (prepared.reusedExisting()) {
                storageService.delete(stored.relativePath());
            }
            if (prepared.needsParse()) {
                parseWorker.submit(prepared.response().materialId(), prepared.response().taskId());
            }
            return prepared.response();
        } catch (RuntimeException ex) {
            storageService.delete(stored.relativePath());
            throw ex;
        }
    }

    /** 查询项目下全部资料（按上传时间倒序）。 */
    public List<MaterialSummaryDTO> listMaterials(String projectId) {
        return materialRepository.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                .map(this::toSummary)
                .toList();
    }

    /** 分页查看指定资料的证据切片（校验项目归属）。 */
    public PageResult<EvidenceChunkDTO> listChunks(String materialId, int page, int size) {
        KbMaterialEntity material = requireMaterial(materialId);
        projectOwnershipChecker.requireOwnedProject(material.getProjectId());

        int safePage = Math.max(0, page);
        int safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        Page<KbChunkEntity> chunkPage = chunkRepository.findByMaterialIdOrderByChunkIndexAsc(
                materialId, PageRequest.of(safePage, safeSize));
        List<EvidenceChunkDTO> items = chunkPage.getContent().stream()
                .map(chunk -> new EvidenceChunkDTO(
                        chunk.getChunkId(), chunk.getMaterialId(), material.getFileName(),
                        chunk.getChunkIndex(), chunk.getContent(), chunk.getSourceLocator(), 0.0, chunk.getSectionTitle()))
                .toList();
        return new PageResult<>(items, chunkPage.getTotalElements(), safePage, safeSize);
    }

    /** 失败重试或重新索引：基于已存储原件重建切片与向量索引（排队或解析中均返回 40902，防并发重建重复切片）。 */
    public MaterialUploadResponse reindex(String materialId) {
        KbMaterialEntity material = requireMaterial(materialId);
        projectOwnershipChecker.requireOwnedProject(material.getProjectId());

        MaterialUploadResponse response = transactionTemplate.execute(status -> {
            KbMaterialEntity current = materialRepository.findById(materialId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.MATERIAL_NOT_FOUND, "资料不存在: " + materialId));
            if (current.getStatus() == MaterialStatus.PARSING
                    || current.getStatus() == MaterialStatus.PENDING
                    || parseWorker.findActiveTaskId(materialId).isPresent()) {
                throw new BusinessException(ErrorCode.MATERIAL_PARSING_LOCKED,
                        "资料《" + current.getFileName() + "》正在排队或解析中，请稍后再试");
            }
            java.nio.file.Path file = storageService.resolve(current.getFilePath());
            if (!java.nio.file.Files.exists(file)) {
                throw new BusinessException(ErrorCode.PARSE_FAILED,
                        "原件文件已不存在，请重新上传资料《" + current.getFileName() + "》");
            }
            // 使用条件更新原子占位，避免并发 reindex 同时越过 PENDING/PARSING 校验导致重复任务与切片竞争
            int claimed = materialRepository.transitionStatusIfNotIn(
                    materialId, MaterialStatus.PENDING, Instant.now(),
                    List.of(MaterialStatus.PENDING, MaterialStatus.PARSING));
            if (claimed == 0) {
                throw new BusinessException(ErrorCode.MATERIAL_PARSING_LOCKED,
                        "资料《" + current.getFileName() + "》正在排队或解析中，请稍后再试");
            }
            String taskId = taskEventPublisher.createTask(
                    current.getProjectId(), TaskType.PARSE,
                    "开始重新解析与向量化《" + current.getFileName() + "》",
                    Map.of("materialId", current.getMaterialId()));
            if (!parseWorker.tryRegisterActiveTask(current.getMaterialId(), taskId)) {
                throw new BusinessException(ErrorCode.MATERIAL_PARSING_LOCKED,
                        "资料《" + current.getFileName() + "》正在排队或解析中，请稍后再试");
            }
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCompletion(int txStatus) {
                                if (txStatus != STATUS_COMMITTED) {
                                    parseWorker.clearActiveTask(current.getMaterialId(), taskId);
                                }
                            }
                        });
            }
            return new MaterialUploadResponse(current.getMaterialId(), taskId, MaterialStatus.PENDING);
        });
        if (response == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "重建索引任务提交失败");
        }
        parseWorker.submit(response.materialId(), response.taskId());
        return response;
    }

    /** 删除资料：事务内校验非 PARSING 后删表，提交后同步清理原件与内存索引。 */
    public boolean deleteMaterial(String materialId) {
        KbMaterialEntity material = requireMaterial(materialId);
        projectOwnershipChecker.requireOwnedProject(material.getProjectId());
        String filePath = material.getFilePath();

        Boolean committed = transactionTemplate.execute(status -> {
            KbMaterialEntity current = materialRepository.findById(materialId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.MATERIAL_NOT_FOUND, "资料不存在: " + materialId));
            if (current.getStatus() == MaterialStatus.PARSING) {
                throw new BusinessException(ErrorCode.MATERIAL_PARSING_LOCKED,
                        "资料《" + current.getFileName() + "》正在解析中，请等待完成后再删除");
            }
            chunkRepository.deleteAllByMaterialId(materialId);
            materialRepository.delete(current);
            return Boolean.TRUE;
        });

        boolean fileDeleted = storageService.delete(filePath);
        vectorIndexService.removeMaterial(materialId);
        log.info("资料已删除: materialId={}, 原件删除={}", materialId, fileDeleted);
        return Boolean.TRUE.equals(committed);
    }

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
        // 同项目内同 SHA-256 且已 READY 或正在解析（PENDING/PARSING）直接去重复用，防止并发重复上传产生冗余切片
        Optional<KbMaterialEntity> duplicate = materialRepository
                .findFirstByProjectIdAndSha256AndStatusInOrderByCreatedAtAsc(
                        projectId, stored.sha256(), List.of(MaterialStatus.READY, MaterialStatus.PARSING, MaterialStatus.PENDING));
        if (duplicate.isPresent()) {
            KbMaterialEntity existing = duplicate.get();
            if (existing.getStatus() == MaterialStatus.READY) {
                String reusedTaskId = taskEventPublisher.createTask(projectId, TaskType.PARSE,
                        "检测到与《" + existing.getFileName() + "》内容完全一致（SHA-256 相同），直接复用已有解析结果",
                        Map.of("materialId", existing.getMaterialId()));
                taskEventPublisher.updateProgress(reusedTaskId, TaskStatus.SUCCEEDED, 100,
                        "秒传命中：复用《" + existing.getFileName() + "》的 " + existing.getChunkCount() + " 条证据切片",
                        Map.of("materialId", existing.getMaterialId(), "chunkCount", existing.getChunkCount(),
                                "deduplicated", true, "status", "READY"));
                log.info("秒传命中: projectId={}, 新文件={} 复用资料={}", projectId, fileName, existing.getMaterialId());
                return new PreUploadResult(
                        new MaterialUploadResponse(existing.getMaterialId(), reusedTaskId, MaterialStatus.READY), true, false);
            }
            Optional<String> activeTaskId = parseWorker.findActiveTaskId(existing.getMaterialId());
            if (activeTaskId.isPresent()) {
                log.info("并发重复上传去重: projectId={}, 新文件={} 复用在途资料={} 与真实原任务={}",
                        projectId, fileName, existing.getMaterialId(), activeTaskId.get());
                return new PreUploadResult(
                        new MaterialUploadResponse(existing.getMaterialId(), activeTaskId.get(), existing.getStatus()),
                        true, false);
            }
            // 检查是否存在跨重启遗留的持久化未完成任务：优先复用原 taskId 恢复执行（并终结多余旧任务），绝不留悬空任务
            List<com.teacherai.contract.task.AsyncTaskDTO> persistedForMaterial = taskEventPublisher
                    .findIncompleteTasks(TaskType.PARSE).stream()
                    .filter(t -> existing.getMaterialId().equals(extractMaterialId(t.payload())))
                    .toList();
            if (!persistedForMaterial.isEmpty()) {
                var latestTask = persistedForMaterial.getLast();
                for (int i = 0; i < persistedForMaterial.size() - 1; i++) {
                    var stale = persistedForMaterial.get(i);
                    try {
                        taskEventPublisher.updateProgress(stale.taskId(), TaskStatus.FAILED, stale.progress(),
                                "重复遗留解析任务已取消，已收敛至任务 " + latestTask.taskId(),
                                Map.of("materialId", existing.getMaterialId(), "supersededBy", latestTask.taskId()));
                    } catch (RuntimeException ignored) {
                    }
                }
                log.info("复用持久化未完成任务恢复解析: projectId={}, materialId={}, taskId={}",
                        projectId, existing.getMaterialId(), latestTask.taskId());
                return new PreUploadResult(
                        new MaterialUploadResponse(existing.getMaterialId(), latestTask.taskId(), existing.getStatus()),
                        true, true);
            }
            // 若数据库遗留无 task 关联的孤儿 PENDING/PARSING（如旧版写入），为其补发带 materialId 关联的真实解析任务
            String resumedTaskId = taskEventPublisher.createTask(projectId, TaskType.PARSE,
                    "检测到《" + existing.getFileName() + "》未完成解析，重新投递解析任务",
                    Map.of("materialId", existing.getMaterialId()));
            log.info("恢复未完成解析资料: projectId={}, materialId={}, taskId={}",
                    projectId, existing.getMaterialId(), resumedTaskId);
            return new PreUploadResult(
                    new MaterialUploadResponse(existing.getMaterialId(), resumedTaskId, existing.getStatus()),
                    true, true);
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
                "收到资料《" + fileName + "》，排队解析中",
                Map.of("materialId", materialId));
        return new PreUploadResult(new MaterialUploadResponse(materialId, taskId, MaterialStatus.PENDING), false, true);
    }

    private static String extractMaterialId(Object payload) {
        if (payload instanceof Map<?, ?> map) {
            Object val = map.get("materialId");
            return val == null ? null : String.valueOf(val);
        }
        return null;
    }

    private MaterialSummaryDTO toSummary(KbMaterialEntity e) {
        return new MaterialSummaryDTO(
                e.getMaterialId(), e.getProjectId(), e.getFileName(), e.getFileType(),
                e.getUsageTag(), e.getStatus(), e.getChunkCount(), e.getErrorMsg(), e.getCreatedAt()
        );
    }

    private record PreUploadResult(MaterialUploadResponse response, boolean reusedExisting, boolean needsParse) {
    }

    private String normalizeUsageTag(String usageTag) {
        String tag = (usageTag == null || usageTag.isBlank()) ? DEFAULT_USAGE_TAG : usageTag.strip();
        return tag.length() <= MAX_USAGE_TAG_LENGTH ? tag : tag.substring(0, MAX_USAGE_TAG_LENGTH);
    }

    /** 清洗路径前缀并按 VARCHAR(255) 截断主干、保留扩展名。 */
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
        if (name.length() <= TextNormalizer.MAX_TITLE_LENGTH) {
            return name;
        }
        int dot = name.lastIndexOf('.');
        String ext = (dot > 0 && dot < name.length() - 1) ? name.substring(dot) : "";
        if (ext.length() >= TextNormalizer.MAX_TITLE_LENGTH) {
            return name.substring(0, TextNormalizer.MAX_TITLE_LENGTH);
        }
        String truncated = name.substring(0, TextNormalizer.MAX_TITLE_LENGTH - ext.length()) + ext;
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
