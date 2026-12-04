-- Legacy trusted claims can explicitly link an existing account. Directory first-login
-- grants may only create a binding while the selected membership is still unbound.
ALTER TABLE preprovisioned_login_subject
    ADD COLUMN first_login_only BOOLEAN NOT NULL DEFAULT FALSE,
    DROP CONSTRAINT ck_preprovisioned_subject_status,
    DROP CONSTRAINT ck_preprovisioned_subject_revocation,
    ADD CONSTRAINT ck_preprovisioned_subject_status CHECK (status IN ('ACTIVE', 'CONSUMED', 'REVOKED')),
    ADD CONSTRAINT ck_preprovisioned_subject_revocation CHECK (
        (status IN ('ACTIVE', 'CONSUMED') AND revoked_at IS NULL)
        OR (status = 'REVOKED' AND revoked_at IS NOT NULL)
    );

CREATE UNIQUE INDEX uk_directory_first_login_pending_member
    ON preprovisioned_login_subject (organization_id, membership_id)
    WHERE first_login_only AND status = 'ACTIVE';
