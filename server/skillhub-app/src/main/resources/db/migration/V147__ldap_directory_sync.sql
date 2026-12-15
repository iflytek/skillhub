-- LDAP binds use a separate encrypted service credential, never a SCIM bearer.
ALTER TABLE directory_connection
    DROP CONSTRAINT ck_directory_connection_protocol,
    DROP CONSTRAINT ck_directory_connection_protocol_credential,
    ADD CONSTRAINT ck_directory_connection_protocol CHECK (protocol IN ('SCIM_2_0', 'FEISHU', 'LDAP')),
    ADD CONSTRAINT ck_directory_connection_protocol_credential CHECK (
        (protocol = 'SCIM_2_0' AND secret_hash IS NOT NULL AND token_hint IS NOT NULL AND secret_version > 0)
        OR (protocol IN ('FEISHU','LDAP') AND secret_hash IS NULL AND token_hint IS NULL AND secret_version = 0)
    );

CREATE TABLE ldap_sync_source (
    organization_id varchar(64) NOT NULL,
    connection_id varchar(64) NOT NULL,
    authority varchar(128) NOT NULL,
    subject_type varchar(64) NOT NULL,
    login_connection_id varchar(64),
    config jsonb NOT NULL,
    identity_hash varchar(64),
    version bigint NOT NULL DEFAULT 1,
    secret_version bigint NOT NULL DEFAULT 0,
    envelope jsonb,
    verified_hash varchar(64),
    diagnostic varchar(64),
    checks jsonb NOT NULL DEFAULT '{}',
    interval_minutes integer NOT NULL DEFAULT 0,
    auto_suspend boolean NOT NULL DEFAULT false,
    approved_by varchar(128),
    next_run timestamptz,
    last_read timestamptz,
    last_applied timestamptz,
    baseline varchar(64),
    people_count integer,
    group_count integer,
    generation bigint NOT NULL DEFAULT 0,
    lease_until timestamptz,
    PRIMARY KEY (organization_id,connection_id),
    UNIQUE (organization_id,authority),
    FOREIGN KEY (organization_id,connection_id) REFERENCES directory_connection(organization_id,id)
);
CREATE INDEX idx_ldap_sync_due ON ldap_sync_source(next_run) WHERE next_run IS NOT NULL;

CREATE TABLE ldap_sync_run (
    organization_id varchar(64) NOT NULL,
    connection_id varchar(64) NOT NULL,
    id varchar(64) NOT NULL,
    generation bigint NOT NULL,
    version bigint NOT NULL,
    status varchar(32) NOT NULL,
    trigger_kind varchar(16) NOT NULL,
    actor varchar(128) NOT NULL,
    scheduled_at timestamptz,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    scope_summary text NOT NULL,
    fingerprint varchar(64),
    people_count integer,
    group_count integer,
    snapshot_hash varchar(64),
    local_version text,
    diagnostic varchar(64),
    auto_suspended integer NOT NULL DEFAULT 0,
    auto_applied_at timestamptz,
    applied_at timestamptz,
    skipped_nested integer NOT NULL DEFAULT 0,
    excluded integer NOT NULL DEFAULT 0,
    changes jsonb NOT NULL DEFAULT '[]',
    total_changes integer NOT NULL DEFAULT 0,
    selected jsonb NOT NULL DEFAULT '[]',
    PRIMARY KEY (organization_id,connection_id,id),
    UNIQUE (organization_id,connection_id,generation),
    FOREIGN KEY (organization_id,connection_id) REFERENCES ldap_sync_source(organization_id,connection_id)
);
CREATE INDEX idx_ldap_sync_expiry ON ldap_sync_run(expires_at) WHERE changes <> '[]'::jsonb;
