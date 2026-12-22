package com.iflytek.skillhub.auth.policy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;

/** Persistent per-organization enterprise login policy. */
@Entity
@Table(name = "organization_login_policy")
public class OrganizationLoginPolicy {

    @Id
    @Column(name = "organization_id", length = 64)
    private String organizationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OrganizationLoginPolicyState state;

    @Column(name = "suspended_reason", length = 500)
    private String suspendedReason;

    @Column(name = "suspended_at")
    private Instant suspendedAt;

    @Column(name = "updated_by", nullable = false, length = 128)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected OrganizationLoginPolicy() {
    }

    private OrganizationLoginPolicy(String organizationId, OrganizationLoginPolicyState state,
                                    String reason, String actorId, Instant now) {
        this.organizationId = Objects.requireNonNull(organizationId);
        this.state = Objects.requireNonNull(state);
        this.suspendedReason = reason;
        this.suspendedAt = state == OrganizationLoginPolicyState.REQUIRED
                || state == OrganizationLoginPolicyState.OPTIONAL ? null : Objects.requireNonNull(now);
        this.updatedBy = Objects.requireNonNull(actorId);
        this.updatedAt = Objects.requireNonNull(now);
    }

    public static OrganizationLoginPolicy required(String organizationId, String actorId, Instant now) {
        return new OrganizationLoginPolicy(organizationId, OrganizationLoginPolicyState.REQUIRED, null, actorId, now);
    }

    public static OrganizationLoginPolicy optional(String organizationId, String actorId, Instant now) {
        return new OrganizationLoginPolicy(organizationId, OrganizationLoginPolicyState.OPTIONAL, null, actorId, now);
    }

    public static OrganizationLoginPolicy emergencySuspended(String organizationId, String reason,
                                                             String actorId, Instant now) {
        return new OrganizationLoginPolicy(organizationId, OrganizationLoginPolicyState.EMERGENCY_SUSPENDED,
                reason, actorId, now);
    }

    public void enable(String actorId, Instant now) {
        state = OrganizationLoginPolicyState.REQUIRED;
        suspendedReason = null;
        suspendedAt = null;
        updatedBy = Objects.requireNonNull(actorId);
        updatedAt = Objects.requireNonNull(now);
    }

    public void disable(String actorId, Instant now) {
        state = OrganizationLoginPolicyState.OPTIONAL;
        suspendedReason = null;
        suspendedAt = null;
        updatedBy = Objects.requireNonNull(actorId);
        updatedAt = Objects.requireNonNull(now);
    }

    public boolean suspendAutomatically(String reason, String actorId, Instant now) {
        if (state != OrganizationLoginPolicyState.REQUIRED) {
            return false;
        }
        state = OrganizationLoginPolicyState.SUSPENDED;
        suspendedReason = Objects.requireNonNull(reason);
        suspendedAt = Objects.requireNonNull(now);
        updatedBy = Objects.requireNonNull(actorId);
        updatedAt = Objects.requireNonNull(now);
        return true;
    }

    public void suspendEmergency(String reason, String actorId, Instant now) {
        state = OrganizationLoginPolicyState.EMERGENCY_SUSPENDED;
        suspendedReason = Objects.requireNonNull(reason);
        suspendedAt = Objects.requireNonNull(now);
        updatedBy = Objects.requireNonNull(actorId);
        updatedAt = Objects.requireNonNull(now);
    }

    public void restoreEmergency(String actorId, Instant now) {
        state = OrganizationLoginPolicyState.OPTIONAL;
        suspendedReason = null;
        suspendedAt = null;
        updatedBy = Objects.requireNonNull(actorId);
        updatedAt = Objects.requireNonNull(now);
    }

    public String getOrganizationId() {
        return organizationId;
    }

    public OrganizationLoginPolicyState getState() {
        return state;
    }

    public String getSuspendedReason() {
        return suspendedReason;
    }

    public Instant getSuspendedAt() {
        return suspendedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
