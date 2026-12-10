package com.teacherai.block2.mock;

import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 区块 2 Mock 检索实现（M1/M2 联调占位，区块 2 正式实现后关闭 teacherai.mock.block2-rag 即可）。
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block2-rag", havingValue = "true", matchIfMissing = true)
public class MockKnowledgeRetrievalService implements KnowledgeRetrievalService {

    public static final List<EvidenceChunkDTO> DEFAULT_CHUNKS = List.of(
            new EvidenceChunkDTO(
                    "chunk-demo-01",
                    "mat-demo-001",
                    "数据结构第2章-线性表与单链表.pdf",
                    0,
                    "单链表由若干结点组成，每个结点包含数据域 data 和指针域 next，逻辑上相邻的元素在物理内存中不必连续。",
                    "第 8 页",
                    0.94
            ),
            new EvidenceChunkDTO(
                    "chunk-demo-02",
                    "mat-demo-001",
                    "数据结构第2章-线性表与单链表.pdf",
                    1,
                    "在结点 p 后插入新结点 s 时，必须先执行 s.next = p.next，再执行 p.next = s，否则会导致后继链表丢失（断链）。",
                    "第 14 页",
                    0.91
            ),
            new EvidenceChunkDTO(
                    "chunk-demo-03",
                    "mat-demo-001",
                    "数据结构第2章-线性表与单链表.pdf",
                    2,
                    "按位查找单链表第 i 个结点需要从头指针顺序遍历，平均时间复杂度为 O(n)；已知前驱结点时的插入和删除时间复杂度为 O(1)。",
                    "第 19 页",
                    0.87
            )
    );

    @Override
    public List<EvidenceChunkDTO> searchEvidence(String projectId, String queryText, List<String> boundMaterialIds, int topK) {
        int limit = topK <= 0 ? 6 : topK;
        return DEFAULT_CHUNKS.stream().limit(limit).toList();
    }

    @Override
    public Map<String, Boolean> verifyChunkIds(String projectId, List<String> chunkIds) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        if (chunkIds != null) {
            for (String id : chunkIds) {
                boolean valid = DEFAULT_CHUNKS.stream().anyMatch(c -> c.chunkId().equals(id));
                result.put(id, valid);
            }
        }
        return result;
    }
}
