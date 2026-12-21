package com.teacherai.block3.repository;

import com.teacherai.block3.entity.ChatTaskNoticeEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface ChatTaskNoticeRepository extends JpaRepository<ChatTaskNoticeEntity, String> {

    List<ChatTaskNoticeEntity> findBySessionId(String sessionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ChatTaskNoticeEntity> findByTaskId(String taskId);
}
