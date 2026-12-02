-- Delivery 2b: transfer a Skill's responsibility to another member.
--
-- A request records the ownership it was created against. Completion compares that snapshot with
-- the Skill's current ownership_revision, so stale or competing decisions cannot apply.

CREATE TABLE skill_handover_request (
    id BIGSERIAL PRIMARY KEY,
    skill_id BIGINT NOT NULL REFERENCES skill(id) ON DELETE CASCADE,
    namespace_id BIGINT NOT NULL REFERENCES namespace(id),
    kind VARCHAR(20) NOT NULL,
    from_ownership_type VARCHAR(20) NOT NULL,
    from_owner_id VARCHAR(128),
    from_maintainer_id VARCHAR(128),
    from_ownership_revision INTEGER NOT NULL,
    to_user_id VARCHAR(128) NOT NULL,
    initiated_by VARCHAR(128) NOT NULL,
    reason TEXT,
    status VARCHAR(20) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    decided_by VARCHAR(128),
    decided_at TIMESTAMPTZ,
    decision_note TEXT,
    version INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- REQ-HO-03: at most one PENDING request per Skill.
CREATE UNIQUE INDEX uk_skill_handover_pending
    ON skill_handover_request (skill_id) WHERE status = 'PENDING';

CREATE INDEX idx_skill_handover_recipient
    ON skill_handover_request (to_user_id, status);

CREATE INDEX idx_skill_handover_namespace
    ON skill_handover_request (namespace_id, status);

CREATE INDEX idx_skill_handover_due
    ON skill_handover_request (expires_at) WHERE status = 'PENDING';
