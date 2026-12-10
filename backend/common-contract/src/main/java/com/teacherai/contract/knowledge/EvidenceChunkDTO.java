package com.teacherai.contract.knowledge;

public record EvidenceChunkDTO(
        String chunkId,
        String materialId,
        String materialName,
        int chunkIndex,
        String content,
        String sourceLocator,
        double score
) {}
