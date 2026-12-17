package com.iflytek.skillhub.auth.connection.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.workplace.WorkplaceConfiguration;
import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.core.AdapterCapability;
import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.gateway.GatewayConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.saml.SamlConnectionConfiguration;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** An immutable connection draft or active snapshot, excluding secret material. */
@Entity
@Immutable
@Table(name = "login_connection_revision")
public class LoginConnectionRevision {
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "connection_id", nullable = false, length = 64)
    private String connectionId;

    @Column(nullable = false)
    private long revision;

    @Column(name = "adapter_contract_version", nullable = false, length = 32)
    private String adapterContractVersion;

    @Column(name = "config_schema_version", nullable = false)
    private int configSchemaVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> capabilities;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "typed_config", columnDefinition = "jsonb")
    private OidcConnectionConfiguration configuration;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ldap_config", columnDefinition = "jsonb")
    private LdapConnectionConfiguration ldapConfiguration;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "cas_config", columnDefinition = "jsonb")
    private CasConnectionConfiguration casConfiguration;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "saml_config", columnDefinition = "jsonb")
    private SamlConnectionConfiguration samlConfiguration;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "gateway_config", columnDefinition = "jsonb")
    private GatewayConnectionConfiguration gatewayConfiguration;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "feishu_config", columnDefinition = "jsonb")
    private FeishuConnectionConfiguration feishuConfiguration;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "dingtalk_config", columnDefinition = "jsonb")
    private DingTalkConnectionConfiguration dingtalkConfiguration;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "workplace_config", columnDefinition = "jsonb")
    private WorkplaceConfiguration workplaceConfiguration;

    @Column(name = "secret_binding_version")
    private Long secretBindingVersion;

    @Column(name = "created_by", length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LoginConnectionRevision() {
    }

    public static LoginConnectionRevision create(String connectionId, long revision,
                                                 OidcConnectionConfiguration configuration,
                                                 Long secretBindingVersion, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, secretBindingVersion, actorId, now);
        result.configuration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public static LoginConnectionRevision createLdap(String connectionId, long revision,
                                                     LdapConnectionConfiguration configuration,
                                                     Long secretBindingVersion, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, secretBindingVersion, actorId, now);
        result.ldapConfiguration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public static LoginConnectionRevision createCas(String connectionId, long revision,
                                                    CasConnectionConfiguration configuration, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, null, actorId, now);
        result.casConfiguration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public static LoginConnectionRevision createSaml(String connectionId, long revision,
            SamlConnectionConfiguration configuration, long signingKeyVersion, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, signingKeyVersion, actorId, now);
        result.samlConfiguration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public static LoginConnectionRevision createGateway(String connectionId, long revision,
            GatewayConnectionConfiguration configuration, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, null, actorId, now);
        result.gatewayConfiguration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public GatewayConnectionConfiguration getGatewayConfiguration() {
        return gatewayConfiguration;
    }

    public static LoginConnectionRevision createFeishu(String connectionId, long revision,
            FeishuConnectionConfiguration configuration, Long secretBindingVersion, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, secretBindingVersion, actorId, now);
        result.feishuConfiguration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public static LoginConnectionRevision createDingTalk(String connectionId, long revision,
            DingTalkConnectionConfiguration configuration, Long secretBindingVersion, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, secretBindingVersion, actorId, now);
        result.dingtalkConfiguration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public static LoginConnectionRevision createWorkplace(String connectionId, long revision,
            WorkplaceConfiguration configuration, Long secretBindingVersion, String actorId, Instant now) {
        var result = baseRevision(connectionId, revision, secretBindingVersion, actorId, now);
        result.workplaceConfiguration = Objects.requireNonNull(configuration);
        result.validateProtocolConfiguration();
        return result;
    }

    public WorkplaceConfiguration getWorkplaceConfiguration() { return workplaceConfiguration; }

    public SamlConnectionConfiguration getSamlConfiguration() {
        return samlConfiguration;
    }

    public FeishuConnectionConfiguration getFeishuConfiguration() {
        return feishuConfiguration;
    }

    public DingTalkConnectionConfiguration getDingtalkConfiguration() {
        return dingtalkConfiguration;
    }

    private static LoginConnectionRevision baseRevision(String connectionId, long revision,
                                                        Long secretBindingVersion, String actorId, Instant now) {
        LoginConnectionRevision result = new LoginConnectionRevision();
        result.id = UUID.randomUUID().toString();
        result.connectionId = Objects.requireNonNull(connectionId);
        result.revision = revision;
        result.adapterContractVersion = "1.0";
        result.configSchemaVersion = 1;
        result.capabilities = List.of(AdapterCapability.IDENTITY_ASSERTION.name());
        result.secretBindingVersion = secretBindingVersion;
        result.createdBy = Objects.requireNonNull(actorId);
        result.createdAt = Objects.requireNonNull(now);
        return result;
    }

    @PrePersist
    void validateBeforePersist() {
        validateProtocolConfiguration();
    }

    void validateProtocolConfiguration() {
        validateProtocolConfiguration(configuration, ldapConfiguration, casConfiguration,
                samlConfiguration, feishuConfiguration, dingtalkConfiguration, workplaceConfiguration,
                gatewayConfiguration, secretBindingVersion);
    }

    static void validateProtocolConfiguration(Object oidc, Object ldap, Object cas, Object saml,
                                              Object feishu, Object dingtalk, Object workplace,
                                              Object gateway, Long secretBindingVersion) {
        int configurations = (oidc != null ? 1 : 0) + (ldap != null ? 1 : 0) + (cas != null ? 1 : 0)
                + (saml != null ? 1 : 0) + (feishu != null ? 1 : 0) + (dingtalk != null ? 1 : 0)
                + (workplace != null ? 1 : 0) + (gateway != null ? 1 : 0);
        if (configurations != 1) {
            throw new DomainConflictException("error.loginConnection.revision.invalidProtocolConfiguration");
        }
        if (cas != null && secretBindingVersion != null
                || saml != null && secretBindingVersion == null
                || gateway != null && secretBindingVersion != null) {
            throw new DomainConflictException("error.loginConnection.revision.invalidSecretBinding");
        }
        for (Object configuration : new Object[]{oidc, ldap, cas, saml, feishu, dingtalk, workplace, gateway}) {
            if (configuration != null && !MAPPER.valueToTree(configuration).isObject()) {
                throw new DomainConflictException("error.loginConnection.revision.invalidProtocolConfiguration");
            }
        }
    }

    public String getId() {
        return id;
    }

    public long getRevision() {
        return revision;
    }

    public OidcConnectionConfiguration getConfiguration() {
        return configuration;
    }

    public LdapConnectionConfiguration getLdapConfiguration() {
        return ldapConfiguration;
    }

    public CasConnectionConfiguration getCasConfiguration() {
        return casConfiguration;
    }

    public Long getSecretBindingVersion() {
        return secretBindingVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
