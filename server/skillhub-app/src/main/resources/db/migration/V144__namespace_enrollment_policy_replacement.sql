-- Old policies, previews and grants keep their existing meaning and need no backfill.
ALTER TABLE namespace_enrollment_policy
    ADD CONSTRAINT uk_namespace_enrollment_policy_revision UNIQUE (id, revision);
ALTER TABLE namespace_enrollment_policy
    ADD COLUMN predecessor_policy_id BIGINT,
    ADD COLUMN predecessor_policy_revision BIGINT,
    ADD CONSTRAINT fk_namespace_enrollment_policy_predecessor
        FOREIGN KEY (predecessor_policy_id, predecessor_policy_revision)
        REFERENCES namespace_enrollment_policy (id, revision) MATCH FULL,
    ADD CONSTRAINT ck_namespace_enrollment_policy_predecessor
        CHECK (predecessor_policy_id IS NULL OR (scope = 'ORGANIZATION' AND predecessor_policy_id <> id));

ALTER TABLE namespace_enrollment_backfill_preview
    ADD COLUMN predecessor_policy_id BIGINT,
    ADD COLUMN predecessor_policy_revision BIGINT,
    ADD CONSTRAINT fk_namespace_enrollment_preview_predecessor
        FOREIGN KEY (predecessor_policy_id, predecessor_policy_revision)
        REFERENCES namespace_enrollment_policy (id, revision) MATCH FULL,
    ADD CONSTRAINT ck_namespace_enrollment_preview_predecessor
        CHECK ((selection = 'REPLACEMENT') = (predecessor_policy_id IS NOT NULL));

ALTER TABLE namespace_enrollment_grant
    ADD COLUMN predecessor_grant_id BIGINT REFERENCES namespace_enrollment_grant (id),
    ADD CONSTRAINT ck_namespace_enrollment_grant_predecessor
        CHECK (predecessor_grant_id IS NULL OR (origin = 'BACKFILL' AND run_id IS NOT NULL AND predecessor_grant_id <> id));
CREATE INDEX idx_namespace_enrollment_grant_policy_population
    ON namespace_enrollment_grant (policy_id, namespace_id, user_id, granted_at DESC, id DESC);

ALTER TABLE namespace_enrollment_backfill_item
    ADD COLUMN predecessor_grant_id BIGINT REFERENCES namespace_enrollment_grant (id),
    ADD COLUMN predecessor_grant_revision BIGINT,
    ADD COLUMN predecessor_grant_terminated_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_namespace_enrollment_item_predecessor
        CHECK ((predecessor_grant_id IS NULL) = (predecessor_grant_revision IS NULL)
            AND (predecessor_grant_id IS NOT NULL OR predecessor_grant_terminated_at IS NULL));

-- The existing archive transaction sets policy.updated_at and the final targets' removed_at
-- to the same value, while targets removed before that transition keep their earlier stamp.
CREATE VIEW namespace_enrollment_replacement_target AS
    SELECT s.id AS policy_id, s.revision AS policy_revision, s.organization_id,
           p.id AS predecessor_policy_id, p.revision AS predecessor_policy_revision, p.updated_at AS archive_at,
           st.namespace_id
      FROM namespace_enrollment_policy s
      JOIN namespace_enrollment_policy p
        ON p.id = s.predecessor_policy_id AND p.revision = s.predecessor_policy_revision
       AND p.scope = 'ORGANIZATION' AND p.organization_id = s.organization_id AND p.status = 'ARCHIVED'
      JOIN namespace_enrollment_target st ON st.policy_id = s.id AND st.claimed AND st.removed_at IS NULL
      JOIN namespace_enrollment_target pt ON pt.policy_id = p.id AND pt.namespace_id = st.namespace_id
       AND NOT pt.claimed AND pt.removed_at = p.updated_at
     WHERE s.scope = 'ORGANIZATION' AND s.status = 'ENABLED';

