CREATE TABLE IF NOT EXISTS lesson_version (
    version_id VARCHAR(64) PRIMARY KEY,
    project_id VARCHAR(64) NOT NULL,
    version_no INT NOT NULL,
    snapshot_json LONGTEXT NOT NULL,
    CONSTRAINT uk_lesson_project_version UNIQUE (project_id, version_no)
);
CREATE TABLE IF NOT EXISTS lesson_export (
    export_id VARCHAR(64) PRIMARY KEY,
    project_id VARCHAR(64) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(128) NOT NULL,
    content_bytes LONGBLOB NOT NULL
);
