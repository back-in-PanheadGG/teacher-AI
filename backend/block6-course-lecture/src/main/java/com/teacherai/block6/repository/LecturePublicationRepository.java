package com.teacherai.block6.repository;

import com.teacherai.block6.entity.LecturePublicationEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LecturePublicationRepository extends JpaRepository<LecturePublicationEntity, String> {

    List<LecturePublicationEntity> findByProjectIdOrderByUpdatedAtDesc(String projectId);

    List<LecturePublicationEntity> findByStatusOrderByPublishedAtDesc(String status);

    Optional<LecturePublicationEntity> findByPublicationIdAndStatus(String publicationId, String status);

    boolean existsByVersionIdAndStatus(String versionId, String status);

    List<LecturePublicationEntity> findByVersionIdAndStatus(String versionId, String status);

    boolean existsByActiveScriptId(String activeScriptId);

    Optional<LecturePublicationEntity> findFirstByProjectIdAndVersionIdAndStatus(
            String projectId, String versionId, String status);
}
