-- A first-login approval is evidence of apply, separate from an effective account grant.
CREATE TABLE organization_namespace_entitlement_approval (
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
            (organization_id, id, directory_connection_id, external_group_id, namespace_id),
    FOREIGN KEY (organization_id, directory_connection_id, group_id)
        REFERENCES directory_group (organization_id, directory_connection_id, id),
    -- Removing this specific source edge permanently cancels the approval, even on a later rejoin.
    FOREIGN KEY (group_id, membership_id) REFERENCES directory_group_member (group_id, membership_id)
        ON DELETE CASCADE
);

CREATE INDEX idx_namespace_entitlement_approval_member
    ON organization_namespace_entitlement_approval (organization_id, membership_id);
