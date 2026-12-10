-- V137: SCIM connections retain their bearer credentials. Feishu connections own directory
-- facts but use an application credential supplied outside this database.
ALTER TABLE directory_connection
    DROP CONSTRAINT ck_directory_connection_protocol,
    DROP CONSTRAINT ck_directory_connection_secret_version,
    ALTER COLUMN secret_hash DROP NOT NULL,
    ALTER COLUMN token_hint DROP NOT NULL,
    ADD CONSTRAINT ck_directory_connection_protocol CHECK (protocol IN ('SCIM_2_0', 'FEISHU')),
    ADD CONSTRAINT ck_directory_connection_protocol_credential CHECK (
        (protocol = 'SCIM_2_0' AND secret_hash IS NOT NULL AND token_hint IS NOT NULL AND secret_version > 0)
        OR (protocol = 'FEISHU' AND secret_hash IS NULL AND token_hint IS NULL AND secret_version = 0)
    );

-- A pilot organization can configure a single source with one selected group.
CREATE TABLE directory_reconciliation_source (
    organization_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    app_id VARCHAR(128) NOT NULL,
    group_id VARCHAR(256) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    scope_fingerprint VARCHAR(64),
    PRIMARY KEY (organization_id, directory_connection_id),
    UNIQUE (organization_id),
    FOREIGN KEY (organization_id, directory_connection_id)
        REFERENCES directory_connection (organization_id, id)
);

CREATE TABLE directory_reconciliation_run (
    organization_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    id VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    authority_version BIGINT NOT NULL,
    source_revision BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    payload JSONB NOT NULL,
    PRIMARY KEY (organization_id, directory_connection_id, id),
    FOREIGN KEY (organization_id, directory_connection_id)
        REFERENCES directory_reconciliation_source (organization_id, directory_connection_id)
);

CREATE INDEX idx_directory_reconciliation_run_history
    ON directory_reconciliation_run (organization_id, directory_connection_id, created_at DESC, id DESC);
