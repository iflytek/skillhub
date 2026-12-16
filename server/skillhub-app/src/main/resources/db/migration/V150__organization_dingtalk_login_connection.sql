-- Organization DingTalk login connections: one immutable revision carries a
-- DingTalk appKey/endpoint configuration while the app secret stays in the
-- encrypted connection secret envelope. Existing revisions and bindings are
-- unchanged; the protocol remains disabled unless organization rollout enables it.
-- The database keeps only the structural invariant that one revision carries
-- exactly one protocol configuration. JSON object shape and secret-binding
-- rules are validated in the application layer.
ALTER TABLE login_connection_revision
    ADD COLUMN dingtalk_config JSONB;

ALTER TABLE login_connection_revision
    DROP CONSTRAINT ck_login_connection_revision_protocol_config;

ALTER TABLE login_connection_revision
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        num_nonnulls(typed_config, ldap_config, cas_config, saml_config, feishu_config, dingtalk_config) = 1
    );

ALTER TABLE login_connection
    ADD COLUMN dingtalk_revoked_at TIMESTAMPTZ;

ALTER TABLE identity_session_origin
    ADD COLUMN dingtalk_connection_revoked_at TIMESTAMPTZ;
