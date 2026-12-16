ALTER TABLE login_connection_revision
    ADD COLUMN workplace_config JSONB,
    DROP CONSTRAINT ck_login_connection_revision_protocol_config,
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        num_nonnulls(typed_config, ldap_config, cas_config, saml_config, feishu_config,
                     dingtalk_config, workplace_config) = 1
    );

ALTER TABLE login_connection ADD COLUMN workplace_revoked_at TIMESTAMPTZ;
ALTER TABLE identity_session_origin ADD COLUMN workplace_connection_revoked_at TIMESTAMPTZ;

-- A recycled employee ID must never carry a departed member's binding into a later membership.
ALTER TABLE external_identity
    ADD COLUMN workplace_membership_id VARCHAR(64),
    ADD CONSTRAINT fk_external_identity_workplace_member
        FOREIGN KEY (organization_id, workplace_membership_id, user_id)
        REFERENCES organization_membership (organization_id, id, user_id) DEFERRABLE INITIALLY DEFERRED;
