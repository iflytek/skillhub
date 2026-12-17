package com.iflytek.skillhub.auth.session;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Persists the verified organization context behind a browser session without storing the session id. */
@Service
public class IdentitySessionOriginService {
    public static final String LDAP_PROVIDER_PREFIX = "enterprise-ldap:";
    public static final String LDAP_ASSURANCE = "ldap.user_bind";
    public static final String CAS_PROVIDER_PREFIX = "enterprise-cas:";
    public static final String CAS_ASSURANCE = "cas.service_ticket";

    public static final String SAML_PROVIDER_PREFIX = "enterprise-saml:";
    public static final String SAML_ORIGIN_KEY_ATTRIBUTE = "enterprise.samlOriginKey";
    public static final String SAML_ASSURANCE = "saml.signed_assertion";
    public static final String GATEWAY_PROVIDER_PREFIX = "enterprise-gateway:";
    public static final String GATEWAY_ORIGIN_KEY_ATTRIBUTE = "enterprise.gatewayOriginKey";
    public static final String GATEWAY_ASSURANCE = "gateway.signed_assertion";
    public static final String FEISHU_PROVIDER_PREFIX = "enterprise-feishu:";
    public static final String FEISHU_ASSURANCE = "feishu.user_access_token";
    public static final String DINGTALK_PROVIDER_PREFIX = "enterprise-dingtalk:";
    public static final String DINGTALK_ASSURANCE = "dingtalk.user_access_token";

    private final IdentitySessionOriginRepository origins;
    private final Clock clock;

    public IdentitySessionOriginService(IdentitySessionOriginRepository origins, Clock clock) {
        this.origins = origins;
        this.clock = clock;
    }

    public void record(String sessionId, String userId, Organization organization,
                       OrganizationMembership membership, String connectionId, String revisionId,
                       EnterpriseIdentityAssociation association) {
        record(sessionId, userId, organization, membership, connectionId, revisionId, association, "oidc.id_token", null);
    }

    public void recordLdap(String sessionId, String userId, Organization organization,
                           OrganizationMembership membership, String connectionId, String revisionId,
                           EnterpriseIdentityAssociation association) {
        record(sessionId, userId, organization, membership, connectionId, revisionId, association, LDAP_ASSURANCE, null);
    }

    public void recordCas(String sessionId, String userId, Organization organization,
                          OrganizationMembership membership, String connectionId, String revisionId,
                          EnterpriseIdentityAssociation association, Instant connectionRevokedAt) {
        record(sessionId, userId, organization, membership, connectionId, revisionId, association,
                CAS_ASSURANCE, connectionRevokedAt);
    }

    public void recordGateway(String originKey, String userId, Organization organization,
                              OrganizationMembership membership, String connectionId, String revisionId,
                              EnterpriseIdentityAssociation association, Instant connectionRevokedAt) {
        record(originKey, userId, organization, membership, connectionId, revisionId, association,
                GATEWAY_ASSURANCE, connectionRevokedAt);
    }

    public void recordSaml(String sessionId, String userId, Organization organization,
                          OrganizationMembership membership, String connectionId, String revisionId,
                          EnterpriseIdentityAssociation association, Instant connectionRevokedAt) {
        record(sessionId, userId, organization, membership, connectionId, revisionId, association,
                SAML_ASSURANCE, connectionRevokedAt);
    }

    public void recordFeishu(String sessionId, String userId, Organization organization,
                             OrganizationMembership membership, String connectionId, String revisionId,
                             EnterpriseIdentityAssociation association) {
        record(sessionId, userId, organization, membership, connectionId, revisionId, association,
                FEISHU_ASSURANCE, null);
    }

    public void recordWorkplace(String sessionId, String userId, Organization organization,
                                OrganizationMembership membership, String connectionId, String revisionId,
                                EnterpriseIdentityAssociation association, Workplace provider, Instant revokedAt) {
        record(sessionId, userId, organization, membership, connectionId, revisionId, association,
                provider.assurance(), revokedAt);
    }

    public void recordDingtalk(String sessionId, String userId, Organization organization,
                               OrganizationMembership membership, String connectionId, String revisionId,
                               EnterpriseIdentityAssociation association, Instant connectionRevokedAt) {
        record(sessionId, userId, organization, membership, connectionId, revisionId, association,
                DINGTALK_ASSURANCE, connectionRevokedAt);
    }

    private void record(String sessionId, String userId, Organization organization,
                        OrganizationMembership membership, String connectionId, String revisionId,
                        EnterpriseIdentityAssociation association, String assurance, Instant connectionRevokedAt) {
        Instant now = clock.instant();
        origins.save(IdentitySessionOrigin.create(
                UUID.randomUUID().toString(), hash(sessionId), userId, organization.getId(), membership.getId(),
                connectionId, revisionId, association.externalIdentityId(), now, assurance,
                organization.getAuthorityVersion(), membership.getAuthorityVersion(), connectionRevokedAt));
    }

    static String hash(String sessionId) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sessionId.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
