package com.teacherai.block2.index;

import com.teacherai.block2.config.ConditionalOnRealKnowledgeRag;
import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.parser.MaterialParseException;
import com.teacherai.block2.parser.SourceLocator;
import com.teacherai.block2.parser.TextNormalizer;
import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.entity.KbChunkEntity;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.service.ChunkDraft;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.model.ModelAdapterClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

/** 本地向量索引服务：批量向量化落库 kb_chunk，并以 ConcurrentHashMap + 项目级细粒度锁懒加载支撑余弦检索。 */
@Service
@ConditionalOnRealKnowledgeRag
public class VectorIndexService {

    private static final Logger log = LoggerFactory.getLogger(VectorIndexService.class);
    private static final int MAX_SOURCE_LOCATOR_LENGTH = 64;

    private final KbChunkRepository chunkRepository;
    private final ModelAdapterClient modelAdapterClient;
    private final ObjectMapper objectMapper;
    private final KnowledgeProperties properties;

    private final Map<String, IndexedChunk> index = new ConcurrentHashMap<>();
    private final Set<String> loadedProjects = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Object> projectLoadLocks = new ConcurrentHashMap<>();

    public VectorIndexService(KbChunkRepository chunkRepository,
                              ModelAdapterClient modelAdapterClient,
                              ObjectMapper objectMapper,
                              KnowledgeProperties properties) {
        this.chunkRepository = chunkRepository;
        this.modelAdapterClient = modelAdapterClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /** 内存索引条目（切片正文、定位元数据与向量）。 */
    public record IndexedChunk(
            String chunkId, String materialId, String projectId, int chunkIndex,
            String content, String sourceLocator, String sectionTitle, float[] vector
    ) {
    }

    /** 批量向量化、持久化切片并写入内存索引。 */
    public int buildAndIndex(List<ChunkDraft> drafts, KbMaterialEntity material, IntConsumer onProgress) {
        if (drafts == null || drafts.isEmpty()) {
            return 0;
        }
        String materialId = material.getMaterialId();
        String projectId = material.getProjectId();

        // 重新解析前清空旧数据保证幂等
        chunkRepository.deleteAllByMaterialId(materialId);
        removeMaterial(materialId);

        int batchSize = Math.clamp(properties.getEmbedBatchSize(), 1, 32);
        int total = drafts.size();
        List<KbChunkEntity> entities = new ArrayList<>(total);
        List<float[]> allVectors = new ArrayList<>(total);
        Instant now = Instant.now();

        for (int cursor = 0; cursor < total; cursor += batchSize) {
            int end = Math.min(total, cursor + batchSize);
            List<ChunkDraft> batch = drafts.subList(cursor, end);
            List<String> texts = batch.stream().map(ChunkDraft::content).toList();
            List<float[]> vectors = modelAdapterClient.embed(texts);
            if (vectors == null || vectors.size() != texts.size()) {
                throw new MaterialParseException(
                        "向量化返回条数(" + (vectors == null ? 0 : vectors.size())
                                + ")与请求切片数(" + texts.size() + ")不一致");
            }
            for (int i = 0; i < batch.size(); i++) {
                ChunkDraft draft = batch.get(i);
                float[] vector = vectors.get(i);
                KbChunkEntity entity = new KbChunkEntity();
                entity.setChunkId(IdGenerator.prefixed("chk-", 16));
                entity.setMaterialId(materialId);
                entity.setProjectId(projectId);
                entity.setChunkIndex(cursor + i);
                entity.setSectionTitle(TextNormalizer.truncate(draft.sectionTitle(), TextNormalizer.MAX_TITLE_LENGTH));
                entity.setContent(draft.content());
                String locator = TextNormalizer.truncate(
                        draft.sourceLocator() == null ? SourceLocator.unknown() : draft.sourceLocator(),
                        MAX_SOURCE_LOCATOR_LENGTH);
                entity.setSourceLocator(locator == null || locator.isBlank() ? SourceLocator.unknown() : locator);
                entity.setTokenCount(draft.charCount());
                entity.setEmbeddingJson(serializeVector(vector));
                entity.setCreatedAt(now);
                entities.add(entity);
                allVectors.add(vector);
            }
            if (onProgress != null) {
                onProgress.accept((int) Math.round(end * 100.0 / total));
            }
        }

        chunkRepository.saveAll(entities);
        for (int i = 0; i < entities.size(); i++) {
            putIndexedChunk(entities.get(i), allVectors.get(i));
        }
        log.info("资料 {} 向量化完成: {} 条切片, 向量维度 {}, 批次大小 {}",
                materialId, total, allVectors.isEmpty() ? 0 : allVectors.get(0).length, batchSize);
        return total;
    }

    /** 仅关键词降级入库（当外部向量服务不可用且允许显式降级时保存可检索切片，向量置空数组）。 */
    public int buildKeywordOnlyIndex(List<ChunkDraft> drafts, KbMaterialEntity material) {
        if (drafts == null || drafts.isEmpty()) {
            return 0;
        }
        String materialId = material.getMaterialId();
        String projectId = material.getProjectId();
        chunkRepository.deleteAllByMaterialId(materialId);
        removeMaterial(materialId);

        int total = drafts.size();
        List<KbChunkEntity> entities = new ArrayList<>(total);
        Instant now = Instant.now();
        float[] emptyVector = new float[0];
        String emptyJson = serializeVector(emptyVector);

        for (int i = 0; i < total; i++) {
            ChunkDraft draft = drafts.get(i);
            KbChunkEntity entity = new KbChunkEntity();
            entity.setChunkId(IdGenerator.prefixed("chk-", 16));
            entity.setMaterialId(materialId);
            entity.setProjectId(projectId);
            entity.setChunkIndex(i);
            entity.setSectionTitle(TextNormalizer.truncate(draft.sectionTitle(), TextNormalizer.MAX_TITLE_LENGTH));
            entity.setContent(draft.content());
            String locator = TextNormalizer.truncate(
                    draft.sourceLocator() == null ? SourceLocator.unknown() : draft.sourceLocator(),
                    MAX_SOURCE_LOCATOR_LENGTH);
            entity.setSourceLocator(locator == null || locator.isBlank() ? SourceLocator.unknown() : locator);
            entity.setTokenCount(draft.charCount());
            entity.setEmbeddingJson(emptyJson);
            entity.setCreatedAt(now);
            entities.add(entity);
        }
        chunkRepository.saveAll(entities);
        for (KbChunkEntity entity : entities) {
            putIndexedChunk(entity, emptyVector);
        }
        log.warn("资料 {} 已降级为关键词索引（无向量）: {} 条切片", materialId, total);
        return total;
    }

    /** 按项目与允许资料范围返回内存候选切片。 */
    public List<IndexedChunk> candidates(String projectId, Set<String> allowedMaterialIds) {
        ensureProjectLoaded(projectId);
        List<IndexedChunk> result = new ArrayList<>();
        for (IndexedChunk chunk : index.values()) {
            if (projectId.equals(chunk.projectId())
                    && (allowedMaterialIds == null || allowedMaterialIds.contains(chunk.materialId()))) {
                result.add(chunk);
            }
        }
        return result;
    }

    /** 按项目懒加载向量索引（项目级细粒度双检锁，避免首次并发检索重复扫库）。 */
    public void ensureProjectLoaded(String projectId) {
        if (projectId == null || loadedProjects.contains(projectId)) {
            return;
        }
        Object lock = projectLoadLocks.computeIfAbsent(projectId, key -> new Object());
        synchronized (lock) {
            if (loadedProjects.contains(projectId)) {
                return;
            }
            int loaded = 0;
            for (KbChunkEntity entity : chunkRepository.findByProjectId(projectId)) {
                float[] vector = deserializeVector(entity.getEmbeddingJson());
                // 允许无向量切片（降级或旧数据）进入内存，由检索层识别并按关键词通道兼容
                putIndexedChunk(entity, vector == null ? new float[0] : vector);
                loaded++;
            }
            loadedProjects.add(projectId);
            log.debug("项目 {} 向量索引已预热: {} 条", projectId, loaded);
        }
    }

    /** 判断两个向量维度是否一致且非空，防止跨模型/旧索引误做截断内积。 */
    public boolean isDimensionCompatible(float[] a, float[] b) {
        return a != null && b != null && a.length > 0 && a.length == b.length;
    }

    /** 删除资料时同步清理内存索引。 */
    public void removeMaterial(String materialId) {
        if (materialId != null) {
            index.values().removeIf(chunk -> materialId.equals(chunk.materialId()));
        }
    }

    public IndexedChunk get(String chunkId) {
        return chunkId == null ? null : index.get(chunkId);
    }

    public float[] embedQuery(String text) {
        List<float[]> vectors = modelAdapterClient.embed(List.of(text));
        if (vectors == null || vectors.isEmpty() || vectors.get(0) == null || vectors.get(0).length == 0) {
            throw new MaterialParseException("查询向量化失败：适配层未返回有效向量");
        }
        return vectors.get(0);
    }

    /** 余弦相似度计算，零向量或维度不匹配安全返回 0。 */
    public double cosineSimilarity(float[] a, float[] b) {
        if (!isDimensionCompatible(a, b)) {
            return 0.0;
        }
        double dot = 0.0, normA = 0.0, normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        return (normA <= 0.0 || normB <= 0.0) ? 0.0 : dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    public String serializeVector(float[] vector) {
        if (vector == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(vector);
        } catch (Exception ex) {
            throw new MaterialParseException("向量序列化失败: " + ex.getMessage(), ex);
        }
    }

    private void putIndexedChunk(KbChunkEntity entity, float[] vector) {
        index.put(entity.getChunkId(), new IndexedChunk(
                entity.getChunkId(), entity.getMaterialId(), entity.getProjectId(), entity.getChunkIndex(),
                entity.getContent(), entity.getSourceLocator(), entity.getSectionTitle(), vector
        ));
    }

    private float[] deserializeVector(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, float[].class);
        } catch (Exception ex) {
            log.warn("切片向量反序列化失败，已跳过: {}", ex.getMessage());
            return null;
        }
    }
}
