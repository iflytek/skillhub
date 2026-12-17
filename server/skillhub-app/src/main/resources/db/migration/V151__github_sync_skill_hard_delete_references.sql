-- A GitHub-synced Skill must remain hard-deletable like any other Skill.
-- Ingestion rows are sync history: keep them and clear the published pointers.
-- The path binding only exists to map a GitHub path onto a live Skill, so it goes with the Skill.
ALTER TABLE github_sync_package_ingestion
    DROP CONSTRAINT github_sync_package_ingestion_published_skill_id_fkey,
    DROP CONSTRAINT github_sync_package_ingestion_published_version_id_fkey,
    ADD CONSTRAINT github_sync_package_ingestion_published_skill_id_fkey
        FOREIGN KEY (published_skill_id) REFERENCES skill(id) ON DELETE SET NULL,
    ADD CONSTRAINT github_sync_package_ingestion_published_version_id_fkey
        FOREIGN KEY (published_version_id) REFERENCES skill_version(id) ON DELETE SET NULL;

-- Settle on the FK update itself, under the ingestion row lock. If approval
-- won, retain its terminal history. Otherwise the review listener's guarded
-- READY_FOR_REVIEW update can no longer succeed after deletion.
CREATE FUNCTION settle_deleted_github_sync_review() RETURNS trigger AS $$
BEGIN
    NEW.status := 'SUPERSEDED';
    NEW.updated_at := CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER settle_deleted_github_sync_review
    BEFORE UPDATE OF published_skill_id ON github_sync_package_ingestion
    FOR EACH ROW WHEN (OLD.published_skill_id IS NOT NULL AND NEW.published_skill_id IS NULL
                       AND NEW.status = 'READY_FOR_REVIEW')
    EXECUTE FUNCTION settle_deleted_github_sync_review();

ALTER TABLE github_source_skill_binding
    DROP CONSTRAINT github_source_skill_binding_skill_id_fkey,
    ADD CONSTRAINT github_source_skill_binding_skill_id_fkey
        FOREIGN KEY (skill_id) REFERENCES skill(id) ON DELETE CASCADE;
