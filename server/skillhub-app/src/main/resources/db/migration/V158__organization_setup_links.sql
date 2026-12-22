CREATE TABLE organization_setup_link (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    token_hash CHAR(64) NOT NULL UNIQUE,
    scopes VARCHAR(256) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    last_used_at TIMESTAMPTZ,
    recipient_label VARCHAR(200),
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_organization_setup_link_version CHECK (version >= 0),
    CONSTRAINT ck_organization_setup_link_scopes CHECK (length(btrim(scopes)) > 0)
);

CREATE INDEX idx_organization_setup_link_organization_active
    ON organization_setup_link (organization_id, created_at DESC)
    WHERE revoked_at IS NULL;
