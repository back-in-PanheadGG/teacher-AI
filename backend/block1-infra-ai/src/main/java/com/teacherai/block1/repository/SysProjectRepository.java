package com.teacherai.block1.repository;

import com.teacherai.block1.repository.entity.SysProjectEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SysProjectRepository extends JpaRepository<SysProjectEntity, String> {

    List<SysProjectEntity> findByOwnerIdOrderByUpdatedAtDesc(String ownerId);
}
