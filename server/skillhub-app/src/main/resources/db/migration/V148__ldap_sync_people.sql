-- A managed subject owns the DIRECTORY profile. A reference only proves eligibility for group edges.
-- Store contact mail separately: it is never a verified membership address for account correlation.
CREATE TABLE ldap_sync_person (
    organization_id varchar(64) NOT NULL,
    connection_id varchar(64) NOT NULL,
    subject varchar(256) NOT NULL,
    membership_id varchar(64) NOT NULL,
    login_name varchar(256) NOT NULL,
    contact_email varchar(256),
    managed boolean NOT NULL,
    source_suspended boolean NOT NULL DEFAULT false,
    reference_version uuid DEFAULT gen_random_uuid() NOT NULL,
    login_connection_id varchar(64),
    binding_id varchar(64),
    binding_lifecycle bigint,
    PRIMARY KEY (organization_id, connection_id, subject),
    UNIQUE (organization_id, connection_id, membership_id),
    FOREIGN KEY (organization_id, connection_id) REFERENCES ldap_sync_source(organization_id, connection_id),
    FOREIGN KEY (organization_id, membership_id) REFERENCES organization_membership(organization_id, id),
    FOREIGN KEY (organization_id, binding_id) REFERENCES external_identity(organization_id, id) ON DELETE CASCADE,
    CHECK ((managed AND num_nonnulls(login_connection_id, binding_id, binding_lifecycle) = 0)
        OR (NOT managed AND NOT source_suspended AND num_nonnulls(login_connection_id, binding_id, binding_lifecycle) = 3))
);
CREATE INDEX idx_ldap_sync_member ON ldap_sync_person(organization_id, membership_id);
CREATE INDEX idx_ldap_sync_binding ON ldap_sync_person(binding_id) WHERE binding_id IS NOT NULL;

-- Grant reads must not depend on the current group edge: ordinary group moves require P3 review.
-- V142's lifecycle changes on loss of identity evidence, unlike version which changes at each login.
CREATE VIEW ldap_sync_effective_person AS
SELECT p.organization_id, p.connection_id, p.membership_id, p.managed, m.user_id
  FROM ldap_sync_person p
  JOIN organization_membership m ON m.organization_id = p.organization_id AND m.id = p.membership_id
  JOIN ldap_sync_source s ON s.organization_id = p.organization_id AND s.connection_id = p.connection_id
  LEFT JOIN external_identity e ON e.organization_id = p.organization_id AND e.id = p.binding_id
 WHERE (p.managed AND p.source_suspended = false AND m.source_type = 'DIRECTORY'
        AND m.source_id = p.connection_id || ':' || p.subject AND m.status IN ('ACTIVE','PROVISIONED'))
    OR (NOT p.managed AND m.status = 'ACTIVE' AND m.user_id = e.user_id AND e.status = 'ACTIVE'
        AND e.namespace_enrollment_lifecycle = p.binding_lifecycle AND e.connection_id = p.login_connection_id
        AND s.login_connection_id = p.login_connection_id AND e.issuer = 'urn:skillhub:ldap:' || s.authority
        AND e.subject_type = s.subject_type AND e.subject_value = p.subject);

