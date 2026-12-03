-- V138: One explicit policy mapping between a source-owned directory group and a TEAM
-- Namespace. Directory facts never create these rows implicitly.
CREATE TABLE organization_namespace_entitlement_mapping (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL REFERENCES organization(id),
    directory_connection_id VARCHAR(64) NOT NULL,
    external_group_id VARCHAR(256) NOT NULL,
    namespace_id BIGINT NOT NULL REFERENCES namespace(id),
    namespace_role VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    created_by VARCHAR(128) NOT NULL,
    updated_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CHECK (status IN ('ACTIVE', 'SUSPENDED', 'ARCHIVED')),
    CHECK (namespace_role IN ('OWNER', 'ADMIN', 'MEMBER')),
    CONSTRAINT uk_namespace_entitlement_mapping_tenant
        UNIQUE (organization_id, id),
    CONSTRAINT uk_namespace_entitlement_mapping_source
        UNIQUE (organization_id, id, directory_connection_id, external_group_id, namespace_id),
    UNIQUE (organization_id, directory_connection_id, external_group_id, namespace_id),
    FOREIGN KEY (organization_id, directory_connection_id)
        REFERENCES directory_connection (organization_id, id)
);

CREATE INDEX idx_namespace_entitlement_mapping_namespace
    ON organization_namespace_entitlement_mapping (namespace_id)
    WHERE status = 'ACTIVE';

-- Source-owned projection. Manual namespace_member rows stay authoritative and
-- independent; effective access is the union of both sources.
CREATE TABLE organization_namespace_entitlement_grant (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL REFERENCES organization(id),
    mapping_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    external_group_id VARCHAR(256) NOT NULL,
    namespace_id BIGINT NOT NULL REFERENCES namespace(id),
    user_id VARCHAR(128) NOT NULL REFERENCES user_account(id),
    namespace_role VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CHECK (status IN ('ACTIVE', 'REVOKED')),
    CHECK (namespace_role IN ('OWNER', 'ADMIN', 'MEMBER')),
    UNIQUE (mapping_id, user_id),
    CONSTRAINT fk_namespace_entitlement_grant_mapping
        FOREIGN KEY (organization_id, mapping_id, directory_connection_id,
                     external_group_id, namespace_id)
        REFERENCES organization_namespace_entitlement_mapping
            (organization_id, id, directory_connection_id, external_group_id, namespace_id)
);

CREATE INDEX idx_namespace_entitlement_grant_user
    ON organization_namespace_entitlement_grant (user_id, namespace_id)
    WHERE status = 'ACTIVE';

CREATE INDEX idx_namespace_entitlement_grant_namespace
    ON organization_namespace_entitlement_grant (namespace_id)
    WHERE status = 'ACTIVE';

-- Immutable preview snapshot plus applied/no-change/conflict history.
CREATE TABLE organization_namespace_entitlement_run (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL REFERENCES organization(id),
    mapping_id VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    mapping_revision BIGINT NOT NULL,
    source_revision VARCHAR(256) NOT NULL,
    namespace_revision BIGINT NOT NULL,
    changes JSONB NOT NULL,
    result JSONB,
    error_code VARCHAR(64),
    expires_at TIMESTAMPTZ,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    applied_at TIMESTAMPTZ,
    CHECK (status IN ('PREVIEWED', 'APPLIED', 'NO_CHANGES', 'CONFLICT')),
    CONSTRAINT fk_namespace_entitlement_run_mapping
        FOREIGN KEY (organization_id, mapping_id)
        REFERENCES organization_namespace_entitlement_mapping (organization_id, id)
);

CREATE INDEX idx_namespace_entitlement_run_history
    ON organization_namespace_entitlement_run (organization_id, mapping_id, created_at DESC, id DESC);
