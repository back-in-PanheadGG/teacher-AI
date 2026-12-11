package com.teacherai.block2.service;

import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.parser.MaterialParseException;
import com.teacherai.block2.parser.SourceLocator;
import com.teacherai.block2.parser.TextNormalizer;
import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.entity.KbChunkEntity;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * 本地向量索引服务（任务书“方案 A：极简零外部依赖”）。
 *
 * <p>三层职责：</p>
 * <ol>
 *   <li><b>批量向量化</b>：把切片按 16~32 条成批交给区块 1 的 {@link ModelAdapterClient#embed}，
 *       避免逐条调用带来的网络/序列化开销（真实 API 下单条调用会慢一个数量级）；</li>
 *   <li><b>向量落盘</b>：向量序列化为 float 数组 JSON 写入 {@code kb_chunk.embedding_json}，
 *       零外部组件（不需要 Qdrant/Chroma/Milvus），课堂演示启动快、运维成本为零；</li>
 *   <li><b>内存索引</b>：检索时用 {@link ConcurrentHashMap} 缓存“chunkId → 向量 + 元数据”，
 *       余弦相似度在内存里算，千级切片单次检索稳定 &lt; 500ms（任务书性能指标）。</li>
 * </ol>
 *
 * <p>线程安全：解析 Worker 线程写索引、HTTP 线程读索引，因此索引容器必须是并发的；
 * 单条向量之间没有依赖，所以用 {@link ConcurrentHashMap} 而非加锁的 {@code HashMap}。</p>
 */
@Service
public class VectorIndexService {

    private static final Logger log = LoggerFactory.getLogger(VectorIndexService.class);

    /** 与 kb_chunk.section_title 列宽一致（VARCHAR(255)）。 */
    private static final int MAX_SECTION_TITLE_LENGTH = 255;

    /** 与 kb_chunk.source_locator 列宽一致（VARCHAR(64)）。 */
    private static final int MAX_SOURCE_LOCATOR_LENGTH = 64;

    private final KbChunkRepository chunkRepository;
    private final ModelAdapterClient modelAdapterClient;
    private final ObjectMapper objectMapper;
    private final KnowledgeProperties properties;

    /** chunkId → 索引条目（向量 + 定位元数据）。 */
    private final Map<String, IndexedChunk> index = new ConcurrentHashMap<>();

    /** 已经整项目懒加载过切片的 projectId 集合，避免每次检索都全表扫描。 */
    private final Set<String> loadedProjects = ConcurrentHashMap.newKeySet();

    private final AtomicLong similarityComputations = new AtomicLong();

    public VectorIndexService(KbChunkRepository chunkRepository,
                              ModelAdapterClient modelAdapterClient,
                              ObjectMapper objectMapper,
                              KnowledgeProperties properties) {
        this.chunkRepository = chunkRepository;
        this.modelAdapterClient = modelAdapterClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 一条被索引的切片：检索时除了向量，还需要 materialId / 页码 / 正文来组装 EvidenceChunkDTO。
     */
    public record IndexedChunk(
            String chunkId,
            String materialId,
            String projectId,
            int chunkIndex,
            String content,
            String sourceLocator,
            String sectionTitle,
            float[] vector
    ) {
    }

    /**
     * 把切片草稿批量向量化 → 落库 → 写入内存索引。
     *
     * @param drafts       切片草稿（有序）
     * @param material     切片所属资料（提供 materialId / projectId）
     * @param onProgress   每完成一批回调一个 0~100 的百分比（用于 SSE 进度推送），可为 null
     * @return 实际建立的切片条数
     */
    public int buildAndIndex(List<ChunkDraft> drafts, KbMaterialEntity material, IntConsumer onProgress) {
        if (drafts == null || drafts.isEmpty()) {
            return 0;
        }
        String materialId = material.getMaterialId();
        String projectId = material.getProjectId();

        // 重新解析前先清空旧切片与旧索引，保证幂等（同一份资料重复上传不会产生脏切片）
        chunkRepository.deleteAllByMaterialId(materialId);
        removeMaterial(materialId);

        int batchSize = clamp(properties.getEmbedBatchSize(), 1, 32);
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
                entity.setChunkId("chk-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
                entity.setMaterialId(materialId);
                entity.setProjectId(projectId);
                entity.setChunkIndex(cursor + i);
                // kb_chunk.section_title 是 VARCHAR(255)：写入前统一截断，
                // 否则 MySQL 8.0 严格模式下超长章节标题会直接抛 Data truncation 让整份资料解析失败
                entity.setSectionTitle(TextNormalizer.truncate(draft.sectionTitle(), MAX_SECTION_TITLE_LENGTH));
                entity.setContent(draft.content());
                // source_locator 同为 VARCHAR(64) 且 NOT NULL，截断后仍为空时给兜底值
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
            KbChunkEntity entity = entities.get(i);
            index.put(entity.getChunkId(), new IndexedChunk(
                    entity.getChunkId(),
                    entity.getMaterialId(),
                    entity.getProjectId(),
                    entity.getChunkIndex(),
                    entity.getContent(),
                    entity.getSourceLocator(),
                    entity.getSectionTitle(),
                    allVectors.get(i)
            ));
        }
        log.info("资料 {} 向量化完成: {} 条切片, 批次大小 {}", materialId, total, batchSize);
        return total;
    }

    /**
     * 按项目（可选限定资料集合）取候选切片。
     *
     * @param projectId         项目 ID（必填，做项目级隔离）
     * @param allowedMaterialIds 允许检索的资料 ID 集合；null 表示不额外限制
     */
    public List<IndexedChunk> candidates(String projectId, Set<String> allowedMaterialIds) {
        ensureProjectLoaded(projectId);
        List<IndexedChunk> result = new ArrayList<>();
        for (IndexedChunk chunk : index.values()) {
            if (!projectId.equals(chunk.projectId())) {
                continue;
            }
            if (allowedMaterialIds != null && !allowedMaterialIds.contains(chunk.materialId())) {
                continue;
            }
            result.add(chunk);
        }
        return result;
    }

    /**
     * 懒加载：某个项目第一次被检索时把它的全部切片向量读进内存，之后直接命中缓存。
     */
    public void ensureProjectLoaded(String projectId) {
        if (projectId == null || loadedProjects.contains(projectId)) {
            return;
        }
        List<KbChunkEntity> chunks = chunkRepository.findByProjectId(projectId);
        int loaded = 0;
        for (KbChunkEntity entity : chunks) {
            float[] vector = deserializeVector(entity.getEmbeddingJson());
            if (vector == null || vector.length == 0) {
                continue;
            }
            index.put(entity.getChunkId(), new IndexedChunk(
                    entity.getChunkId(),
                    entity.getMaterialId(),
                    entity.getProjectId(),
                    entity.getChunkIndex(),
                    entity.getContent(),
                    entity.getSourceLocator(),
                    entity.getSectionTitle(),
                    vector
            ));
            loaded++;
        }
        loadedProjects.add(projectId);
        log.debug("项目 {} 向量索引已预热: {} 条", projectId, loaded);
    }

    /** 资料被删除时同步清理内存索引（数据一致性要求）。 */
    public void removeMaterial(String materialId) {
        if (materialId == null) {
            return;
        }
        index.values().removeIf(chunk -> materialId.equals(chunk.materialId()));
    }

    /** 清空某个项目的内存索引（项目删除/重置时使用）。 */
    public void evictProject(String projectId) {
        if (projectId == null) {
            return;
        }
        index.values().removeIf(chunk -> projectId.equals(chunk.projectId()));
        loadedProjects.remove(projectId);
    }

    public boolean contains(String chunkId) {
        return chunkId != null && index.containsKey(chunkId);
    }

    public IndexedChunk get(String chunkId) {
        return chunkId == null ? null : index.get(chunkId);
    }

    public float[] embedQuery(String text) {
        List<float[]> vectors = modelAdapterClient.embed(List.of(text));
        if (vectors == null || vectors.isEmpty() || vectors.get(0) == null) {
            throw new MaterialParseException("查询向量化失败：适配层未返回向量");
        }
        return vectors.get(0);
    }

    /**
     * 余弦相似度：score = (A·B) / (|A| * |B|)，取值 [-1, 1]。
     *
     * <p>实现细节：先算点积与两个模长平方，最后一次性开方，避免逐维度调 sqrt；
     * 任一模长为 0（空文本向量）时返回 0，杜绝除零导致的 NaN 污染排序。</p>
     */
    public double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null) {
            return 0.0;
        }
        int dim = Math.min(a.length, b.length);
        if (dim == 0) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < dim; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        if (normA <= 0.0 || normB <= 0.0) {
            return 0.0;
        }
        similarityComputations.addAndGet(dim);
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    public long similarityComputations() {
        return similarityComputations.get();
    }

    public int indexSize() {
        return index.size();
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

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
