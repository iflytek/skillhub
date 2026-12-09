-- Existing OIDC, LDAP and CAS configuration and credential versions stay in place.
ALTER TABLE login_connection ADD COLUMN saml_revoked_at TIMESTAMPTZ;
ALTER TABLE identity_session_origin ADD COLUMN saml_connection_revoked_at TIMESTAMPTZ;
ALTER TABLE identity_operation ADD COLUMN masked_subject_preview VARCHAR(64);

ALTER TABLE login_connection_revision
    ADD COLUMN saml_config JSONB,
    DROP CONSTRAINT ck_login_connection_revision_protocol_config,
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        num_nonnulls(typed_config, ldap_config, cas_config, saml_config) = 1
        AND (ldap_config IS NULL OR jsonb_typeof(ldap_config) = 'object')
        AND (cas_config IS NULL OR (jsonb_typeof(cas_config) = 'object' AND secret_binding_version IS NULL))
        AND (saml_config IS NULL OR (jsonb_typeof(saml_config) = 'object' AND secret_binding_version IS NOT NULL))
    );

-- Tombstones survive revision replacement and rollback. No certificate or private key is copied here.
CREATE TABLE saml_certificate_revocation (
    organization_id VARCHAR(64) NOT NULL,
    connection_id VARCHAR(64) NOT NULL,
    fingerprint VARCHAR(128) NOT NULL,
    revoked_at TIMESTAMPTZ NOT NULL,
    revoked_by VARCHAR(128) NOT NULL REFERENCES user_account(id),
    PRIMARY KEY (connection_id, fingerprint),
    FOREIGN KEY (organization_id, connection_id) REFERENCES login_connection(organization_id, id)
);
