-- ============================================================================
-- Block 1 (sys_) 数据库建表脚本（兼容 MySQL 8.0+）
-- 模块：block1-infra-ai（基础底座、异步任务中心、模型调用日志）
-- ============================================================================

CREATE TABLE IF NOT EXISTS sys_project (
    id          VARCHAR(36)  NOT NULL COMMENT '项目唯一 ID (UUID)',
    name        VARCHAR(128) NOT NULL COMMENT '备课项目名称',
    subject     VARCHAR(64)  NOT NULL COMMENT '所属学科',
    owner_id    VARCHAR(64)  NOT NULL COMMENT '所属教师 ID',
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_sys_project_owner (owner_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='备课项目表';

CREATE TABLE IF NOT EXISTS sys_async_task (
    task_id      VARCHAR(36)  NOT NULL COMMENT '全局唯一任务 ID',
    project_id   VARCHAR(36)  NOT NULL COMMENT '归属项目 ID',
    task_type    VARCHAR(32)  NOT NULL COMMENT '任务类型: PARSE / GENERATE / EXPORT',
    status       VARCHAR(16)  NOT NULL COMMENT '任务状态: PENDING / RUNNING / SUCCEEDED / FAILED',
    progress     INT          NOT NULL DEFAULT 0 COMMENT '进度百分比 0-100',
    message      VARCHAR(512) NULL COMMENT '阶段说明或失败原因',
    payload_json LONGTEXT     NULL COMMENT '任务结果负载 JSON',
    created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (task_id),
    KEY idx_sys_async_task_project (project_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='跨模块统一异步任务状态表';

CREATE TABLE IF NOT EXISTS sys_model_log (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '日志主键',
    project_id    VARCHAR(36)  NULL COMMENT '关联项目 ID',
    scene         VARCHAR(64)  NOT NULL COMMENT '调用场景 (CHAT/STRUCTURED/EMBED/ASR/VISION)',
    model_name    VARCHAR(64)  NOT NULL COMMENT '模型名称',
    latency_ms    BIGINT       NOT NULL DEFAULT 0 COMMENT '调用耗时 (ms)',
    prompt_tokens INT          NOT NULL DEFAULT 0 COMMENT '输入 Token 估算/统计数',
    status        VARCHAR(16)  NOT NULL COMMENT '调用状态: SUCCESS / FAILED',
    error_msg     TEXT         NULL COMMENT '失败错误信息',
    created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '调用时间',
    PRIMARY KEY (id),
    KEY idx_sys_model_log_project (project_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='大模型与语音转写调用审计日志表';
