package com.teacherai.block2;

import com.teacherai.block2.config.KnowledgeProperties;
import com.teacherai.block2.index.VectorIndexService;
import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbChunkEntity;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.service.KnowledgeRetrievalServiceImpl;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.MaterialStatus;
import com.teacherai.contract.model.ModelAdapterClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** B1 回归测试：旧索引维度不兼容保护 + 向量服务不可用时的可识别关键词检索降级。 */
class Block2ReindexAndFallbackTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void degradesGracefullyToKeywordSearchWhenEmbeddingServiceUnavailable() {
        KbChunkRepository chunkRepo = mock(KbChunkRepository.class);
        KbMaterialRepository materialRepo = mock(KbMaterialRepository.class);
        ModelAdapterClient brokenEmbed = mock(ModelAdapterClient.class);
        when(brokenEmbed.embed(anyList()))
                .thenThrow(new BusinessException(ErrorCode.MODEL_CALL_FAILED, "Embedding 服务 HTTP 404"));

        KbMaterialEntity mat = readyMaterial("mat-1", "proj-1", "QA-binary-source.txt");
        when(materialRepo.findByProjectIdAndStatus("proj-1", MaterialStatus.READY)).thenReturn(List.of(mat));

        KbChunkEntity chunk = chunkEntity("chk-1", "mat-1", "proj-1",
                "采用闭区间 [left, right] 时，循环条件是 left <= right。未找到返回 -1。", "[]");
        when(chunkRepo.findByProjectId("proj-1")).thenReturn(List.of(chunk));

        KnowledgeProperties props = new KnowledgeProperties();
        VectorIndexService vectorIndex = new VectorIndexService(chunkRepo, brokenEmbed, objectMapper, props);
        KnowledgeRetrievalServiceImpl retrieval = new KnowledgeRetrievalServiceImpl(materialRepo, vectorIndex, props);

        List<EvidenceChunkDTO> hits = retrieval.searchEvidence("proj-1", "二分查找 循环条件 闭区间 返回 -1", List.of(), 5);
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).chunkId()).isEqualTo("chk-1");
        assertThat(hits.get(0).sourceLocator()).isEqualTo("L.1-L.4");
        assertThat(hits.get(0).score()).isGreaterThan(0.0);
    }

    @Test
    void handlesLegacyMismatchedVectorDimensionWithoutBogusCosineProduct() {
        KbChunkRepository chunkRepo = mock(KbChunkRepository.class);
        KbMaterialRepository materialRepo = mock(KbMaterialRepository.class);
        ModelAdapterClient newModel = mock(ModelAdapterClient.class);
        // 新查询向量为 4 维，旧库切片向量为 2 维（维度不兼容）
        when(newModel.embed(anyList())).thenReturn(List.of(new float[]{0.5f, 0.5f, 0.5f, 0.5f}));

        KbMaterialEntity mat = readyMaterial("mat-legacy", "proj-legacy", "旧课件.txt");
        when(materialRepo.findByProjectIdAndStatus("proj-legacy", MaterialStatus.READY)).thenReturn(List.of(mat));

        KbChunkEntity legacyChunk = chunkEntity("chk-legacy", "mat-legacy", "proj-legacy",
                "二分查找要求数组非降序排列，每次将搜索区间减半。", "[1.0, 0.0]");
        when(chunkRepo.findByProjectId("proj-legacy")).thenReturn(List.of(legacyChunk));

        KnowledgeProperties props = new KnowledgeProperties();
        VectorIndexService vectorIndex = new VectorIndexService(chunkRepo, newModel, objectMapper, props);
        assertThat(vectorIndex.isDimensionCompatible(new float[]{1, 0}, new float[]{1, 0, 0, 0})).isFalse();
        assertThat(vectorIndex.cosineSimilarity(new float[]{1, 0}, new float[]{1, 0, 0, 0})).isZero();

        KnowledgeRetrievalServiceImpl retrieval = new KnowledgeRetrievalServiceImpl(materialRepo, vectorIndex, props);
        List<EvidenceChunkDTO> hits = retrieval.searchEvidence("proj-legacy", "二分查找 区间减半", List.of(), 5);
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).chunkId()).isEqualTo("chk-legacy");
    }

    private KbMaterialEntity readyMaterial(String id, String projectId, String name) {
        KbMaterialEntity e = new KbMaterialEntity();
        e.setMaterialId(id);
        e.setProjectId(projectId);
        e.setFileName(name);
        e.setStatus(MaterialStatus.READY);
        e.setChunkCount(1);
        return e;
    }

    private KbChunkEntity chunkEntity(String chunkId, String matId, String projectId, String content, String embJson) {
        KbChunkEntity e = new KbChunkEntity();
        e.setChunkId(chunkId);
        e.setMaterialId(matId);
        e.setProjectId(projectId);
        e.setChunkIndex(0);
        e.setContent(content);
        e.setSourceLocator("L.1-L.4");
        e.setEmbeddingJson(embJson);
        e.setCreatedAt(Instant.now());
        return e;
    }
}
