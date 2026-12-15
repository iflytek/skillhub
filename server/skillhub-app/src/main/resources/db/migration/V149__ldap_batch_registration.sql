-- Previously issued single registrations have generation zero. Keep V63 coordinate uniqueness
-- and V139's one pending first login per membership across every registration path.
CREATE TABLE ldap_sync_batch (
    id varchar(64) PRIMARY KEY,
    organization_id varchar(64) NOT NULL,
    connection_id varchar(64) NOT NULL,
    login_connection_id varchar(64) NOT NULL,
    actor varchar(128) NOT NULL,
    fingerprint varchar(64) NOT NULL,
    results jsonb NOT NULL,
    expires_at timestamptz NOT NULL,
    applied_at timestamptz,
    FOREIGN KEY (organization_id, connection_id) REFERENCES ldap_sync_source(organization_id, connection_id),
    FOREIGN KEY (organization_id, login_connection_id) REFERENCES login_connection(organization_id, id),
    UNIQUE (organization_id, connection_id, login_connection_id, id)
);
CREATE INDEX idx_ldap_batch_pending ON ldap_sync_batch(expires_at) WHERE applied_at IS NULL;

ALTER TABLE preprovisioned_login_subject
    ADD COLUMN batch_id varchar(64),
    ADD COLUMN batch_source_id varchar(64),
    ADD COLUMN admission_generation bigint NOT NULL DEFAULT 0,
    ADD COLUMN source_suspended boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT fk_ldap_batch_grant FOREIGN KEY (organization_id, batch_source_id, login_connection_id, batch_id)
        REFERENCES ldap_sync_batch(organization_id, connection_id, login_connection_id, id),
    ADD CONSTRAINT ck_ldap_batch_grant CHECK (
        (admission_generation = 0 AND batch_source_id IS NULL AND batch_id IS NULL AND NOT source_suspended)
        OR (admission_generation > 0 AND batch_source_id IS NOT NULL AND batch_id IS NOT NULL
            AND first_login_only AND (NOT source_suspended OR status = 'REVOKED'))
    );
CREATE INDEX idx_ldap_batch_source ON preprovisioned_login_subject(organization_id, batch_source_id, membership_id)
    WHERE batch_source_id IS NOT NULL AND status <> 'CONSUMED';

-- Pair withdrawal is permanent for unconsumed admissions, even when the member was already
-- suspended. Pausing reads or scheduling on its own leaves approved login coordinates intact.
CREATE FUNCTION ldap_batch_withdraw() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    member varchar;
BEGIN
    IF TG_TABLE_NAME = 'ldap_sync_person' THEN member := OLD.membership_id; END IF;
    UPDATE preprovisioned_login_subject
       SET status = 'REVOKED', revoked_at = coalesce(revoked_at, statement_timestamp()),
           updated_at = statement_timestamp(), version = version + 1, source_suspended = false
     WHERE organization_id = OLD.organization_id AND batch_source_id = OLD.connection_id
       AND (member IS NULL OR membership_id = member) AND (status = 'ACTIVE' OR source_suspended);
    RETURN NULL;
END;
$$;
CREATE TRIGGER ldap_batch_unpair AFTER UPDATE ON ldap_sync_source FOR EACH ROW
    WHEN ((OLD.login_connection_id, OLD.authority, OLD.subject_type) IS DISTINCT FROM
          (NEW.login_connection_id, NEW.authority, NEW.subject_type))
    EXECUTE FUNCTION ldap_batch_withdraw();
CREATE TRIGGER ldap_batch_detach AFTER DELETE ON ldap_sync_person FOR EACH ROW
    WHEN (OLD.managed) EXECUTE FUNCTION ldap_batch_withdraw();
