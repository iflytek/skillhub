-- Account merge refreshes both accounts under FOR NO KEY UPDATE. FK checks alone take
-- KEY SHARE, which does not conflict with that lock. Serialize creation/reassignment of
-- an association, including attaching a previously unclaimed directory member. Leave
-- routine status and profile changes alone: even retained inactive rows block a merge.
CREATE FUNCTION guard_merge_account_link() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    merged BOOLEAN;
BEGIN
    IF NEW.user_id IS NULL THEN
        RETURN NEW;
    END IF;
    IF TG_OP = 'UPDATE' AND NEW.user_id IS NOT DISTINCT FROM OLD.user_id THEN
        IF TG_TABLE_NAME NOT IN ('external_identity', 'namespace_enrollment_grant') THEN
            RETURN NEW;
        END IF;
        IF NEW.organization_id IS NOT DISTINCT FROM OLD.organization_id THEN
            RETURN NEW;
        END IF;
    END IF;
    SELECT status = 'MERGED' OR merged_to_user_id IS NOT NULL INTO merged
      FROM user_account WHERE id = NEW.user_id FOR SHARE;
    IF merged THEN
        RAISE EXCEPTION 'Cannot link a merged account' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER guard_merge_membership BEFORE INSERT OR UPDATE OF user_id ON organization_membership
    FOR EACH ROW EXECUTE FUNCTION guard_merge_account_link();
CREATE TRIGGER guard_merge_role BEFORE INSERT OR UPDATE OF user_id ON organization_role_binding
    FOR EACH ROW EXECUTE FUNCTION guard_merge_account_link();
CREATE TRIGGER guard_merge_identity BEFORE INSERT OR UPDATE OF user_id, organization_id ON external_identity
    FOR EACH ROW EXECUTE FUNCTION guard_merge_account_link();
CREATE TRIGGER guard_merge_entitlement BEFORE INSERT OR UPDATE OF user_id ON organization_namespace_entitlement_grant
    FOR EACH ROW EXECUTE FUNCTION guard_merge_account_link();
CREATE TRIGGER guard_merge_enrollment BEFORE INSERT OR UPDATE OF user_id, organization_id ON namespace_enrollment_grant
    FOR EACH ROW WHEN (NEW.organization_id IS NOT NULL) EXECUTE FUNCTION guard_merge_account_link();

-- Existing tenant-first and active-only indexes omit the cross-tenant history lookup.
CREATE INDEX idx_merge_organization_member ON organization_membership (user_id) WHERE user_id IS NOT NULL;
CREATE INDEX idx_merge_organization_role ON organization_role_binding (user_id);
CREATE INDEX idx_merge_entitlement ON organization_namespace_entitlement_grant (user_id);
CREATE INDEX idx_merge_enrollment ON namespace_enrollment_grant (user_id) WHERE organization_id IS NOT NULL;
CREATE INDEX idx_merge_secondary_open ON account_merge_request (secondary_user_id, token_expires_at)
    WHERE status IN ('PENDING', 'VERIFIED');

CREATE TRIGGER guard_merge_public_binding BEFORE INSERT OR UPDATE OF user_id ON identity_binding
    FOR EACH ROW EXECUTE FUNCTION guard_merge_account_link();
CREATE TRIGGER guard_merge_credential BEFORE INSERT OR UPDATE OF user_id ON local_credential
    FOR EACH ROW EXECUTE FUNCTION guard_merge_account_link();
