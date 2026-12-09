package com.iflytek.skillhub.domain.organization;

import com.ibm.icu.text.IDNA;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Organization-owned domain claim used only after explicit ownership verification. */
@Entity
@Table(name = "organization_domain")
public class OrganizationDomain {

    private static final IDNA IDN = IDNA.getUTS46Instance(IDNA.USE_STD3_RULES
            | IDNA.CHECK_BIDI | IDNA.CHECK_CONTEXTJ | IDNA.CHECK_CONTEXTO | IDNA.NONTRANSITIONAL_TO_ASCII);
    private static final Pattern NUMERIC_LAST_LABEL = Pattern.compile("(?:[0-9]+|0x[0-9a-f]*)");
    private static final Pattern OWNERSHIP_LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern IPV4_LIKE = Pattern.compile("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
    private static final Duration CHALLENGE_LIFETIME = Duration.ofHours(72);
    private static final String VERIFICATION_PREFIX = "_skillhub-verification.";
    private static final int MAX_DNS_NAME_LENGTH = 253;

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "organization_id", nullable = false, length = 64)
    private String organizationId;

    @Column(nullable = false, length = 253)
    private String domain;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OrganizationDomainStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_method", length = 64)
    private OrganizationDomainVerificationMethod verificationMethod;

    @Column(name = "verification_token_hash", length = 255)
    private String verificationTokenHash;

    @Column(name = "challenge_expires_at")
    private Instant challengeExpiresAt;

