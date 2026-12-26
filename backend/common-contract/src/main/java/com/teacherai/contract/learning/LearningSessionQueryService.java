package com.teacherai.contract.learning;

import java.util.Optional;
import java.util.Set;

/**
 * 区块 8 对外暴露的最小只读学习会话查询契约，供区块 7（实时答疑）校验学习会话归属、发布版本、状态版本与讲授锚点，
 * 并供区块 6（课程讲授）核查历史脚本是否仍被学习会话引用，
 * 避免跨区块直接访问 learn_* 数据表或产生 Block 6 / Block 7 / Block 8 循环依赖。
 */
public interface LearningSessionQueryService {

    record LearningSessionSnapshotDTO(
            String sessionId,
            String studentId,
            String publicationId,
            String projectId,
            String versionId,
            String scriptId,
            String state,
            long stateVersion,
            String currentBlockId,
            String currentKnowledgePoint,
            String resumeAnchorBlockId,
            String resumeAnchorKnowledgePoint,
            Integer currentSegmentIndex,
            Integer resumeAnchorSegmentIndex) {

        public LearningSessionSnapshotDTO(
                String sessionId,
                String studentId,
                String publicationId,
                String projectId,
                String versionId,
                String scriptId,
                String state,
                long stateVersion,
                String currentBlockId,
                String currentKnowledgePoint,
                String resumeAnchorBlockId,
                String resumeAnchorKnowledgePoint) {
            this(sessionId, studentId, publicationId, projectId, versionId, scriptId, state, stateVersion,
                    currentBlockId, currentKnowledgePoint, resumeAnchorBlockId, resumeAnchorKnowledgePoint,
                    null, null);
        }
    }

    Optional<LearningSessionSnapshotDTO> findSessionSnapshot(String sessionId);

    /** 只读检查指定讲授脚本是否被任何历史或当前学习会话引用（向后兼容默认 false）。 */
    default boolean existsByScriptId(String scriptId) {
        return false;
    }

    /** 只读返回所有已被学习会话引用的讲授脚本 ID 集合，供启动封存历史脚本使用。 */
    default Set<String> findAllReferencedScriptIds() {
        return Set.of();
    }
}
