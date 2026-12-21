-- ============================================================================
-- Block 3 (chat_) 数据库建表脚本（兼容 MySQL 8.0+ / H2 MySQL 模式）
-- 模块：block3-orchestration（对话意图与教学编排引擎）
-- 说明：仅使用 chat_ 前缀，独立建表、独立读写，严禁跨模块 JOIN 他人表。
-- ============================================================================

CREATE TABLE IF NOT EXISTS chat_session (
    session_id         VARCHAR(36)  NOT NULL COMMENT '备课会话唯一 ID（sess-xxxxxxxxxxxx）',
    project_id         VARCHAR(36)  NOT NULL COMMENT '归属备课项目 ID',
    status             VARCHAR(32)  NOT NULL COMMENT '会话状态机：COLLECTING/READY_TO_GENERATE/GENERATING/COMPLETED',
    active_snapshot_id VARCHAR(36)  NULL COMMENT '当前 GENERATING 对应的意图快照 ID（拒绝迟到任务的收尾/回滚）',
    summary_text       TEXT         NULL COMMENT '超过 10 轮后，对早期对话的模型摘要（仅用于意图提取上下文）',
    summarized_until_msg_id BIGINT  NULL COMMENT '摘要已覆盖到的最后一条 chat_message.msg_id（增量压缩游标）',
    active_intent_json LONGTEXT     NOT NULL COMMENT '当前可编辑的结构化教学意图 IntentSnapshotDTO JSON',
    created_at         DATETIME(3)  NOT NULL COMMENT '会话创建时间',
    updated_at         DATETIME(3)  NOT NULL COMMENT '状态或意图最近变更时间',
    PRIMARY KEY (session_id),
    KEY idx_chat_session_project (project_id, created_at),
    KEY idx_chat_session_status (project_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='备课对话会话状态机与历史摘要表';

CREATE TABLE IF NOT EXISTS chat_message (
    msg_id     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '消息自增主键',
    session_id VARCHAR(36)  NOT NULL COMMENT '所属备课会话 ID',
    role       VARCHAR(16)  NOT NULL COMMENT '消息角色：USER/ASSISTANT',
    content    TEXT         NOT NULL COMMENT '消息文本（语音输入保存的是前端传入的转写文本）',
    input_type VARCHAR(32)  NOT NULL COMMENT '输入方式：TEXT/VOICE_TRANSCRIPT',
    created_at DATETIME(3)  NOT NULL COMMENT '消息创建时间',
    PRIMARY KEY (msg_id),
    KEY idx_chat_message_session (session_id, msg_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='备课多轮对话明细表';

CREATE TABLE IF NOT EXISTS chat_intent_snapshot (
    snapshot_id       VARCHAR(36) NOT NULL COMMENT '冻结意图快照 ID（snap-xxxxxxxxxxxx）',
    session_id        VARCHAR(36) NOT NULL COMMENT '所属备课会话 ID',
    project_id        VARCHAR(36) NOT NULL COMMENT '归属备课项目 ID',
    intent_json       LONGTEXT    NOT NULL COMMENT '触发时冻结的 IntentSnapshotDTO JSON（写入后不可修改）',
    task_id           VARCHAR(36) NOT NULL COMMENT '对应的课时生成异步任务 ID',
    result_version_id VARCHAR(36) NULL COMMENT '成功生成后的首个课时版本 ID（仅允许回填一次）',
    created_at        DATETIME(3) NOT NULL COMMENT '快照冻结时间',
    PRIMARY KEY (snapshot_id),
    KEY idx_chat_snapshot_session (session_id, created_at),
    KEY idx_chat_snapshot_project (project_id, created_at),
    KEY idx_chat_snapshot_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='生成触发时冻结的不可变教学意图快照表';

CREATE TABLE IF NOT EXISTS chat_task_notice (
    task_id     VARCHAR(36) NOT NULL COMMENT '待通知的生成任务 ID',
    session_id  VARCHAR(36) NOT NULL COMMENT '所属会话 ID',
    notice_json LONGTEXT    NOT NULL COMMENT '终态、消息和预览信息，发布成功后删除',
    PRIMARY KEY (task_id),
    KEY idx_chat_notice_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会话收尾事务内登记的待发任务通知';
