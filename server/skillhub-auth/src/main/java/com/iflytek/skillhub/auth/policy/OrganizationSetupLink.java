package com.iflytek.skillhub.auth.policy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.Objects;

/** Temporary scoped setup link for an enterprise IT administrator. */
@Entity
@Table(name = "organization_setup_link")
public class OrganizationSetupLink {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "organization_id", nullable = false, length = 64)
    private String organizationId;

    @Column(name = "token_hash", nullable = false, length = 64, unique = true, columnDefinition = "char(64)")
    @JdbcTypeCode(SqlTypes.CHAR)
    private String tokenHash;

    @Column(nullable = false, length = 256)
    private String scopes;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_by", nullable = false, length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @Column(name = "redeemed_at")
    private Instant redeemedAt;

    @Column(name = "recipient_label", length = 200)
    private String recipientLabel;

    @Version
    @Column(nullable = false)
    private long version;

    protected OrganizationSetupLink() {
    }

    private OrganizationSetupLink(String id, String organizationId, String tokenHash, String scopes,
                                  Instant expiresAt, String createdBy, Instant createdAt,
                                  String recipientLabel) {
        this.id = Objects.requireNonNull(id);
        this.organizationId = Objects.requireNonNull(organizationId);
        this.tokenHash = Objects.requireNonNull(tokenHash);
        this.scopes = Objects.requireNonNull(scopes);
        this.expiresAt = Objects.requireNonNull(expiresAt);
        this.createdBy = Objects.requireNonNull(createdBy);
        this.createdAt = Objects.requireNonNull(createdAt);
        this.recipientLabel = recipientLabel;
    }

    public static OrganizationSetupLink create(String id, String organizationId, String tokenHash, String scopes,
                                               Instant expiresAt, String createdBy, Instant createdAt,
                                               String recipientLabel) {
        return new OrganizationSetupLink(id, organizationId, tokenHash, scopes, expiresAt, createdBy,
                createdAt, recipientLabel);
    }

    public boolean isActive(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    public void revoke(Instant now) {
        if (revokedAt == null) {
            revokedAt = Objects.requireNonNull(now);
        }
    }

    public void markUsed(Instant now) {
        lastUsedAt = Objects.requireNonNull(now);
    }

    public boolean isRedeemable(Instant now) {
        return isActive(now) && redeemedAt == null;
    }

    public void markRedeemed(Instant now) {
        Instant instant = Objects.requireNonNull(now);
        redeemedAt = instant;
        lastUsedAt = instant;
    }

    public String getId() {
        return id;
    }

    public String getOrganizationId() {
        return organizationId;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getScopes() {
        return scopes;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public Instant getRedeemedAt() {
        return redeemedAt;
    }

    public String getRecipientLabel() {
        return recipientLabel;
    }

    public long getVersion() {
        return version;
    }
}
