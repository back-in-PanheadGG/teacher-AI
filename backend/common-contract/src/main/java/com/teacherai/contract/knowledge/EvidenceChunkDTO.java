package com.teacherai.contract.knowledge;

/** 带来源锚点（页码/时间/行号）的知识库证据切片 DTO。 */
public record EvidenceChunkDTO(
        String chunkId,
        String materialId,
        String materialName,
        int chunkIndex,
        String content,
        String sourceLocator,
        double score,
        String sectionTitle
) {
    public EvidenceChunkDTO(String chunkId, String materialId, String materialName, int chunkIndex,
                            String content, String sourceLocator, double score) {
        this(chunkId, materialId, materialName, chunkIndex, content, sourceLocator, score, null);
    }
}
