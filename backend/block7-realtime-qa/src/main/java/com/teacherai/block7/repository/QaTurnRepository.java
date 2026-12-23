package com.teacherai.block7.repository;

import com.teacherai.block7.entity.QaTurnEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QaTurnRepository extends JpaRepository<QaTurnEntity, String> {

    List<QaTurnEntity> findByStudentIdAndLearningSessionIdOrderByCreatedAtAsc(
            String studentId, String learningSessionId);

    Optional<QaTurnEntity> findByStudentIdAndTurnId(String studentId, String turnId);

    long countByStudentIdAndLearningSessionIdAndKnowledgePoint(
            String studentId, String learningSessionId, String knowledgePoint);
}
