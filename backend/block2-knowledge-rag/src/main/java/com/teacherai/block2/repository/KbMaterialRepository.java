package com.teacherai.block2.repository;

import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.contract.knowledge.MaterialStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** {@code kb_material} 数据访问接口（按 project_id 隔离查询与秒传去重）。 */
public interface KbMaterialRepository extends JpaRepository<KbMaterialEntity, String> {

    List<KbMaterialEntity> findByProjectIdOrderByCreatedAtDesc(String projectId);

    List<KbMaterialEntity> findByProjectIdAndStatus(String projectId, MaterialStatus status);

    Optional<KbMaterialEntity> findFirstByProjectIdAndSha256AndStatusOrderByCreatedAtAsc(
            String projectId, String sha256, MaterialStatus status);

    Optional<KbMaterialEntity> findFirstByProjectIdAndSha256AndStatusInOrderByCreatedAtAsc(
            String projectId, String sha256, Collection<MaterialStatus> statuses);

    List<KbMaterialEntity> findByStatusInOrderByCreatedAtAsc(Collection<MaterialStatus> statuses);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update KbMaterialEntity m
               set m.status = :targetStatus,
                   m.errorMsg = null,
                   m.updatedAt = :updatedAt
             where m.materialId = :materialId
               and m.status not in :blockedStatuses
            """)
    int transitionStatusIfNotIn(@Param("materialId") String materialId,
                                @Param("targetStatus") MaterialStatus targetStatus,
                                @Param("updatedAt") Instant updatedAt,
                                @Param("blockedStatuses") Collection<MaterialStatus> blockedStatuses);
}
