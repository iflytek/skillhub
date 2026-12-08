-- Keep existing OIDC revisions readable by old binaries during the disabled rollout.
ALTER TABLE login_connection_revision
    ALTER COLUMN typed_config DROP NOT NULL,
    ADD COLUMN ldap_config JSONB,
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        (typed_config IS NOT NULL AND ldap_config IS NULL)
        OR (typed_config IS NULL AND ldap_config IS NOT NULL AND jsonb_typeof(ldap_config) = 'object')
    );
