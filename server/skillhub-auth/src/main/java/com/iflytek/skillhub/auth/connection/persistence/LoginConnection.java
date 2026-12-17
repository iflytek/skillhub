package com.iflytek.skillhub.auth.connection.persistence;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/** Persistent control-plane row for one platform or organization login connection. */
@Entity
@Table(name = "login_connection")
public class LoginConnection {

    public static final String OIDC_ADAPTER_KEY = "oidc-standard";
    public static final String LDAP_ADAPTER_KEY = "ldap";
    public static final String CAS_ADAPTER_KEY = "cas";
    public static final String SAML_ADAPTER_KEY = "saml";
    public static final String GATEWAY_ADAPTER_KEY = "gateway";
    public static final String FEISHU_ADAPTER_KEY = "feishu";
    public static final String DINGTALK_ADAPTER_KEY = "dingtalk";
    public static final String WECOM_ADAPTER_KEY = "wecom";

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "public_handle", nullable = false, length = 128)
    private String publicHandle;

    @Enumerated(EnumType.STRING)
    @Column(name = "scope_type", nullable = false, length = 32)
    private LoginConnectionScopeType scopeType;

    @Column(name = "organization_id", length = 64)
    private String organizationId;

    @Column(name = "system_key", length = 128)
    private String systemKey;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private LoginConnectionStatus status;

    @Column(name = "adapter_key", nullable = false, length = 128)
    private String adapterKey;

    @Column(name = "active_revision_id", length = 64)
    private String activeRevisionId;

    @Column(name = "last_tested_revision_id", length = 64)
    private String lastTestedRevisionId;

    @Column(name = "cas_revoked_at")
    private Instant casRevokedAt;

    @Column(name = "saml_revoked_at")
    private Instant samlRevokedAt;

    @Column(name = "dingtalk_revoked_at")
    private Instant dingtalkRevokedAt;

    @Column(name = "workplace_revoked_at")
    private Instant workplaceRevokedAt;

    @Column(name = "gateway_revoked_at")
    private Instant gatewayRevokedAt;

    @Column(name = "created_by", length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected LoginConnection() {
    }

    public static LoginConnection createOrganization(String organizationId, String displayName,
                                                       String actorId, Instant now) {
        return createOrganization(organizationId, displayName, actorId, now, OIDC_ADAPTER_KEY);
    }

    public static LoginConnection createOrganizationLdap(String organizationId, String displayName,
                                                          String actorId, Instant now) {
        return createOrganization(organizationId, displayName, actorId, now, LDAP_ADAPTER_KEY);
    }

    public static LoginConnection createOrganizationCas(String organizationId, String displayName,
                                                         String actorId, Instant now) {
        return createOrganization(organizationId, displayName, actorId, now, CAS_ADAPTER_KEY);
    }

    public static LoginConnection createOrganizationSaml(String organizationId, String displayName,
                                                          String actorId, Instant now) {
        return createOrganization(organizationId, displayName, actorId, now, SAML_ADAPTER_KEY);
    }

    public static LoginConnection createOrganizationGateway(String organizationId, String displayName,
                                                           String actorId, Instant now) {
        return createOrganization(organizationId, displayName, actorId, now, GATEWAY_ADAPTER_KEY);
    }

    public static LoginConnection createOrganizationFeishu(String organizationId, String displayName,
                                                            String actorId, Instant now) {
        return createOrganization(organizationId, displayName, actorId, now, FEISHU_ADAPTER_KEY);
    }

    public static LoginConnection createOrganizationWorkplace(String organizationId, String displayName,
            String actorId, Instant now, Workplace provider) {
        return createOrganization(organizationId, displayName, actorId, now, provider.key());
    }

    public static LoginConnection createOrganizationDingTalk(String organizationId, String displayName,
                                                               String actorId, Instant now) {
        return createOrganization(organizationId, displayName, actorId, now, DINGTALK_ADAPTER_KEY);
    }

    private static LoginConnection createOrganization(String organizationId, String displayName,
                                                      String actorId, Instant now, String adapterKey) {
        LoginConnection connection = new LoginConnection();
        connection.id = UUID.randomUUID().toString();
        connection.publicHandle = UUID.randomUUID().toString();
        connection.scopeType = LoginConnectionScopeType.ORGANIZATION;
        connection.organizationId = Objects.requireNonNull(organizationId);
        connection.displayName = Objects.requireNonNull(displayName);
        connection.status = LoginConnectionStatus.DRAFT;
        connection.adapterKey = adapterKey;
        connection.createdBy = Objects.requireNonNull(actorId);
        connection.createdAt = Objects.requireNonNull(now);
        connection.updatedAt = now;
        return connection;
    }

    public void recordSuccessfulTest(String revisionId, Instant now) {
        requireMutable();
        lastTestedRevisionId = Objects.requireNonNull(revisionId);
        updatedAt = Objects.requireNonNull(now);
    }

    public void recordFailedTest(String revisionId, Instant now) {
        requireMutable();
        if (Objects.equals(lastTestedRevisionId, revisionId)) {
            lastTestedRevisionId = null;
        }
        updatedAt = Objects.requireNonNull(now);
    }

    public void activate(String revisionId, Instant now) {
        requireMutable();
        if (revisionId == null || !revisionId.equals(lastTestedRevisionId)) {
            throw new DomainConflictException("error.loginConnection.revision.notTested");
        }
        if (status != LoginConnectionStatus.ACTIVE || !revisionId.equals(activeRevisionId)) {
            activeRevisionId = revisionId;
            status = LoginConnectionStatus.ACTIVE;
            updatedAt = Objects.requireNonNull(now);
        }
    }

    public void suspend(Instant now) {
        requireMutable();
        if (status == LoginConnectionStatus.SUSPENDED) {
            return;
        }
        if (status != LoginConnectionStatus.ACTIVE) {
            throw new DomainConflictException("error.loginConnection.status.invalid");
        }
        status = LoginConnectionStatus.SUSPENDED;
        updatedAt = Objects.requireNonNull(now);
        recordRevocation(now);
    }

    public boolean resume(String revisionId, Instant now) {
        if (status != LoginConnectionStatus.SUSPENDED && status != LoginConnectionStatus.ACTIVE) {
            throw new DomainConflictException("error.loginConnection.status.invalid");
        }
        if (activeRevisionId == null || !activeRevisionId.equals(revisionId)) {
            throw new DomainConflictException("error.loginConnection.revision.changed");
        }
        if (status == LoginConnectionStatus.ACTIVE) {
            return false;
        }
        status = LoginConnectionStatus.ACTIVE;
        updatedAt = Objects.requireNonNull(now);
        return true;
    }

    public void disable(Instant now) {
        if (status != LoginConnectionStatus.DISABLED) {
            status = LoginConnectionStatus.DISABLED;
            updatedAt = Objects.requireNonNull(now);
            recordRevocation(now);
        }
    }

    private void recordRevocation(Instant now) {
        if (isCas()) {
            casRevokedAt = nextWatermark(casRevokedAt, now);
        } else if (isSaml()) {
            revokeSamlTransactions(now);
        } else if (isDingtalk()) {
            dingtalkRevokedAt = nextWatermark(dingtalkRevokedAt, now);
        } else if (workplace() != null) {
            workplaceRevokedAt = nextWatermark(workplaceRevokedAt, now);
        } else if (isGateway()) {
            gatewayRevokedAt = nextWatermark(gatewayRevokedAt, now);
            lastTestedRevisionId = null;
        }
    }

    public void revokeSamlTransactions(Instant now) {
        samlRevokedAt = nextWatermark(samlRevokedAt, now);
        lastTestedRevisionId = null;
        updatedAt = now;
    }

    private static Instant nextWatermark(Instant previous, Instant now) {
        Instant timestamp = now.truncatedTo(ChronoUnit.MICROS);
        return previous == null || timestamp.isAfter(previous) ? timestamp : previous.plus(1, ChronoUnit.MICROS);
    }

    private void requireMutable() {
        if (status == LoginConnectionStatus.DISABLED) {
            throw new DomainConflictException("error.loginConnection.status.invalid");
        }
    }

    public String getId() {
        return id;
    }

    public String getPublicHandle() {
        return publicHandle;
    }

    public String getOrganizationId() {
        return organizationId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public LoginConnectionStatus getStatus() {
        return status;
    }

    public String getAdapterKey() {
        return adapterKey;
    }

    public boolean isLdap() {
        return LDAP_ADAPTER_KEY.equals(adapterKey);
    }

    public boolean isCas() {
        return CAS_ADAPTER_KEY.equals(adapterKey);
    }

    public Instant getCasRevokedAt() {
        return casRevokedAt;
    }

    public boolean isSaml() {
        return SAML_ADAPTER_KEY.equals(adapterKey);
    }

    public boolean isGateway() {
        return GATEWAY_ADAPTER_KEY.equals(adapterKey);
    }

    public Instant getGatewayRevokedAt() {
        return gatewayRevokedAt;
    }

    public boolean isFeishu() {
        return FEISHU_ADAPTER_KEY.equals(adapterKey);
    }

    public Workplace workplace() {
        return WECOM_ADAPTER_KEY.equals(adapterKey) ? Workplace.WECOM : null;
    }

    public Instant getWorkplaceRevokedAt() { return workplaceRevokedAt; }

    public boolean isDingtalk() {
        return DINGTALK_ADAPTER_KEY.equals(adapterKey);
    }

    public Instant getSamlRevokedAt() {
        return samlRevokedAt;
    }

    public Instant getDingtalkRevokedAt() {
        return dingtalkRevokedAt;
    }

    public String getActiveRevisionId() {
        return activeRevisionId;
    }

    public String getLastTestedRevisionId() {
        return lastTestedRevisionId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
