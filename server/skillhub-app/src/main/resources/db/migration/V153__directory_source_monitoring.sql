-- Pull credentials remain in deployment secrets. SCIM is the only bearer connection.
ALTER TABLE directory_connection
    DROP CONSTRAINT ck_directory_connection_protocol,
    DROP CONSTRAINT ck_directory_connection_protocol_credential,
    ADD CONSTRAINT ck_directory_connection_protocol CHECK (
        protocol IN ('SCIM_2_0', 'FEISHU', 'LDAP', 'AD', 'DINGTALK', 'WECOM')),
    ADD CONSTRAINT ck_directory_connection_protocol_credential CHECK (
        (protocol = 'SCIM_2_0' AND secret_hash IS NOT NULL AND token_hint IS NOT NULL AND secret_version > 0)
        OR (protocol <> 'SCIM_2_0' AND secret_hash IS NULL AND token_hint IS NULL AND secret_version = 0));

-- A single locked row owns the next scheduled instant, current lease and alert per source.
ALTER TABLE directory_reconciliation_source
    DROP CONSTRAINT directory_reconciliation_source_organization_id_key,
    ADD COLUMN profile VARCHAR(64) NOT NULL DEFAULT 'feishu',
    ADD COLUMN interval_minutes INTEGER,
    ADD COLUMN next_at TIMESTAMPTZ,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN generation BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN last_read_at TIMESTAMPTZ,
    ADD COLUMN last_applied_at TIMESTAMPTZ,
    ADD COLUMN duration_ms BIGINT,
    ADD COLUMN failures INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN alert VARCHAR(48),
    ADD COLUMN alert_since TIMESTAMPTZ,
    ADD COLUMN retryable BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN member_count INTEGER,
    ADD CONSTRAINT uq_directory_pull_profile UNIQUE (organization_id, profile);

CREATE INDEX idx_directory_pull_due ON directory_reconciliation_source (next_at) WHERE next_at IS NOT NULL;

-- Historic previews lack the new approval evidence. Keep their history and require a new read.
UPDATE directory_reconciliation_source SET revision = revision + 1;

CREATE TABLE directory_scim_receipt (
    organization_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL,
    http_status INTEGER NOT NULL,
    PRIMARY KEY (organization_id, directory_connection_id),
    FOREIGN KEY (organization_id, directory_connection_id) REFERENCES directory_connection (organization_id, id)
);
