-- Enterprise session provenance: recent-authentication lookups, the connection
-- and revision a session was created from, and per-protocol revocation snapshots.
-- The index supports connection-scoped history and blocks writes on this table
-- while it builds; schedule the upgrade for a low-traffic window on large installs.
CREATE INDEX idx_identity_session_connection_history
    ON identity_session_origin (organization_id, login_connection_id, authenticated_at DESC);

ALTER TABLE identity_session_origin
    ADD COLUMN cas_connection_revoked_at TIMESTAMPTZ,
    ADD COLUMN saml_connection_revoked_at TIMESTAMPTZ,
    ADD COLUMN login_connection_revision_id VARCHAR(64),
    ADD CONSTRAINT fk_identity_session_connection_revision
        FOREIGN KEY (login_connection_id, login_connection_revision_id)
        REFERENCES login_connection_revision(connection_id, id);

-- Sessions created before this migration have no revision; they stay counted at
-- connection level only.
CREATE INDEX idx_identity_session_connection_revision_history
    ON identity_session_origin (organization_id, login_connection_id, login_connection_revision_id, authenticated_at DESC)
    WHERE login_connection_revision_id IS NOT NULL;