-- Start with the predecessor's ledger, including excluded rows whose accounts or identities
-- have changed. Every row in the enrollment ledger grants MEMBER, as in the effective-grant view.
CREATE VIEW namespace_enrollment_replacement_candidate AS
    SELECT t.policy_id, t.policy_revision, t.predecessor_policy_id, t.predecessor_policy_revision,
           g.id AS predecessor_grant_id, g.revision AS grant_revision, g.terminated_at,
           g.namespace_id, g.user_id, COALESCE(u.display_name, g.user_id) AS username,
           g.organization_member_id, g.membership_lifecycle, g.source_key, g.external_identity_id,
           g.external_identity_lifecycle,
           CASE WHEN u.system_account THEN 'ACCOUNT_RESERVED'
                WHEN u.merged_to_user_id IS NOT NULL THEN 'ACCOUNT_MERGED'
                WHEN u.id IS NULL OR u.status <> 'ACTIVE' THEN 'ACCOUNT_INACTIVE'
                WHEN n.id IS NULL OR n.status <> 'ACTIVE' OR n.type <> 'TEAM' THEN 'NAMESPACE_INELIGIBLE'
                -- A later archive cannot clear a personal withdrawal. A completed individual
                -- reapproval can clear only terminations preceding the new selected preview.
                WHEN individual.terminated_at IS NOT NULL AND NOT EXISTS (
                    SELECT 1 FROM namespace_enrollment_grant approved
                      JOIN namespace_enrollment_backfill_run r ON r.id = approved.run_id
                      JOIN namespace_enrollment_backfill_preview vp ON vp.id = r.preview_id
                      JOIN namespace_enrollment_backfill_item i ON i.preview_id = vp.id
                       AND i.namespace_id = approved.namespace_id AND i.user_id = approved.user_id
                     WHERE approved.namespace_id = g.namespace_id AND approved.user_id = g.user_id
                       AND approved.origin = 'BACKFILL' AND approved.granted_at > individual.terminated_at
                       AND approved.terminated_at IS NOT NULL AND approved.granted_at <= g.granted_at
                       AND vp.policy_id = approved.policy_id AND vp.revision = approved.revision
                       AND vp.actor_id = approved.actor_user_id AND vp.created_at > individual.terminated_at
                       AND vp.selection = 'SELECTED' AND i.reconsidered AND i.status = 'GRANTED'
                ) THEN 'PREVIOUSLY_REVOKED'
                WHEN g.termination_reason IS DISTINCT FROM 'POLICY_ARCHIVED' OR g.terminated_at < t.archive_at
                  OR g.granted_at > t.archive_at OR g.revision >= t.predecessor_policy_revision
                  OR g.organization_id IS DISTINCT FROM t.organization_id
                  OR g.public_binding_id IS NOT NULL OR g.public_binding_lifecycle IS NOT NULL
                  OR EXISTS (
                      SELECT 1 FROM namespace_enrollment_grant later
                       WHERE later.namespace_id = g.namespace_id AND later.user_id = g.user_id
                         AND later.terminated_at IS NOT NULL AND (later.terminated_at, later.id) > (g.terminated_at, g.id)
                  )
                  OR NOT EXISTS (
                      SELECT 1 FROM namespace_enrollment_verified_binding b
                       WHERE b.user_id = g.user_id AND b.organization_id = t.organization_id
                         AND b.membership_id = g.organization_member_id AND b.membership_lifecycle = g.membership_lifecycle
                         AND b.external_identity_id = g.external_identity_id
                         AND b.external_identity_lifecycle = g.external_identity_lifecycle AND b.source_key = g.source_key
                  ) THEN 'REPLACEMENT_EVIDENCE_UNVERIFIED'
           END AS reason
      FROM namespace_enrollment_replacement_target t
      JOIN namespace_enrollment_grant g ON g.policy_id = t.predecessor_policy_id AND g.namespace_id = t.namespace_id
      LEFT JOIN user_account u ON u.id = g.user_id
      LEFT JOIN namespace n ON n.id = g.namespace_id
      LEFT JOIN LATERAL (
          SELECT h.terminated_at FROM namespace_enrollment_grant h
           WHERE h.namespace_id = g.namespace_id AND h.user_id = g.user_id AND h.terminated_at IS NOT NULL
             AND h.termination_reason IN ('ADMIN_REVOKED', 'MEMBERSHIP_REMOVED', 'BINDING_REMOVED', 'CONNECTION_CHANGED')
           ORDER BY h.terminated_at DESC LIMIT 1
      ) individual ON TRUE
     WHERE NOT EXISTS (
         SELECT 1 FROM namespace_enrollment_grant newer
          WHERE newer.policy_id = g.policy_id AND newer.namespace_id = g.namespace_id AND newer.user_id = g.user_id
            AND (newer.granted_at, newer.id) > (g.granted_at, g.id)
     );

-- Both confirmation and grant execution recheck the same eligibility against the exact
-- predecessor grant and organization/identity evidence frozen into the replacement snapshot.
CREATE VIEW namespace_enrollment_replacement_item_check AS
    SELECT i.preview_id, i.user_id, i.namespace_id,
           CASE WHEN n.id IS NULL OR n.status <> 'ACTIVE' OR n.type <> 'TEAM' THEN 'NAMESPACE_INELIGIBLE'
                WHEN c.predecessor_grant_id IS NULL THEN 'REPLACEMENT_EVIDENCE_UNVERIFIED'
                ELSE c.reason END AS reason
      FROM namespace_enrollment_backfill_item i
      JOIN namespace_enrollment_backfill_preview p ON p.id = i.preview_id AND p.selection = 'REPLACEMENT'
      LEFT JOIN namespace n ON n.id = i.namespace_id
      LEFT JOIN namespace_enrollment_replacement_candidate c
        ON c.predecessor_grant_id = i.predecessor_grant_id AND c.grant_revision = i.predecessor_grant_revision
       AND c.terminated_at IS NOT DISTINCT FROM i.predecessor_grant_terminated_at
       AND c.policy_id = p.policy_id AND c.policy_revision = p.revision
       AND c.predecessor_policy_id = p.predecessor_policy_id AND c.predecessor_policy_revision = p.predecessor_policy_revision
       AND c.namespace_id = i.namespace_id AND c.user_id = i.user_id
       AND c.organization_member_id IS NOT DISTINCT FROM i.organization_member_id
       AND c.membership_lifecycle IS NOT DISTINCT FROM i.membership_lifecycle
       AND c.external_identity_id IS NOT DISTINCT FROM i.external_identity_id
       AND c.external_identity_lifecycle IS NOT DISTINCT FROM i.external_identity_lifecycle
       AND c.source_key IS NOT DISTINCT FROM i.source_key;
