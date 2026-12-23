package com.teacherai.block8.repository;

import com.teacherai.block8.entity.LearnSessionEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LearnSessionRepository extends JpaRepository<LearnSessionEntity, String> {

    List<LearnSessionEntity> findByStudentIdOrderByUpdatedAtDesc(String studentId);

    List<LearnSessionEntity> findByStudentIdAndPublicationIdOrderByUpdatedAtDesc(
            String studentId, String publicationId);

    Optional<LearnSessionEntity> findFirstByStudentIdAndPublicationIdOrderByUpdatedAtDesc(
            String studentId, String publicationId);

    Optional<LearnSessionEntity> findBySessionIdAndStudentId(String sessionId, String studentId);
}
