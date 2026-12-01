-- Delivery 2a: user vs namespace ownership, at most one maintainer, and the ownership revision.
--
-- Existing rows stay user-owned with their current owner: no Skill is converted, renamed,
-- recreated or renumbered, and no version or file association changes.

ALTER TABLE skill
    ALTER COLUMN owner_id DROP NOT NULL;

ALTER TABLE skill
    ADD COLUMN ownership_type VARCHAR(20) NOT NULL DEFAULT 'USER',
    ADD COLUMN maintainer_id VARCHAR(128),
    ADD COLUMN ownership_revision INTEGER NOT NULL DEFAULT 0;

-- REQ-OM-01/REQ-OM-02: a user-owned Skill has an owner and no maintainer; a namespace-owned
-- Skill has no owner user. The maintainer is nullable, so a namespace-owned Skill may have none.
ALTER TABLE skill
    ADD CONSTRAINT skill_ownership_shape CHECK (
        (ownership_type = 'USER' AND owner_id IS NOT NULL AND maintainer_id IS NULL)
        OR (ownership_type = 'NAMESPACE' AND owner_id IS NULL)
    );

CREATE INDEX idx_skill_maintainer_id ON skill (maintainer_id) WHERE maintainer_id IS NOT NULL;
