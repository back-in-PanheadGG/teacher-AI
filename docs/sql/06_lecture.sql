-- Block 6: block6-course-lecture (table prefix: lecture_)
-- 严禁与其他区块表执行跨模块 SQL JOIN；需跨模块数据一律通过 common-contract 接口访问。

CREATE TABLE IF NOT EXISTS lecture_publication (
    publication_id      VARCHAR(64)   NOT NULL,
    project_id          VARCHAR(64)   NOT NULL,
    version_id          VARCHAR(64)   NOT NULL,
    version_no          INT           NOT NULL,
    course_title        VARCHAR(200)  NOT NULL,
    subject             VARCHAR(64)   NOT NULL,
    teacher_id          VARCHAR(64)   NOT NULL,
    description         VARCHAR(1000) NULL,
    status              VARCHAR(32)   NOT NULL,
    active_script_id    VARCHAR(64)   NULL,
    allow_code_sandbox  BOOLEAN       NOT NULL DEFAULT FALSE,
    segment_count       INT           NOT NULL DEFAULT 0,
    estimated_minutes   INT           NOT NULL DEFAULT 1,
    published_at        TIMESTAMP(6)  NULL,
    created_at          TIMESTAMP(6)  NOT NULL,
    updated_at          TIMESTAMP(6)  NOT NULL,
    PRIMARY KEY (publication_id),
    KEY idx_lecture_publication_project (project_id, updated_at),
    KEY idx_lecture_publication_status (status, published_at),
    KEY idx_lecture_publication_version (version_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS lecture_script (
    script_id               VARCHAR(64)  NOT NULL,
    project_id              VARCHAR(64)  NOT NULL,
    version_id              VARCHAR(64)  NOT NULL,
    version_no              INT          NOT NULL,
    teacher_id              VARCHAR(64)  NOT NULL,
    course_title            VARCHAR(200) NOT NULL,
    subject                 VARCHAR(64)  NOT NULL,
    status                  VARCHAR(32)  NOT NULL,
    total_estimated_seconds INT          NOT NULL DEFAULT 0,
    script_json             LONGTEXT     NOT NULL,
    created_at              TIMESTAMP(6) NOT NULL,
    updated_at              TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (script_id),
    KEY idx_lecture_script_project (project_id, version_id, updated_at),
    KEY idx_lecture_script_version (version_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
