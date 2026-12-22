CREATE TABLE organization_login_policy (
    organization_id VARCHAR(64) PRIMARY KEY REFERENCES organization(id) ON DELETE CASCADE,
    state VARCHAR(32) NOT NULL,
    suspended_reason VARCHAR(500),
    suspended_at TIMESTAMPTZ,
    updated_by VARCHAR(128) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_organization_login_policy_state CHECK (
        state IN ('OPTIONAL', 'REQUIRED', 'SUSPENDED', 'EMERGENCY_SUSPENDED')
    ),
    CONSTRAINT ck_organization_login_policy_version CHECK (version >= 0)
);
