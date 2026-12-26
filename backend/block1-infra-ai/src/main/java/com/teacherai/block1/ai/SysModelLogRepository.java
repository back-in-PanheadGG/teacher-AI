package com.teacherai.block1.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/**
 * {@code sys_model_log} 数据访问接口。
 */
public interface SysModelLogRepository extends JpaRepository<SysModelLogEntity, Long> {

    List<SysModelLogEntity> findTop50ByOrderByCreatedAtDesc();

    List<SysModelLogEntity> findTop50ByProjectIdOrderByCreatedAtDesc(String projectId);

    List<SysModelLogEntity> findTop50ByProjectIdInOrderByCreatedAtDesc(Collection<String> projectIds);
}
