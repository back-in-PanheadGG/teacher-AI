package com.teacherai.block6.repository;

import com.teacherai.block6.entity.LectureScriptEntity;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LectureScriptRepository extends JpaRepository<LectureScriptEntity, String> {

    List<LectureScriptEntity> findByProjectIdAndVersionIdOrderByUpdatedAtDesc(
            String projectId, String versionId);

    Optional<LectureScriptEntity> findFirstByVersionIdOrderByUpdatedAtDesc(String versionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from LectureScriptEntity s where s.scriptId = :scriptId")
    Optional<LectureScriptEntity> lockByScriptId(@Param("scriptId") String scriptId);
}