-- A terminal change must close grants even if the membership is later restored or the user rebinds.
CREATE FUNCTION ldap_sync_revoke_access(org varchar, source varchar, member_id varchar, account_id varchar,
                                        reason text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM organization_namespace_entitlement_approval
     WHERE organization_id = org AND directory_connection_id = source AND membership_id = member_id;
    WITH revoked AS (
        UPDATE organization_namespace_entitlement_grant
           SET status = 'REVOKED', revision = revision + 1, updated_at = clock_timestamp()
         WHERE organization_id = org AND directory_connection_id = source AND user_id = account_id AND status = 'ACTIVE'
         RETURNING id, mapping_id, namespace_id, updated_at
    )
    INSERT INTO audit_log(action, target_type, target_ref, organization_id, result, detail_json, created_at)
    SELECT 'NAMESPACE_ENTITLEMENT_REVOKED', 'ORGANIZATION_MEMBERSHIP', member_id, org, 'SUCCESS',
           jsonb_build_object('mappingId', mapping_id, 'namespaceId', namespace_id, 'reason', reason,
                              'userId', account_id), updated_at
      FROM revoked;
END;
$$;

CREATE FUNCTION ldap_sync_detach_person() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM ldap_sync_revoke_access(OLD.organization_id, OLD.connection_id, OLD.membership_id,
            (SELECT user_id FROM organization_membership WHERE id = OLD.membership_id), 'LDAP_REFERENCE_REMOVED');
    WITH removed AS (
        DELETE FROM directory_group_member WHERE organization_id = OLD.organization_id
            AND directory_connection_id = OLD.connection_id AND membership_id = OLD.membership_id RETURNING group_id
    )
    UPDATE directory_group SET revision = revision + 1, updated_at = statement_timestamp()
     WHERE id IN (SELECT group_id FROM removed);
    RETURN OLD;
END;
$$;
CREATE TRIGGER ldap_sync_detach_person AFTER DELETE ON ldap_sync_person
    FOR EACH ROW EXECUTE FUNCTION ldap_sync_detach_person();

CREATE FUNCTION ldap_sync_unbind() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM ldap_sync_person WHERE binding_id = OLD.id;
    RETURN NEW;
END;
$$;
CREATE TRIGGER ldap_sync_unbind AFTER UPDATE ON external_identity FOR EACH ROW
    WHEN (OLD.status IS DISTINCT FROM NEW.status OR OLD.namespace_enrollment_lifecycle <> NEW.namespace_enrollment_lifecycle)
    EXECUTE FUNCTION ldap_sync_unbind();

CREATE FUNCTION ldap_sync_unpair() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM ldap_sync_person WHERE organization_id = OLD.organization_id AND connection_id = OLD.connection_id
        AND NOT managed;
    RETURN NEW;
END;
$$;
CREATE TRIGGER ldap_sync_unpair AFTER UPDATE ON ldap_sync_source FOR EACH ROW
    WHEN ((OLD.login_connection_id, OLD.authority, OLD.subject_type) IS DISTINCT FROM
          (NEW.login_connection_id, NEW.authority, NEW.subject_type))
    EXECUTE FUNCTION ldap_sync_unpair();

-- Covers the manual and SCIM member paths too. Losing a reference never modifies the original owner.
CREATE FUNCTION ldap_sync_member_transition() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    source varchar;
BEGIN
    IF OLD.user_id IS NOT NULL AND OLD.user_id IS DISTINCT FROM NEW.user_id THEN
        PERFORM ldap_sync_revoke_access(OLD.organization_id, p.connection_id, OLD.id, OLD.user_id, 'LDAP_REFERENCE_REMOVED')
          FROM ldap_sync_person p WHERE organization_id = OLD.organization_id AND membership_id = OLD.id AND NOT managed;
    END IF;
    IF NEW.status <> 'ACTIVE' OR NEW.user_id IS DISTINCT FROM OLD.user_id THEN
        DELETE FROM ldap_sync_person WHERE organization_id = OLD.organization_id AND membership_id = OLD.id AND NOT managed;
    END IF;
    SELECT connection_id INTO source FROM ldap_sync_person
     WHERE organization_id = OLD.organization_id AND membership_id = OLD.id AND managed;
    IF source IS NULL THEN RETURN NEW; END IF;
    IF NEW.status IN ('SUSPENDED','DEPROVISIONED') OR (OLD.user_id IS NOT NULL AND NEW.user_id IS DISTINCT FROM OLD.user_id)
       OR (OLD.source_type, OLD.source_id) IS DISTINCT FROM (NEW.source_type, NEW.source_id) THEN
        PERFORM ldap_sync_revoke_access(OLD.organization_id, source, OLD.id, OLD.user_id, 'LDAP_MEMBERSHIP_INACTIVE');
        UPDATE preprovisioned_login_subject
           SET status = 'REVOKED', revoked_at = statement_timestamp(), updated_at = statement_timestamp(), version = version + 1
         WHERE organization_id = OLD.organization_id AND membership_id = OLD.id AND first_login_only AND status = 'ACTIVE';
    END IF;
    IF OLD.status = 'SUSPENDED' THEN
        UPDATE ldap_sync_person SET source_suspended = false
         WHERE organization_id = OLD.organization_id AND membership_id = OLD.id AND managed AND source_suspended;
    END IF;
    UPDATE directory_group SET revision = revision + 1, updated_at = statement_timestamp()
     WHERE id IN (SELECT group_id FROM directory_group_member WHERE organization_id = OLD.organization_id
                        AND directory_connection_id = source AND membership_id = OLD.id);
    RETURN NEW;
END;
$$;
CREATE TRIGGER ldap_sync_member_transition AFTER UPDATE ON organization_membership FOR EACH ROW
    WHEN ((OLD.status, OLD.user_id, OLD.source_type, OLD.source_id) IS DISTINCT FROM
          (NEW.status, NEW.user_id, NEW.source_type, NEW.source_id))
    EXECUTE FUNCTION ldap_sync_member_transition();
