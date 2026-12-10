package com.teacherai.block1.repository;

import com.teacherai.block1.repository.entity.SysModelLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SysModelLogRepository extends JpaRepository<SysModelLogEntity, Long> {

    List<SysModelLogEntity> findTop50ByOrderByCreatedAtDesc();

    List<SysModelLogEntity> findTop50ByProjectIdOrderByCreatedAtDesc(String projectId);
}
