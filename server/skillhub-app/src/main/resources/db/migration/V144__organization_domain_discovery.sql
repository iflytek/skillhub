-- Legacy pending challenges have no expiry and must be explicitly reissued.
-- Existing verified ownership and its verification timestamp are preserved.
ALTER TABLE organization_domain
    ADD COLUMN challenge_expires_at TIMESTAMPTZ,
    ADD COLUMN discovery_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_organization_domain_discovery_verified
        CHECK (NOT discovery_enabled OR status = 'VERIFIED');
