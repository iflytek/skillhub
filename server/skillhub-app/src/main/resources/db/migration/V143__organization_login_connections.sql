-- Organization login connections: one revision carries exactly one protocol
-- configuration (OIDC stays in typed_config, LDAP/CAS/SAML/Feishu in their own
-- JSONB column). SAML and Feishu revisions must reference an encrypted secret;
-- LDAP and CAS store their credential outside the revision.
ALTER TABLE login_connection_revision
    ALTER COLUMN typed_config DROP NOT NULL,
    ADD COLUMN ldap_config JSONB,
    ADD COLUMN cas_config JSONB,
    ADD COLUMN saml_config JSONB,
    ADD COLUMN feishu_config JSONB,
    ADD CONSTRAINT ck_login_connection_revision_protocol_config CHECK (
        num_nonnulls(typed_config, ldap_config, cas_config, saml_config, feishu_config) = 1
        AND (ldap_config IS NULL OR jsonb_typeof(ldap_config) = 'object')
        AND (cas_config IS NULL OR (jsonb_typeof(cas_config) = 'object' AND secret_binding_version IS NULL))
        AND (saml_config IS NULL OR (jsonb_typeof(saml_config) = 'object' AND secret_binding_version IS NOT NULL))
        AND (feishu_config IS NULL OR jsonb_typeof(feishu_config) = 'object')
    );

ALTER TABLE login_connection
    ADD COLUMN cas_revoked_at TIMESTAMPTZ,
    ADD COLUMN saml_revoked_at TIMESTAMPTZ;

ALTER TABLE identity_operation
    ADD COLUMN masked_subject_preview VARCHAR(64);

-- Revocation is keyed by certificate fingerprint and records the SHA-256 of the
-- DER SubjectPublicKeyInfo, so re-issuing a certificate with the same key stays
-- revoked. A certificate that cannot be parsed keeps a NULL key pin and leaves
-- the connection quarantined.
CREATE TABLE saml_certificate_revocation (
    organization_id VARCHAR(64) NOT NULL,
    connection_id VARCHAR(64) NOT NULL,
    fingerprint VARCHAR(128) NOT NULL,
    public_key_sha256 VARCHAR(64),
    revoked_at TIMESTAMPTZ NOT NULL,
    revoked_by VARCHAR(128) NOT NULL REFERENCES user_account(id),
    PRIMARY KEY (connection_id, fingerprint),
    FOREIGN KEY (organization_id, connection_id) REFERENCES login_connection(organization_id, id),
    CONSTRAINT ck_saml_revoked_signing_key CHECK (public_key_sha256 ~ '^[0-9A-F]{64}$')
);

-- Certificate coordinates declared by each revision: SP signing certificate and
-- the pinned IdP signing certificates. Used to resolve DER for revocation checks.
CREATE VIEW saml_revision_signing_certificate AS
    SELECT c.organization_id, r.connection_id, cert.der,
           CASE WHEN length(cert.der) BETWEEN 4 AND 262144 AND length(cert.der) % 4 = 0
                     AND cert.der ~ '^[A-Za-z0-9+/]+={0,2}$'
                THEN upper(encode(sha256(decode(cert.der, 'base64')), 'hex')) END AS fingerprint
    FROM login_connection_revision r
    JOIN login_connection c ON c.id = r.connection_id
    CROSS JOIN LATERAL jsonb_array_elements_text(
        jsonb_build_array(r.saml_config->>'spCertificate') || CASE
            WHEN jsonb_typeof(r.saml_config->'idpCertificates') = 'array' THEN r.saml_config->'idpCertificates'
            ELSE '[]'::jsonb END
    ) AS cert(der)
    WHERE r.saml_config IS NOT NULL AND cert.der IS NOT NULL;
