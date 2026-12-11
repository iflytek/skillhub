-- Organization-scoped Feishu login stores only non-secret configuration here.
-- The app secret stays in the existing login connection secret envelope.
ALTER TABLE login_connection_revision
    ADD COLUMN feishu_config JSONB,
    DROP CONSTRAINT ck_login_connection_revision_protocol_config,
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        num_nonnulls(typed_config, ldap_config, cas_config, saml_config, feishu_config) = 1
        AND (ldap_config IS NULL OR jsonb_typeof(ldap_config) = 'object')
        AND (cas_config IS NULL OR (jsonb_typeof(cas_config) = 'object' AND secret_binding_version IS NULL))
        AND (saml_config IS NULL OR (jsonb_typeof(saml_config) = 'object' AND secret_binding_version IS NOT NULL))
        AND (feishu_config IS NULL OR (jsonb_typeof(feishu_config) = 'object' AND secret_binding_version IS NOT NULL))
    );
