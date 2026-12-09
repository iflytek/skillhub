-- Loaded only by OrganizationDomainCompatibilityIntegrationTest, before V150 adds discovery.
INSERT INTO user_account (id, display_name) VALUES ('admin', 'Administrator');
INSERT INTO organization (id, slug, display_name, created_by) VALUES
    ('owner', 'owner', 'Owner', 'admin'), ('other', 'other', 'Other', 'admin');
INSERT INTO organization_membership (id, organization_id, user_id, status, source_type, primary_email) VALUES
    ('admin-member', 'owner', 'admin', 'ACTIVE', 'MANUAL', NULL),
    ('employee', 'owner', NULL, 'PROVISIONED', 'MANUAL', 'employee@corp');
INSERT INTO organization_role_binding (id, organization_id, user_id, role, created_by)
    VALUES ('identity-admin', 'owner', 'admin', 'IDENTITY_ADMIN', 'admin');
INSERT INTO organization_domain (id, organization_id, domain, status, verified_at) VALUES
    ('corp', 'owner', 'corp', 'VERIFIED', '2025-01-01T00:00:00Z'),
    ('numeric', 'owner', 'dept.123', 'VERIFIED', '2025-01-01T00:00:00Z'),
    ('contexto', 'owner', 'xn--ab-0ea.example', 'VERIFIED', '2025-01-01T00:00:00Z'),
    -- Allowed by the old database constraint, even though normalization removes the final dot.
    ('root-dot', 'owner', 'different-key.example.', 'VERIFIED', '2025-01-01T00:00:00Z'),
    ('released', 'owner', 'released-intranet', 'VERIFIED', '2025-01-01T00:00:00Z'),
    ('pending', 'owner', 'intranet', 'PENDING', NULL),
    ('disabled', 'owner', 'old-intranet', 'DISABLED', NULL);
INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
    VALUES ('owner-oidc', 'owner-oidc', 'ORGANIZATION', 'owner', 'Owner sign-in', 'oidc-standard'),
           ('other-oidc', 'other-oidc', 'ORGANIZATION', 'other', 'Other sign-in', 'oidc-standard');
INSERT INTO login_connection_revision (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities, typed_config)
    VALUES ('active', 'owner-oidc', 1, '1.0', 1, '[]', '{}');
UPDATE login_connection SET active_revision_id = 'active', status = 'ACTIVE' WHERE id = 'owner-oidc';
