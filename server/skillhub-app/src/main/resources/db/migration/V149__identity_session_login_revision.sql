ALTER TABLE identity_session_origin
    ADD COLUMN login_connection_revision_id VARCHAR(64),
    ADD CONSTRAINT fk_identity_session_connection_revision
        FOREIGN KEY (login_connection_id, login_connection_revision_id)
        REFERENCES login_connection_revision(connection_id, id);

CREATE INDEX idx_identity_session_connection_revision_history
    ON identity_session_origin (organization_id, login_connection_id, login_connection_revision_id, authenticated_at DESC)
    WHERE login_connection_revision_id IS NOT NULL;
