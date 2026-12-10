-- ============================================================================
-- Block 2 (kb_) 数据库建表脚本（兼容 MySQL 8.0+ / H2 MySQL 模式）
-- 模块：block2-knowledge-rag（资料解析与本地知识检索 RAG）
-- 说明：仅使用 kb_ 前缀，独立建表、独立读写，严禁跨模块 JOIN 他人表。
-- ============================================================================

CREATE TABLE IF NOT EXISTS kb_material (
    material_id VARCHAR(36)  NOT NULL COMMENT '资料唯一 ID（mat-xxxxxxxxxxxx）',
    project_id  VARCHAR(36)  NOT NULL COMMENT '归属备课项目 ID',
    file_name   VARCHAR(255) NOT NULL COMMENT '原始文件名（教师上传时的名称）',
    file_type   VARCHAR(16)  NOT NULL COMMENT '文件扩展名（pdf/pptx/docx/txt/mp3/mp4...）',
    usage_tag   VARCHAR(32)  NOT NULL COMMENT '引用用途标签：主教材/参考课件/实验指导/课堂视频',
    file_path   VARCHAR(512) NOT NULL COMMENT '原件本地相对路径 storage/materials/{projectId}/{materialId}.{ext}',
    sha256      VARCHAR(64)  NOT NULL COMMENT '文件内容 SHA-256 摘要（用于秒传去重）',
    status      VARCHAR(16)  NOT NULL COMMENT '解析状态机：PENDING/PARSING/READY/FAILED',
    chunk_count INT          NOT NULL DEFAULT 0 COMMENT '解析产出的切片总数',
    error_msg   VARCHAR(1024) NULL COMMENT '解析失败原因（便于前端与教师定位）',
    created_at  DATETIME(3)  NOT NULL COMMENT '上传时间',
    updated_at  DATETIME(3)  NOT NULL COMMENT '状态最近变更时间',
    PRIMARY KEY (material_id),
    KEY idx_kb_material_project (project_id, created_at),
    KEY idx_kb_material_sha256 (project_id, sha256),
    KEY idx_kb_material_status (project_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资料原件元数据与解析状态机表';

CREATE TABLE IF NOT EXISTS kb_chunk (
    chunk_id       VARCHAR(36) NOT NULL COMMENT '切片唯一 ID（chk-xxxxxxxxxxxx）',
    material_id    VARCHAR(36) NOT NULL COMMENT '所属资料 ID',
    project_id     VARCHAR(36) NOT NULL COMMENT '所属项目 ID（冗余存储，避免跨模块 JOIN 做项目隔离）',
    chunk_index    INT         NOT NULL COMMENT '切片在本文档内的全局顺序号（从 0 开始）',
    section_title  VARCHAR(255) NULL COMMENT '所属章节标题（PDF 书签/PPT 标题/DOCX 标题样式）',
    content        TEXT        NOT NULL COMMENT '切片正文（滑动窗口 300~500 字，重叠 50~80 字）',
    source_locator VARCHAR(64) NOT NULL COMMENT '证据锚点：第 12 页 / 02:15-03:00 / 第 18 段',
    token_count    INT         NOT NULL DEFAULT 0 COMMENT '切片字符数（token 估算基准）',
    embedding_json LONGTEXT    NULL COMMENT '向量序列化（方案 A：float 数组 JSON，内存余弦相似度检索）',
    created_at     DATETIME(3) NOT NULL COMMENT '切片建立时间',
    PRIMARY KEY (chunk_id),
    KEY idx_kb_chunk_material (material_id, chunk_index),
    KEY idx_kb_chunk_project (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='带页码/时间定位的文本切片与本地向量索引表';
