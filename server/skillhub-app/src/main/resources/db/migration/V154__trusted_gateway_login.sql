-- Public verification keys belong to one immutable gateway revision. No private key or shared secret is stored here.
ALTER TABLE login_connection_revision
    ADD COLUMN gateway_config JSONB,
    DROP CONSTRAINT ck_login_connection_revision_protocol_config,
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        num_nonnulls(typed_config, ldap_config, cas_config, saml_config, feishu_config,
                     dingtalk_config, workplace_config, gateway_config) = 1
    );

ALTER TABLE login_connection ADD COLUMN gateway_revoked_at TIMESTAMPTZ;
ALTER TABLE identity_session_origin ADD COLUMN gateway_connection_revoked_at TIMESTAMPTZ;
