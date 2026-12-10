package com.teacherai.block1.repository;

import com.teacherai.block1.repository.entity.SysAsyncTaskEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SysAsyncTaskRepository extends JpaRepository<SysAsyncTaskEntity, String> {

    List<SysAsyncTaskEntity> findTop50ByProjectIdOrderByCreatedAtDesc(String projectId);
}
