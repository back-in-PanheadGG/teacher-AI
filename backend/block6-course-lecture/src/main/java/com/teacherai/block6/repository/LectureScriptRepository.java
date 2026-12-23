package com.teacherai.block6.repository;

import com.teacherai.block6.entity.LectureScriptEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LectureScriptRepository extends JpaRepository<LectureScriptEntity, String> {

    List<LectureScriptEntity> findByProjectIdAndVersionIdOrderByUpdatedAtDesc(
            String projectId, String versionId);

    Optional<LectureScriptEntity> findFirstByVersionIdOrderByUpdatedAtDesc(String versionId);
}
