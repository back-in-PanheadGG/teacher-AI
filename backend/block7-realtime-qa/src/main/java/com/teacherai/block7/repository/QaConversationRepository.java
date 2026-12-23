package com.teacherai.block7.repository;

import com.teacherai.block7.entity.QaConversationEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QaConversationRepository extends JpaRepository<QaConversationEntity, String> {

    Optional<QaConversationEntity> findByStudentIdAndLearningSessionId(String studentId, String learningSessionId);

    // A session ID is unique only in combination with a student ID.
    List<QaConversationEntity> findByLearningSessionId(String learningSessionId);
}
