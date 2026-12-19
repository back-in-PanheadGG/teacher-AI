package com.teacherai.block3.repository;

import com.teacherai.block3.entity.ChatSessionEntity;
import com.teacherai.contract.chat.SessionStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ChatSessionRepository extends JpaRepository<ChatSessionEntity, String> {

    List<ChatSessionEntity> findByProjectIdOrderByCreatedAtDesc(String projectId);

    List<ChatSessionEntity> findByStatus(SessionStatus status);

    /**
     * 生成启动事务内的数据库行锁：与 JVM 内会话锁配合，跨实例也只允许一个确认请求先完成
     * “检查 READY → 写入 GENERATING + 任务 + 快照”的原子提交。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ChatSessionEntity s where s.sessionId = :sessionId")
    Optional<ChatSessionEntity> findByIdForUpdate(@Param("sessionId") String sessionId);
}
