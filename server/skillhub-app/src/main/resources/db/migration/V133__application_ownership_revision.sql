-- Delivery 2b: applications remember the ownership they were submitted under.
--
-- Automatic approval is skipped when the Skill's ownership_revision moved after submission;
-- human decisions still check current authorization (REQ-DEP-03, REQ-DEP-10, REQ-HO-11).
-- Nullable for rows created before this migration.

ALTER TABLE review_task ADD COLUMN ownership_revision INTEGER;
ALTER TABLE promotion_request ADD COLUMN ownership_revision INTEGER;
