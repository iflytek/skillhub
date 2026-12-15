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

ALTER TABLE github_source_skill_binding
    DROP CONSTRAINT github_source_skill_binding_skill_id_fkey,
    ADD CONSTRAINT github_source_skill_binding_skill_id_fkey
        FOREIGN KEY (skill_id) REFERENCES skill(id) ON DELETE CASCADE;
