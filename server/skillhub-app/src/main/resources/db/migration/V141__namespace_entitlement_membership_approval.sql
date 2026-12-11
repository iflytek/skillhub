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
-- Keep the V141 checks used by both old and new application instances. Advance only
-- an approval that matched the source immediately before a known non-lifecycle write.
-- Never backfill an older snapshot: its intervening transitions cannot be reconstructed.
CREATE FUNCTION carry_first_login_approval_across_profile_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    WITH matched AS MATERIALIZED (
        SELECT mapping_id, membership_id FROM organization_namespace_entitlement_approval
         WHERE organization_id = NEW.organization_id AND membership_id = NEW.id
           AND membership_authority_version = OLD.authority_version
         ORDER BY mapping_id, membership_id FOR UPDATE
    )
    UPDATE organization_namespace_entitlement_approval a
       SET membership_authority_version = NEW.authority_version
      FROM matched m WHERE (a.mapping_id, a.membership_id) = (m.mapping_id, m.membership_id);
    RETURN NEW;
END;
$$;

CREATE TRIGGER carry_first_login_approval_across_profile_update
AFTER UPDATE ON organization_membership FOR EACH ROW
WHEN (OLD.status = 'PROVISIONED' AND NEW.status = 'PROVISIONED'
      AND OLD.user_id IS NULL AND NEW.user_id IS NULL
      AND OLD.source_type = 'DIRECTORY' AND NEW.source_type = 'DIRECTORY'
      AND OLD.id = NEW.id AND OLD.organization_id = NEW.organization_id AND OLD.source_id = NEW.source_id
      -- A suspend/resume folded into one ORM flush advances the version more than once.
      AND NEW.authority_version = OLD.authority_version + 1
      AND (NEW.source_user_name, NEW.display_name, NEW.primary_email, NEW.department, NEW.employee_number)
          IS DISTINCT FROM (OLD.source_user_name, OLD.display_name, OLD.primary_email, OLD.department, OLD.employee_number))
EXECUTE FUNCTION carry_first_login_approval_across_profile_update();

CREATE FUNCTION carry_first_login_approval_across_secret_rotation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    -- Rotation and independent member updates may touch the same approvals. Lock them in the same order.
    WITH matched AS MATERIALIZED (
        SELECT mapping_id, membership_id FROM organization_namespace_entitlement_approval
         WHERE organization_id = NEW.organization_id AND directory_connection_id = NEW.id
           AND connection_authority_version = OLD.authority_version
         ORDER BY mapping_id, membership_id FOR UPDATE
    )
    UPDATE organization_namespace_entitlement_approval a
       SET connection_authority_version = NEW.authority_version
      FROM matched m WHERE (a.mapping_id, a.membership_id) = (m.mapping_id, m.membership_id);
    RETURN NEW;
END;
$$;

CREATE TRIGGER carry_first_login_approval_across_secret_rotation
AFTER UPDATE ON directory_connection FOR EACH ROW
WHEN (OLD.status = 'ACTIVE' AND NEW.status = 'ACTIVE'
      AND OLD.protocol = 'SCIM_2_0' AND NEW.protocol = 'SCIM_2_0'
      AND OLD.id = NEW.id AND OLD.organization_id = NEW.organization_id
      AND NEW.authority_version = OLD.authority_version + 1
      AND NEW.secret_version = OLD.secret_version + 1 AND NEW.secret_hash <> OLD.secret_hash)
EXECUTE FUNCTION carry_first_login_approval_across_secret_rotation();
