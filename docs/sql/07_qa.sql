-- Block 7: block7-realtime-qa (table prefix: qa_)
-- 与教师端 chat_* 表物理隔离，按 (student_id, learning_session_id) 严格隔离学生多轮答疑上下文。

CREATE TABLE IF NOT EXISTS qa_conversation (
    conversation_id      VARCHAR(64)  NOT NULL,
    learning_session_id  VARCHAR(64)  NOT NULL,
    student_id           VARCHAR(64)  NOT NULL,
    publication_id       VARCHAR(64)  NOT NULL,
    project_id           VARCHAR(64)  NOT NULL,
    version_id           VARCHAR(64)  NOT NULL,
    turn_count           INT          NOT NULL DEFAULT 0,
    created_at           TIMESTAMP(6) NOT NULL,
    updated_at           TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (conversation_id),
    UNIQUE KEY uk_qa_conversation_student_session (student_id, learning_session_id),
    KEY idx_qa_conversation_student_publication (student_id, publication_id, version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS qa_turn (
    turn_id              VARCHAR(64)  NOT NULL,
    conversation_id      VARCHAR(64)  NOT NULL,
    learning_session_id  VARCHAR(64)  NOT NULL,
    student_id           VARCHAR(64)  NOT NULL,
    publication_id       VARCHAR(64)  NOT NULL,
    version_id           VARCHAR(64)  NOT NULL,
    block_id             VARCHAR(64)  NULL,
    knowledge_point      VARCHAR(200) NULL,
    mode                 VARCHAR(32)  NOT NULL,
    question             TEXT         NOT NULL,
    input_type           VARCHAR(32)  NOT NULL,
    answer               LONGTEXT     NOT NULL,
    citations_json       LONGTEXT     NOT NULL,
    evidence_insufficient BOOLEAN     NOT NULL DEFAULT FALSE,
    evidence_notice      VARCHAR(500) NULL,
    created_at           TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (turn_id),
    KEY idx_qa_turn_student_session_time (student_id, learning_session_id, created_at),
    KEY idx_qa_turn_conversation_time (conversation_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
