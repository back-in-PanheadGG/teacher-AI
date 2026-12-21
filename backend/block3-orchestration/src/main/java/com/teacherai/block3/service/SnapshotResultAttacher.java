package com.teacherai.block3.service;

import com.teacherai.block3.repository.ChatIntentSnapshotRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 幂等地把已提交版本号挂到意图快照上。调用方负责事务边界，因此回填失败时可以整体回滚。
 */
@Component
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class SnapshotResultAttacher {

    private final ChatIntentSnapshotRepository snapshotRepository;

    public SnapshotResultAttacher(ChatIntentSnapshotRepository snapshotRepository) {
        this.snapshotRepository = snapshotRepository;
    }

    /**
     * @return true 表示首次回填，false 表示已绑定同一个版本；不存在或版本冲突时抛出异常
     */
    public boolean attachIfAbsent(String snapshotId, String versionId) {
        int changed = snapshotRepository.attachResultVersion(snapshotId, versionId);
        if (changed == 1) {
            return true;
        }
        var existing = snapshotRepository.findById(snapshotId).orElse(null);
        if (existing == null || !versionId.equals(existing.getResultVersionId())) {
            throw new IllegalStateException("意图快照不存在或已回填其他版本: " + snapshotId);
        }
        return false;
    }
}
