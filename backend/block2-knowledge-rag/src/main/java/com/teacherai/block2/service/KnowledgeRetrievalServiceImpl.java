package com.teacherai.block2.service;

import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.knowledge.MaterialStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 真实证据检索服务（RAG Retrieval）：{@code teacherai.mock.block2-rag=false} 时生效，
 * 与 {@code MockKnowledgeRetrievalService} 互斥，切换只改一个开关、不动一行代码。
 *
 * <p>检索流水线（4 步）：</p>
 * <ol>
 *   <li><b>范围收敛</b>：只取本项目且状态 READY 的资料；若区块 3 传了 {@code boundMaterialIds}，
 *       取交集——<b>交集为空就直接返回空列表</b>，这是“零越权串库”的最后一道闸门；</li>
 *   <li><b>查询向量化</b>：调区块 1 {@code ModelAdapterClient.embed()}，与切片向量同一空间；</li>
 *   <li><b>混合打分</b>：{@code score = w·余弦相似度 + (1-w)·关键词命中率}，
 *       纯向量对专业符号（O(n)、next 指针）不敏感，用关键词通道补足；</li>
 *   <li><b>噪声过滤 + Top-K</b>：低于阈值的丢弃，按分数倒序取前 K 条。</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block2-rag", havingValue = "false")
public class KnowledgeRetrievalServiceImpl implements KnowledgeRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeRetrievalServiceImpl.class);

    private final KbMaterialRepository materialRepository;
    private final VectorIndexService vectorIndexService;
    private final KnowledgeProperties properties;

    public KnowledgeRetrievalServiceImpl(KbMaterialRepository materialRepository,
                                         VectorIndexService vectorIndexService,
                                         KnowledgeProperties properties) {
        this.materialRepository = materialRepository;
        this.vectorIndexService = vectorIndexService;
        this.properties = properties;
    }

    @Override
    public List<EvidenceChunkDTO> searchEvidence(String projectId,
                                                 String queryText,
                                                 List<String> boundMaterialIds,
                                                 int topK) {
        if (projectId == null || projectId.isBlank() || queryText == null || queryText.isBlank()) {
            return List.of();
        }
        int limit = topK <= 0 ? properties.getDefaultTopK() : Math.min(topK, properties.getMaxTopK());
        long startedAt = System.currentTimeMillis();

        // ① 范围收敛：本项目 READY 资料
        List<KbMaterialEntity> readyMaterials = materialRepository
                .findByProjectIdAndStatus(projectId, MaterialStatus.READY);
        if (readyMaterials.isEmpty()) {
            return List.of();
        }
        Map<String, String> materialNames = new HashMap<>();
        for (KbMaterialEntity material : readyMaterials) {
            materialNames.put(material.getMaterialId(), material.getFileName());
        }

        Set<String> allowedMaterialIds;
        if (boundMaterialIds == null || boundMaterialIds.isEmpty()) {
            allowedMaterialIds = materialNames.keySet();
        } else {
            allowedMaterialIds = new HashSet<>(boundMaterialIds);
            allowedMaterialIds.retainAll(materialNames.keySet());
            if (allowedMaterialIds.isEmpty()) {
                log.debug("绑定资料均不属于项目 {} 或尚未 READY，检索直接返回空", projectId);
                return List.of();
            }
        }

        // ② 查询向量化
        float[] queryVector = vectorIndexService.embedQuery(queryText);
        Set<String> terms = QueryTerms.extract(queryText);
        double vectorWeight = clampWeight(properties.getVectorWeight());
        double keywordWeight = 1.0 - vectorWeight;
        double threshold = properties.getSimilarityThreshold();

        // ③ 混合打分
        List<Scored> scored = new ArrayList<>();
        for (VectorIndexService.IndexedChunk chunk : vectorIndexService.candidates(projectId, allowedMaterialIds)) {
            double cosine = vectorIndexService.cosineSimilarity(queryVector, chunk.vector());
            double keyword = QueryTerms.hitRatio(terms, chunk.content());
            double score = vectorWeight * cosine + keywordWeight * keyword;
            if (score < threshold) {
                continue;
            }
            scored.add(new Scored(chunk, score, cosine, keyword));
        }

        // ④ 排序（分数倒序；同分时按切片顺序，保证结果稳定可复现）+ Top-K
        scored.sort(Comparator
                .comparingDouble(Scored::score).reversed()
                .thenComparing(scoredChunk -> scoredChunk.chunk().materialId())
                .thenComparingInt(scoredChunk -> scoredChunk.chunk().chunkIndex()));

        List<EvidenceChunkDTO> result = new ArrayList<>(Math.min(limit, scored.size()));
        for (Scored item : scored.subList(0, Math.min(limit, scored.size()))) {
            VectorIndexService.IndexedChunk chunk = item.chunk();
            result.add(new EvidenceChunkDTO(
                    chunk.chunkId(),
                    chunk.materialId(),
                    materialNames.getOrDefault(chunk.materialId(), chunk.materialId()),
                    chunk.chunkIndex(),
                    chunk.content(),
                    chunk.sourceLocator(),
                    round(item.score())
            ));
        }

        log.debug("证据检索完成 projectId={}, 命中 {}/{} 条, 耗时 {}ms",
                projectId, result.size(), scored.size(), System.currentTimeMillis() - startedAt);
        return result;
    }

    @Override
    public Map<String, Boolean> verifyChunkIds(String projectId, List<String> chunkIds) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        if (projectId == null || projectId.isBlank() || chunkIds == null || chunkIds.isEmpty()) {
            return result;
        }
        Set<String> readyMaterialIds = new HashSet<>();
        for (KbMaterialEntity material : materialRepository.findByProjectIdAndStatus(projectId, MaterialStatus.READY)) {
            readyMaterialIds.add(material.getMaterialId());
        }
        vectorIndexService.ensureProjectLoaded(projectId);
        for (String chunkId : chunkIds) {
            VectorIndexService.IndexedChunk chunk = vectorIndexService.get(chunkId);
            boolean valid = chunk != null
                    && projectId.equals(chunk.projectId())
                    && readyMaterialIds.contains(chunk.materialId());
            result.put(chunkId, valid);
        }
        return result;
    }

    /**
     * 内部打分载体：保留 cosine / keyword 分量，便于答辩时解释“为什么这一条排第一”。
     */
    private record Scored(VectorIndexService.IndexedChunk chunk, double score, double cosine, double keyword) {
    }

    private double clampWeight(double weight) {
        if (Double.isNaN(weight)) {
            return 0.6;
        }
        return Math.max(0.0, Math.min(1.0, weight));
    }

    private double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
