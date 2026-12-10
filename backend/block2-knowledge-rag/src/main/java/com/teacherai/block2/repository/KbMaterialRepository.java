package com.teacherai.block2.repository;

import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.contract.knowledge.MaterialStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * kb_material 数据访问。所有查询都以 project_id 为第一过滤条件，天然完成项目级隔离。
 */
public interface KbMaterialRepository extends JpaRepository<KbMaterialEntity, String> {

    List<KbMaterialEntity> findByProjectIdOrderByCreatedAtDesc(String projectId);

    List<KbMaterialEntity> findByProjectIdAndStatus(String projectId, MaterialStatus status);

    /** 秒传去重：同项目内同 SHA-256 且已解析成功的第一条资料。 */
    Optional<KbMaterialEntity> findFirstByProjectIdAndSha256AndStatusOrderByCreatedAtAsc(
            String projectId, String sha256, MaterialStatus status);

    List<KbMaterialEntity> findByProjectIdAndMaterialIdIn(String projectId, List<String> materialIds);

    long countByProjectId(String projectId);
}
