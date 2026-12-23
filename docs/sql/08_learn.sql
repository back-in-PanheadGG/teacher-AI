-- Block 8: block8-adaptive-learning (table prefix: learn_)
-- 存储自适应学习状态机、精确书签锚点、知识点掌握度及互动小测作答记录。

CREATE TABLE IF NOT EXISTS learn_session (
    session_id                  VARCHAR(64)   NOT NULL,
    student_id                  VARCHAR(64)   NOT NULL,
    publication_id              VARCHAR(64)   NOT NULL,
    project_id                  VARCHAR(64)   NOT NULL,
    version_id                  VARCHAR(64)   NOT NULL,
    version_no                  INT           NOT NULL,
    script_id                   VARCHAR(64)   NOT NULL,
    course_title                VARCHAR(200)  NOT NULL,
    state                       VARCHAR(32)   NOT NULL,
    state_version               BIGINT        NOT NULL DEFAULT 0,
    current_bookmark_json       LONGTEXT      NOT NULL,
    resume_anchor_json          LONGTEXT      NULL,
    supplement_round            INT           NOT NULL DEFAULT 0,
    max_supplement_rounds       INT           NOT NULL DEFAULT 2,
    last_assessment_level       VARCHAR(32)   NULL,
    last_assessment_reason      VARCHAR(500)  NULL,
    resume_bridge_text          VARCHAR(1000) NULL,
    active_supplement_json      LONGTEXT      NULL,
    completed_segment_ids_json  LONGTEXT      NOT NULL,
    total_segments              INT           NOT NULL DEFAULT 0,
    progress_percent            INT           NOT NULL DEFAULT 0,
    started_at                  TIMESTAMP(6)  NOT NULL,
    updated_at                  TIMESTAMP(6)  NOT NULL,
    PRIMARY KEY (session_id),
    KEY idx_learn_session_student_publication_updated_at (student_id, publication_id, updated_at),
    KEY idx_learn_session_student_updated_at (student_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS learn_mastery (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    session_id       VARCHAR(64)  NOT NULL,
    student_id       VARCHAR(64)  NOT NULL,
    publication_id   VARCHAR(64)  NOT NULL,
    version_id       VARCHAR(64)  NOT NULL,
    block_id         VARCHAR(64)  NOT NULL,
    knowledge_point  VARCHAR(200) NOT NULL,
    status           VARCHAR(32)  NOT NULL,
    mastery_score    INT          NOT NULL DEFAULT 0,
    interrupt_count  INT          NOT NULL DEFAULT 0,
    supplement_count INT          NOT NULL DEFAULT 0,
    quiz_attempts    INT          NOT NULL DEFAULT 0,
    quiz_correct     INT          NOT NULL DEFAULT 0,
    updated_at       TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_learn_mastery_session_block (session_id, block_id),
    KEY idx_learn_mastery_student_publication_version (student_id, publication_id, version_id),
    CONSTRAINT ck_learn_mastery_score CHECK (mastery_score BETWEEN 0 AND 100),
    CONSTRAINT ck_learn_mastery_status CHECK (status IN ('NOT_STARTED', 'IN_PROGRESS', 'NEEDS_REVIEW', 'MASTERED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS learn_quiz_attempt (
    attempt_id       VARCHAR(64)  NOT NULL,
    session_id       VARCHAR(64)  NOT NULL,
    student_id       VARCHAR(64)  NOT NULL,
    publication_id   VARCHAR(64)  NOT NULL,
    version_id       VARCHAR(64)  NOT NULL,
    block_id         VARCHAR(64)  NOT NULL,
    knowledge_point  VARCHAR(200) NOT NULL,
    quiz_id          VARCHAR(64)  NOT NULL,
    selected_key     VARCHAR(32)  NOT NULL,
    correct_key      VARCHAR(32)  NOT NULL,
    correct          BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (attempt_id),
    KEY idx_learn_quiz_attempt_session_block_created_at (session_id, block_id, created_at),
    KEY idx_learn_quiz_attempt_student_publication_created_at (student_id, publication_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
