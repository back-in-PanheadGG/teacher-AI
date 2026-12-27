package com.teacherai.block2.service;

import com.teacherai.block2.config.ConditionalOnRealKnowledgeRag;
import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.index.QueryTerms;
import com.teacherai.block2.index.VectorIndexService;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.knowledge.MaterialStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 真实 RAG 证据检索实现：项目与绑定资料交集收敛 + 向量余弦/中文二元组混合打分 + Top-K 召回。 */
@Service
@ConditionalOnRealKnowledgeRag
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

        // ② 查询向量化（当外部向量服务不可用时，显式降级为可识别的关键词检索）
        float[] queryVector = null;
        boolean keywordFallback = false;
        try {
            queryVector = vectorIndexService.embedQuery(queryText);
        } catch (RuntimeException ex) {
            keywordFallback = true;
            log.warn("[RAG_DEGRADED_KEYWORD_FALLBACK] 查询向量化失败，已降级为关键词检索 projectId={}: {}",
                    projectId, ex.getMessage());
        }
        Set<String> terms = QueryTerms.extract(queryText);
        double vectorWeight = clampWeight(properties.getVectorWeight());
        double keywordWeight = 1.0 - vectorWeight;
        double threshold = properties.getSimilarityThreshold();

        // ③ 混合打分（兼容旧索引维度不匹配与关键词降级切片）
        List<Scored> scored = new ArrayList<>();
        int incompatibleDimensionCount = 0;
        for (VectorIndexService.IndexedChunk chunk : vectorIndexService.candidates(projectId, allowedMaterialIds)) {
            double keyword = QueryTerms.hitRatio(terms, chunk.content());
            double cosine = 0.0;
            double score;
            if (keywordFallback || chunk.vector() == null || chunk.vector().length == 0) {
                score = keyword;
            } else if (!vectorIndexService.isDimensionCompatible(queryVector, chunk.vector())) {
                incompatibleDimensionCount++;
                score = keyword;
            } else {
                cosine = vectorIndexService.cosineSimilarity(queryVector, chunk.vector());
                score = vectorWeight * cosine + keywordWeight * keyword;
            }
            if (score < threshold) {
                continue;
            }
            scored.add(new Scored(chunk, score, cosine, keyword));
        }
        if (incompatibleDimensionCount > 0) {
            log.warn("[RAG_INDEX_DIMENSION_MISMATCH] projectId={} 检测到 {} 条切片向量维度与当前查询向量({})不兼容，已按关键词通道兜底；建议对旧资料执行重新索引",
                    projectId, incompatibleDimensionCount, queryVector == null ? 0 : queryVector.length);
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
                    round(item.score()), chunk.sectionTitle()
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
        return Double.isNaN(weight) ? 0.6 : Math.clamp(weight, 0.0, 1.0);
    }

    private double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
