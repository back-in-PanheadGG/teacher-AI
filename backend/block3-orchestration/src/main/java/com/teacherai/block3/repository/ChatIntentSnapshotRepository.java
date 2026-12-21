package com.teacherai.block3.repository;

import com.teacherai.block3.entity.ChatIntentSnapshotEntity;
import com.teacherai.block3.entity.ChatSessionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ChatIntentSnapshotRepository extends JpaRepository<ChatIntentSnapshotEntity, String> {

    List<ChatIntentSnapshotEntity> findBySessionIdOrderByCreatedAtDesc(String sessionId);

    Optional<ChatIntentSnapshotEntity> findFirstBySessionIdOrderByCreatedAtDescSnapshotIdDesc(String sessionId);

    default Optional<ChatIntentSnapshotEntity> findCurrent(ChatSessionEntity session) {
        String active = session.getActiveSnapshotId();
        if (active == null) {
            return findFirstBySessionIdOrderByCreatedAtDescSnapshotIdDesc(session.getSessionId());
        }
        return findById(active).filter(snapshot -> session.getSessionId().equals(snapshot.getSessionId()));
    }

    /**
     * 只允许从未回填结果的快照成功一次，防止迟到或重复的任务改写审计结果。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update ChatIntentSnapshotEntity s
               set s.resultVersionId = :versionId
             where s.snapshotId = :snapshotId
               and s.resultVersionId is null
            """)
    int attachResultVersion(@Param("snapshotId") String snapshotId, @Param("versionId") String versionId);
}
