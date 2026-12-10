package com.teacherai.block2.repository.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * kb_chunk：带页码/时间定位的文本切片 + 本地向量索引（方案 A：向量以 float 数组 JSON 落库）。
 *
 * <p>{@code project_id} 冗余存储是刻意的：检索时只需一条 {@code where project_id = ?} 就能完成
 * 项目级隔离，不需要 JOIN 任何其它模块的表（团队红线 2）。</p>
 */
@Entity
@Table(name = "kb_chunk", indexes = {
        @Index(name = "idx_kb_chunk_material", columnList = "material_id, chunk_index"),
        @Index(name = "idx_kb_chunk_project", columnList = "project_id")
})
public class KbChunkEntity {

    @Id
    @Column(name = "chunk_id", length = 36, nullable = false)
    private String chunkId;

    @Column(name = "material_id", length = 36, nullable = false)
    private String materialId;

    @Column(name = "project_id", length = 36, nullable = false)
    private String projectId;

    @Column(name = "chunk_index", nullable = false)
    private int chunkIndex;

    @Column(name = "section_title", length = 255)
    private String sectionTitle;

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "source_locator", length = 64, nullable = false)
    private String sourceLocator;

    @Column(name = "token_count", nullable = false)
    private int tokenCount;

    @Column(name = "embedding_json", columnDefinition = "LONGTEXT")
    private String embeddingJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public KbChunkEntity() {
    }

    public String getChunkId() {
        return chunkId;
    }

    public void setChunkId(String chunkId) {
        this.chunkId = chunkId;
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

    public int getChunkIndex() {
        return chunkIndex;
    }

    public void setChunkIndex(int chunkIndex) {
        this.chunkIndex = chunkIndex;
    }

    public String getSectionTitle() {
        return sectionTitle;
    }

    public void setSectionTitle(String sectionTitle) {
        this.sectionTitle = sectionTitle;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getSourceLocator() {
        return sourceLocator;
    }

    public void setSourceLocator(String sourceLocator) {
        this.sourceLocator = sourceLocator;
    }

    public int getTokenCount() {
        return tokenCount;
    }

    public void setTokenCount(int tokenCount) {
        this.tokenCount = tokenCount;
    }

    public String getEmbeddingJson() {
        return embeddingJson;
    }

    public void setEmbeddingJson(String embeddingJson) {
        this.embeddingJson = embeddingJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
