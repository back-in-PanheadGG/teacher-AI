package com.teacherai.block2.repository;

import com.teacherai.block2.repository.entity.KbChunkEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * kb_chunk 数据访问。
 */
public interface KbChunkRepository extends JpaRepository<KbChunkEntity, String> {

    List<KbChunkEntity> findByMaterialIdOrderByChunkIndexAsc(String materialId);

    List<KbChunkEntity> findByProjectId(String projectId);

    Page<KbChunkEntity> findByMaterialIdOrderByChunkIndexAsc(String materialId, Pageable pageable);

    long countByMaterialId(String materialId);

    long countByProjectId(String projectId);

    @Transactional
    @Modifying
    @Query("delete from KbChunkEntity c where c.materialId = :materialId")
    int deleteAllByMaterialId(@Param("materialId") String materialId);

    @Transactional
    @Modifying
    @Query("delete from KbChunkEntity c where c.projectId = :projectId")
    int deleteAllByProjectId(@Param("projectId") String projectId);
}
