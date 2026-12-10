package com.teacherai.contract.knowledge;

import java.util.List;
import java.util.Map;

/**
 * 区块 2 对外暴露的证据检索契约接口（供区块 3、区块 4 调用）。
 */
public interface KnowledgeRetrievalService {

    /**
     * 按项目、教学意图及绑定资料范围检索带定位的证据片段。
     *
     * @param projectId        项目 ID
     * @param queryText        由教学意图拼接的检索查询词
     * @param boundMaterialIds 允许检索的资料 ID 列表（为空时检索该项目下全部 READY 资料）
     * @param topK             返回最大证据条数（默认 6）
     */
    List<EvidenceChunkDTO> searchEvidence(
            String projectId,
            String queryText,
            List<String> boundMaterialIds,
            int topK
    );

    /**
     * 校验一组 chunkId 是否真实存在且归属当前项目。
     */
    Map<String, Boolean> verifyChunkIds(String projectId, List<String> chunkIds);
}
