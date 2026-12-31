-- Automated Agent Skill Evaluation Platform: standalone tables for evaluation
-- datasets (USER_PROVIDED / MODEL_GENERATED), evaluation tasks, and immutable
-- evaluation reports. Foreign keys to namespace/skill/skill_version cascade on
-- hard deletion (irreversible resource removal), while eval_task.dataset_id uses
-- ON DELETE RESTRICT so a dataset referenced by an evaluation task cannot be
-- silently detached.

CREATE TABLE eval_dataset (
    id BIGSERIAL PRIMARY KEY,
    namespace_id BIGINT NOT NULL REFERENCES namespace(id) ON DELETE CASCADE,
    skill_id BIGINT NOT NULL REFERENCES skill(id) ON DELETE CASCADE,
    name VARCHAR(128) NOT NULL,
    source VARCHAR(32) NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL,
    snapshot_uri VARCHAR(768),
    case_count INT NOT NULL DEFAULT 0,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    frozen_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_eval_dataset_case_count CHECK (case_count >= 0)
);

CREATE INDEX idx_eval_dataset_skill_created
    ON eval_dataset(skill_id, created_at DESC);

CREATE INDEX idx_eval_dataset_namespace
    ON eval_dataset(namespace_id);

CREATE TABLE eval_task (
    id BIGSERIAL PRIMARY KEY,
    namespace_id BIGINT NOT NULL REFERENCES namespace(id) ON DELETE CASCADE,
    skill_id BIGINT NOT NULL REFERENCES skill(id) ON DELETE CASCADE,
    skill_version_id BIGINT NOT NULL REFERENCES skill_version(id) ON DELETE CASCADE,
    skill_version VARCHAR(64) NOT NULL,
    dataset_id BIGINT REFERENCES eval_dataset(id) ON DELETE RESTRICT,
    runtime_type VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    status_reason TEXT,
    container_id VARCHAR(128),
    timeout_seconds INT NOT NULL DEFAULT 300,
    cancel_requested BOOLEAN NOT NULL DEFAULT FALSE,
    report_id BIGINT,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_eval_task_timeout_seconds CHECK (timeout_seconds > 0)
);

CREATE INDEX idx_eval_task_skill_created
    ON eval_task(skill_id, created_at DESC);

CREATE INDEX idx_eval_task_namespace
    ON eval_task(namespace_id);

CREATE INDEX idx_eval_task_skill_version
    ON eval_task(skill_version_id);

CREATE INDEX idx_eval_task_dataset
    ON eval_task(dataset_id);

CREATE INDEX idx_eval_task_status_created
    ON eval_task(status, created_at);

CREATE TABLE eval_report (
    id BIGSERIAL PRIMARY KEY,
    task_id BIGINT NOT NULL REFERENCES eval_task(id) ON DELETE CASCADE,
    case_results JSONB NOT NULL,
    overall_score DOUBLE PRECISION NOT NULL,
    log_uri VARCHAR(768),
    trajectory_uri VARCHAR(768),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_eval_report_task UNIQUE (task_id),
    CONSTRAINT chk_eval_report_overall_score CHECK (overall_score >= 0.0 AND overall_score <= 1.0)
);
