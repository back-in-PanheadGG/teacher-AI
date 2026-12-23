package com.teacherai.block8.repository;

import com.teacherai.block8.entity.LearnQuizAttemptEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LearnQuizAttemptRepository extends JpaRepository<LearnQuizAttemptEntity, String> {

    List<LearnQuizAttemptEntity> findBySessionIdOrderByCreatedAtDesc(String sessionId);
}
