-- Persisted draft revision snapshots for browsing historical revisions,
-- comparing file diffs between revisions, and restoring an earlier revision
-- as a new revision without overwriting history. Snapshot file rows point
-- directly to the existing content-addressed object storage blobs.

CREATE TABLE draft_revision (
    id BIGSERIAL PRIMARY KEY,
    draft_id BIGINT NOT NULL REFERENCES skill_draft(id) ON DELETE CASCADE,
    revision INT NOT NULL,
    content_digest VARCHAR(64) NOT NULL,
    file_count INT NOT NULL,
    total_size BIGINT NOT NULL,
    source VARCHAR(32) NOT NULL,
    restored_from_revision INT,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_draft_revision UNIQUE (draft_id, revision)
);

CREATE INDEX idx_draft_revision_draft_rev
    ON draft_revision(draft_id, revision DESC);

CREATE TABLE draft_revision_file (
    id BIGSERIAL PRIMARY KEY,
    draft_id BIGINT NOT NULL REFERENCES skill_draft(id) ON DELETE CASCADE,
    revision INT NOT NULL,
    file_path VARCHAR(512) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    size BIGINT NOT NULL,
    content_type VARCHAR(128),
    storage_key VARCHAR(768) NOT NULL,
    CONSTRAINT uq_draft_revision_file UNIQUE (draft_id, revision, file_path),
    CONSTRAINT fk_draft_revision_file_revision
        FOREIGN KEY (draft_id, revision)
        REFERENCES draft_revision(draft_id, revision) ON DELETE CASCADE
);

CREATE INDEX idx_draft_revision_file_draft_rev
    ON draft_revision_file(draft_id, revision);

-- Backfill current state of any pre-existing drafts so every existing draft
-- immediately has an inspectable baseline snapshot.
INSERT INTO draft_revision (
    draft_id, revision, content_digest, file_count, total_size,
    source, restored_from_revision, created_by, created_at
)
SELECT
    d.id,
    d.revision,
    d.content_digest,
    COALESCE(f.file_count, 0),
    COALESCE(f.total_size, 0),
    'BACKFILL',
    NULL,
    d.owner_id,
    d.updated_at
FROM skill_draft d
LEFT JOIN (
    SELECT draft_id, COUNT(*)::INT AS file_count, COALESCE(SUM(size), 0)::BIGINT AS total_size
    FROM draft_file
    GROUP BY draft_id
) f ON f.draft_id = d.id;

INSERT INTO draft_revision_file (
    draft_id, revision, file_path, sha256, size, content_type, storage_key
)
SELECT
    d.id,
    d.revision,
    f.file_path,
    f.sha256,
    f.size,
    f.content_type,
    f.storage_key
FROM skill_draft d
JOIN draft_file f ON f.draft_id = d.id;
