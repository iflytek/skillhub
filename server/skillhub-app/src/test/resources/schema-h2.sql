-- Hibernate creates JPA-backed tables in lightweight H2 tests. The entitlement
-- projection uses JDBC, so create its tables explicitly.
CREATE TABLE IF NOT EXISTS ldap_sync_effective_person (
    organization_id VARCHAR(64) NOT NULL,
    connection_id VARCHAR(64) NOT NULL,
    membership_id VARCHAR(64) NOT NULL,
    managed BOOLEAN NOT NULL,
    user_id VARCHAR(128),
    PRIMARY KEY (organization_id, connection_id, membership_id)
);

CREATE TABLE IF NOT EXISTS organization_namespace_entitlement_mapping (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    external_group_id VARCHAR(256) NOT NULL,
    namespace_id BIGINT NOT NULL,
    namespace_role VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_entitlement_mapping_tenant
        UNIQUE (organization_id, id),
    CONSTRAINT uk_entitlement_mapping_source
        UNIQUE (organization_id, id, directory_connection_id, external_group_id, namespace_id),
    UNIQUE (organization_id, directory_connection_id, external_group_id, namespace_id),
    CHECK (status IN ('ACTIVE', 'SUSPENDED', 'ARCHIVED')),
    CHECK (namespace_role IN ('OWNER', 'ADMIN', 'MEMBER'))
);

CREATE TABLE IF NOT EXISTS organization_namespace_entitlement_grant (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL,
    mapping_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    external_group_id VARCHAR(256) NOT NULL,
    namespace_id BIGINT NOT NULL,
    user_id VARCHAR(128) NOT NULL,
    namespace_role VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (mapping_id, user_id),
    CHECK (status IN ('ACTIVE', 'REVOKED')),
    CHECK (namespace_role IN ('OWNER', 'ADMIN', 'MEMBER')),
    CONSTRAINT fk_entitlement_grant_mapping
        FOREIGN KEY (organization_id, mapping_id, directory_connection_id,
                     external_group_id, namespace_id)
        REFERENCES organization_namespace_entitlement_mapping
            (organization_id, id, directory_connection_id, external_group_id, namespace_id)
);

CREATE INDEX IF NOT EXISTS idx_entitlement_grant_h2_user
    ON organization_namespace_entitlement_grant (user_id, namespace_id);

CREATE TABLE IF NOT EXISTS organization_namespace_entitlement_run (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL,
    mapping_id VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    mapping_revision BIGINT NOT NULL,
    source_revision VARCHAR(256) NOT NULL,
    namespace_revision BIGINT NOT NULL,
    changes JSON NOT NULL,
    result JSON,
    error_code VARCHAR(64),
    expires_at TIMESTAMP WITH TIME ZONE,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    applied_at TIMESTAMP WITH TIME ZONE,
    CHECK (status IN ('PREVIEWED', 'APPLIED', 'NO_CHANGES', 'CONFLICT')),
    CONSTRAINT fk_entitlement_run_mapping
        FOREIGN KEY (organization_id, mapping_id)
        REFERENCES organization_namespace_entitlement_mapping (organization_id, id)
);

CREATE INDEX IF NOT EXISTS idx_entitlement_grant_h2_namespace
    ON organization_namespace_entitlement_grant (namespace_id);

CREATE INDEX IF NOT EXISTS idx_entitlement_run_h2_history
    ON organization_namespace_entitlement_run (organization_id, mapping_id, created_at, id);

CREATE TABLE IF NOT EXISTS organization_namespace_entitlement_approval (
    mapping_id VARCHAR(64) NOT NULL,
    membership_id VARCHAR(64) NOT NULL,
    organization_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    external_group_id VARCHAR(256) NOT NULL,
    group_id VARCHAR(64) NOT NULL,
    namespace_id BIGINT NOT NULL,
    namespace_role VARCHAR(32) NOT NULL,
    mapping_revision BIGINT NOT NULL,
    membership_authority_version BIGINT NOT NULL,
    connection_authority_version BIGINT NOT NULL,
    run_id VARCHAR(64) NOT NULL REFERENCES organization_namespace_entitlement_run(id),
    approved_by VARCHAR(128) NOT NULL,
    PRIMARY KEY (mapping_id, membership_id),
    FOREIGN KEY (organization_id, mapping_id, directory_connection_id, external_group_id, namespace_id)
        REFERENCES organization_namespace_entitlement_mapping
            (organization_id, id, directory_connection_id, external_group_id, namespace_id)
);

-- The disabled H2 test profile reads the same effective-grant shape as PostgreSQL.
-- Enrollment mutations and identity lifecycle behavior are covered on PostgreSQL.
CREATE TABLE IF NOT EXISTS namespace_enrollment_effective_grant (
    id BIGINT PRIMARY KEY,
    policy_id BIGINT NOT NULL,
    namespace_id BIGINT NOT NULL,
    user_id VARCHAR(128) NOT NULL,
    namespace_role VARCHAR(32) NOT NULL CHECK (namespace_role = 'MEMBER')
);
