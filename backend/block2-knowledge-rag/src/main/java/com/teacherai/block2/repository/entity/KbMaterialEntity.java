package com.teacherai.block2.repository.entity;

import com.teacherai.contract.knowledge.MaterialStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * kb_material：资料原件元数据 + 解析状态机（PENDING / PARSING / READY / FAILED）。
 *
 * <p>刻意不使用 JPA 关联（{@code @ManyToOne}）而是保留裸 {@code project_id} 外键列：
 * 区块物理隔离要求跨模块只能通过 Java 契约通信，本表也只在本模块内读写，
 * 扁平结构既避免了 N+1，也避免了跨模块实体耦合。</p>
 */
@Entity
@Table(name = "kb_material", indexes = {
        @Index(name = "idx_kb_material_project", columnList = "project_id, created_at"),
        @Index(name = "idx_kb_material_sha256", columnList = "project_id, sha256"),
        @Index(name = "idx_kb_material_status", columnList = "project_id, status")
})
public class KbMaterialEntity {

    @Id
    @Column(name = "material_id", length = 36, nullable = false)
    private String materialId;

    @Column(name = "project_id", length = 36, nullable = false)
    private String projectId;

    @Column(name = "file_name", length = 255, nullable = false)
    private String fileName;

    @Column(name = "file_type", length = 16, nullable = false)
    private String fileType;

    @Column(name = "usage_tag", length = 32, nullable = false)
    private String usageTag;

    @Column(name = "file_path", length = 512, nullable = false)
    private String filePath;

    @Column(name = "sha256", length = 64, nullable = false)
    private String sha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 16, nullable = false)
    private MaterialStatus status;

    @Column(name = "chunk_count", nullable = false)
    private int chunkCount;

    @Column(name = "error_msg", length = 1024)
    private String errorMsg;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public KbMaterialEntity() {
    }

    public String getMaterialId() {
        return materialId;
    }

    public void setMaterialId(String materialId) {
        this.materialId = materialId;
    }

    public String getProjectId() {
        return projectId;
    }

    public void setProjectId(String projectId) {
        this.projectId = projectId;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getFileType() {
        return fileType;
    }

    public void setFileType(String fileType) {
        this.fileType = fileType;
    }

    public String getUsageTag() {
        return usageTag;
    }

    public void setUsageTag(String usageTag) {
        this.usageTag = usageTag;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
    }

    public MaterialStatus getStatus() {
        return status;
    }

    public void setStatus(MaterialStatus status) {
        this.status = status;
    }

    public int getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(int chunkCount) {
        this.chunkCount = chunkCount;
    }

    public String getErrorMsg() {
        return errorMsg;
    }

    public void setErrorMsg(String errorMsg) {
        this.errorMsg = errorMsg;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
