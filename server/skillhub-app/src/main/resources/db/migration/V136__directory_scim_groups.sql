-- V136: Directory groups retain their source-owned membership facts.
CREATE TABLE directory_group (
    id VARCHAR(64) PRIMARY KEY,
    organization_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    external_id VARCHAR(256),
    display_name VARCHAR(256),
    revision BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    deleted_at TIMESTAMPTZ,
    UNIQUE (organization_id, directory_connection_id, id),
    UNIQUE (organization_id, directory_connection_id, external_id),
    FOREIGN KEY (organization_id, directory_connection_id)
        REFERENCES directory_connection (organization_id, id)
);

CREATE INDEX idx_directory_group_visible
    ON directory_group (organization_id, directory_connection_id, id) WHERE deleted_at IS NULL;

CREATE INDEX idx_directory_group_display_name
    ON directory_group (organization_id, directory_connection_id, lower(display_name)) WHERE deleted_at IS NULL;

CREATE TABLE directory_group_member (
    organization_id VARCHAR(64) NOT NULL,
    directory_connection_id VARCHAR(64) NOT NULL,
    group_id VARCHAR(64) NOT NULL,
    membership_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (group_id, membership_id),
    FOREIGN KEY (organization_id, directory_connection_id, group_id)
        REFERENCES directory_group (organization_id, directory_connection_id, id),
    FOREIGN KEY (organization_id, membership_id)
        REFERENCES organization_membership (organization_id, id)
);

CREATE INDEX idx_directory_group_member_user
    ON directory_group_member (organization_id, directory_connection_id, membership_id);
