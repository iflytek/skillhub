CREATE INDEX idx_identity_session_connection_history
    ON identity_session_origin (organization_id, login_connection_id, authenticated_at DESC);
