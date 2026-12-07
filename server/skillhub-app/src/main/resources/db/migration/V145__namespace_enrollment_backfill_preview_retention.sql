CREATE INDEX idx_namespace_enrollment_backfill_preview_expiry
    ON namespace_enrollment_backfill_preview (expires_at, id);