    @Column(name = "discovery_enabled", nullable = false)
    private boolean discoveryEnabled;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "last_checked_at")
    private Instant lastCheckedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected OrganizationDomain() {
    }

    private OrganizationDomain(
            String organizationId,
            String domain,
            OrganizationDomainVerificationMethod verificationMethod,
            String challengeDigest,
            Instant createdAt
    ) {
        this.id = UUID.randomUUID().toString();
        this.organizationId = requireNonBlank(organizationId, "organizationId");
        this.domain = normalize(domain);
        this.verificationMethod = Objects.requireNonNull(
                verificationMethod,
                "verificationMethod"
        );
        this.verificationTokenHash = requireNonBlank(challengeDigest, "challengeDigest");
        requirePublishableRecordName();
        this.status = OrganizationDomainStatus.PENDING;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.challengeExpiresAt = createdAt.plus(CHALLENGE_LIFETIME);
        this.updatedAt = createdAt;
    }

    public static OrganizationDomain claim(
            String organizationId,
            String domain,
            OrganizationDomainVerificationMethod verificationMethod,
            String challengeDigest,
            Instant createdAt
    ) {
        return new OrganizationDomain(
                organizationId,
                domain,
                verificationMethod,
                challengeDigest,
                createdAt
        );
    }

    /** Existing verified-email associations use the original ASCII ownership key, including single labels. */
    public static String normalizeOwnershipKey(String value) {
        if (value == null) {
            throw invalidDomain();
        }
        String key = value.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty() || key.length() > MAX_DNS_NAME_LENGTH || IPV4_LIKE.matcher(key).matches()) {
            throw invalidDomain();
        }
        for (String label : key.split("\\.", -1)) {
            if (!OWNERSHIP_LABEL.matcher(label).matches()) {
                throw invalidDomain();
            }
        }
        return key;
    }

    /** Canonical IDNA key used by new claims and public discovery. */
    public static String normalize(String value) {
        String normalized = discoveryKey(value);
        if (normalized == null) {
            throw invalidDomain();
        }
        return normalized;
    }

    private static String discoveryKey(String value) {
        if (value == null) {
            return null;
        }
        IDNA.Info info = new IDNA.Info();
        StringBuilder ascii = IDN.nameToASCII(value.strip(), new StringBuilder(), info);
        // Interior double hyphens in legacy ASCII host labels remain valid DNS names.
        if (info.getErrors().stream().anyMatch(error -> error != IDNA.Error.HYPHEN_3_4)) {
            return null;
        }
        if (!ascii.isEmpty() && ascii.charAt(ascii.length() - 1) == '.') {
            ascii.setLength(ascii.length() - 1);
        }
        String normalized = ascii.toString();
        int lastDot = normalized.lastIndexOf('.');
        if (lastDot < 1 || normalized.length() > MAX_DNS_NAME_LENGTH
                || NUMERIC_LAST_LABEL.matcher(normalized).region(lastDot + 1, normalized.length()).matches()) {
            return null;
        }
        return normalized;
    }

    public boolean isEmailDiscoveryEligible() {
        return domain.equals(discoveryKey(domain));
    }

    public boolean verify(Instant occurredAt) {
        if (status == OrganizationDomainStatus.VERIFIED) {
            return false;
        }
        requireLiveChallenge(occurredAt);
        Instant changeTime = requireCurrentOrLater(occurredAt);
        status = OrganizationDomainStatus.VERIFIED;
        verificationTokenHash = null;
        challengeExpiresAt = null;
        verifiedAt = changeTime;
        lastCheckedAt = changeTime;
        updatedAt = changeTime;
        return true;
    }

    public boolean disable(Instant occurredAt) {
        if (status == OrganizationDomainStatus.DISABLED) {
            return false;
        }
        Instant changeTime = requireCurrentOrLater(occurredAt);
        status = OrganizationDomainStatus.DISABLED;
        verificationTokenHash = null;
        challengeExpiresAt = null;
        discoveryEnabled = false;
        updatedAt = changeTime;
        return true;
    }

    public void reissueChallenge(
            OrganizationDomainVerificationMethod method,
            String challengeDigest,
            Instant occurredAt
    ) {
        if (status == OrganizationDomainStatus.VERIFIED) {
            throw invalidTransition();
        }
        Instant changeTime = requireCurrentOrLater(occurredAt);
        if (!isEmailDiscoveryEligible()) {
            throw invalidDomain();
        }
        requirePublishableRecordName();
        Objects.requireNonNull(method, "verificationMethod");
        requireNonBlank(challengeDigest, "challengeDigest");
        status = OrganizationDomainStatus.PENDING;
        verificationMethod = method;
        verificationTokenHash = challengeDigest;
        challengeExpiresAt = changeTime.plus(CHALLENGE_LIFETIME);
        discoveryEnabled = false;
        verifiedAt = null;
        lastCheckedAt = null;
        updatedAt = changeTime;
    }

    /** Absolute DNS owner without the optional trailing root dot. */
    public String verificationRecordName() {
        return VERIFICATION_PREFIX + domain;
    }

    private void requirePublishableRecordName() {
        // Existing ownership can use the full 253 bytes. New proofs need room for the TXT label.
        if (VERIFICATION_PREFIX.length() + domain.length() > MAX_DNS_NAME_LENGTH) {
            throw invalidDomain();
        }
    }

    void requireLiveChallenge(Instant now) {
        if (status != OrganizationDomainStatus.PENDING) {
            throw invalidTransition();
        }
        if (challengeExpiresAt == null || !now.isBefore(challengeExpiresAt)) {
            throw new DomainConflictException("error.organization.domain.challenge.expired");
        }
    }

    boolean setDiscoveryEnabled(boolean enabled, Instant occurredAt) {
        if (enabled && status != OrganizationDomainStatus.VERIFIED) {
            throw invalidTransition();
        }
        if (enabled && !isEmailDiscoveryEligible()) {
            throw new DomainBadRequestException("error.organization.domain.discovery.ineligible");
        }
        if (discoveryEnabled == enabled) {
            return false;
        }
        updatedAt = requireCurrentOrLater(occurredAt);
        discoveryEnabled = enabled;
        return true;
    }

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now(Clock.systemUTC());
        }
        if (updatedAt == null) {
            updatedAt = createdAt;
        }
    }

    String challengeDigest() {
        return verificationTokenHash;
    }

    private Instant requireCurrentOrLater(Instant occurredAt) {
        Instant changeTime = Objects.requireNonNull(occurredAt, "occurredAt");
        if (changeTime.isBefore(updatedAt)) {
            throw new DomainBadRequestException(
                    "error.organization.domain.transition.stale"
            );
        }
        return changeTime;
    }

    private DomainBadRequestException invalidTransition() {
        return new DomainBadRequestException(
                "error.organization.domain.transition.invalid"
        );
    }

    private static DomainBadRequestException invalidDomain() {
        return new DomainBadRequestException("error.organization.domain.invalid");
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new DomainBadRequestException(
                    "error.organization.domain.field.required",
                    field
            );
        }
        return value;
    }

    public String getId() {
        return id;
    }

    public String getOrganizationId() {
        return organizationId;
    }

    public String getDomain() {
        return domain;
    }

    public OrganizationDomainStatus getStatus() {
        return status;
    }

    public OrganizationDomainVerificationMethod getVerificationMethod() {
        return verificationMethod;
    }

    public Instant getChallengeExpiresAt() {
        return challengeExpiresAt;
    }

    public boolean isDiscoveryEnabled() {
        return discoveryEnabled;
    }

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public Instant getLastCheckedAt() {
        return lastCheckedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
