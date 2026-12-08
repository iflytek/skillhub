ALTER TABLE login_connection
    ADD COLUMN cas_revoked_at TIMESTAMPTZ;

ALTER TABLE login_connection_revision
    ADD COLUMN cas_config JSONB,
    DROP CONSTRAINT ck_login_connection_revision_protocol_config,
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        (typed_config IS NOT NULL AND ldap_config IS NULL AND cas_config IS NULL)
        OR (typed_config IS NULL AND ldap_config IS NOT NULL AND cas_config IS NULL
            AND jsonb_typeof(ldap_config) = 'object')
        OR (typed_config IS NULL AND ldap_config IS NULL AND cas_config IS NOT NULL
            AND jsonb_typeof(cas_config) = 'object' AND secret_binding_version IS NULL)
    );
