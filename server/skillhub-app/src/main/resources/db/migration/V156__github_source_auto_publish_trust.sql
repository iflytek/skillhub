-- Per-binding trust that lets platform administrators auto-publish routine GitHub-sync
-- content updates after a SAFE scan, mirroring the team-only automatic publication grant.
-- Trust is off by default: new and existing sources keep auto_publish_trust_grant_id NULL.
ALTER TABLE github_source_binding
    ADD COLUMN auto_publish_trust_grant_id UUID,
    ADD COLUMN auto_publish_trusted_by VARCHAR(128),
    ADD COLUMN auto_publish_trusted_at TIMESTAMPTZ,
    ADD COLUMN auto_publish_trust_reason TEXT,
    ADD COLUMN auto_publish_trust_policy_json JSONB NOT NULL DEFAULT '{}'::jsonb;

ALTER TABLE github_source_binding
    ADD CONSTRAINT ck_github_source_trust_policy_json
        CHECK (jsonb_typeof(auto_publish_trust_policy_json) = 'object');

CREATE INDEX idx_github_source_binding_trust_grant
    ON github_source_binding(auto_publish_trust_grant_id)
    WHERE auto_publish_trust_grant_id IS NOT NULL;
