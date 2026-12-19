package com.teacherai.block3.support;

import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 知识检索桩：默认返回两条带页码证据，可切换空证据或设置阻塞门闩模拟进行中的编排。 */
public class FakeKnowledgeRetrievalService implements KnowledgeRetrievalService {

    private static final List<EvidenceChunkDTO> DEFAULT_EVIDENCE = List.of(
            new EvidenceChunkDTO("chunk-test-01", "mat-test-1", "数据结构.pdf", 0,
                    "二叉树是每个结点最多有两个子结点的树；先序遍历按根、左、右的顺序访问。", "P.12", 0.95),
            new EvidenceChunkDTO("chunk-test-02", "mat-test-1", "数据结构.pdf", 1,
                    "二叉树遍历既可用递归实现，也可借助显式栈实现。", "P.18", 0.86)
    );

    private volatile List<EvidenceChunkDTO> evidence = DEFAULT_EVIDENCE;
    private final AtomicInteger searchCalls = new AtomicInteger();
    private volatile CountDownLatch enteredGate;
    private volatile CountDownLatch releaseGate;

    public void reset() {
        evidence = DEFAULT_EVIDENCE;
        searchCalls.set(0);
        enteredGate = null;
        releaseGate = null;
    }

    public void setEvidence(List<EvidenceChunkDTO> evidence) {
        this.evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public void setGate(CountDownLatch enteredGate, CountDownLatch releaseGate) {
        this.enteredGate = enteredGate;
        this.releaseGate = releaseGate;
    }

    public int searchCalls() {
        return searchCalls.get();
    }

    @Override
    public List<EvidenceChunkDTO> searchEvidence(String projectId, String queryText,
                                                 List<String> boundMaterialIds, int topK) {
        searchCalls.incrementAndGet();
        CountDownLatch entered = enteredGate;
        CountDownLatch release = releaseGate;
        if (entered != null) {
            entered.countDown();
        }
        if (release != null) {
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("测试门闩等待检索放行超时");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("测试检索被中断", interrupted);
            }
        }
        return evidence.stream().limit(Math.max(1, topK)).toList();
    }

    @Override
    public Map<String, Boolean> verifyChunkIds(String projectId, List<String> chunkIds) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        if (chunkIds != null) {
            for (String chunkId : chunkIds) {
                result.put(chunkId, evidence.stream().anyMatch(chunk -> chunk.chunkId().equals(chunkId)));
            }
        }
        return result;
    }
}
