-- Delivery 3: convert a departed member's Skills after the removal commits.
--
-- The removal transaction writes one event row and one item row per affected responsibility with
-- a set-based insert, so removal stays bounded and never waits for the conversion itself
-- (REQ-DEP-02, REQ-DEP-08). A worker then processes items in batches, and every item records the
-- ownership_revision it was registered against so a later change makes it SKIPPED_CHANGED.

CREATE TABLE skill_ownership_conversion (
    id BIGSERIAL PRIMARY KEY,
    namespace_id BIGINT NOT NULL REFERENCES namespace(id),
    removed_user_id VARCHAR(128) NOT NULL,
    operator_id VARCHAR(128) NOT NULL,
    reason VARCHAR(40) NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_skill_ownership_conversion_namespace
    ON skill_ownership_conversion (namespace_id, status);

CREATE INDEX idx_skill_ownership_conversion_user
    ON skill_ownership_conversion (removed_user_id);

CREATE TABLE skill_ownership_conversion_item (
    id BIGSERIAL PRIMARY KEY,
    conversion_id BIGINT NOT NULL REFERENCES skill_ownership_conversion(id) ON DELETE CASCADE,
    skill_id BIGINT NOT NULL REFERENCES skill(id) ON DELETE CASCADE,
    namespace_id BIGINT NOT NULL,
    responsibility VARCHAR(20) NOT NULL,
    ownership_revision INTEGER NOT NULL,
    status VARCHAR(20) NOT NULL,
    failure_reason TEXT,
    processed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- One item per responsibility of one Skill within one removal event.
CREATE UNIQUE INDEX uk_skill_ownership_conversion_item
    ON skill_ownership_conversion_item (conversion_id, skill_id, responsibility);

CREATE INDEX idx_skill_ownership_conversion_item_pending
    ON skill_ownership_conversion_item (status, id);

CREATE INDEX idx_skill_ownership_conversion_item_skill
    ON skill_ownership_conversion_item (skill_id, status);
