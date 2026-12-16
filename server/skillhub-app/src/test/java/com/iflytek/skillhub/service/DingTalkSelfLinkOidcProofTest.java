package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.repository.OrganizationQueryRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DingTalkSelfLinkOidcProofTest {
    private static final String APP_KEY = "dingaaaaaaaa";
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final DingTalkLoginStartService transactions = mock(DingTalkLoginStartService.class);
    private final SamlOriginalAccountProofService originalProofs = mock(SamlOriginalAccountProofService.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final DingTalkSelfLinkService service = new DingTalkSelfLinkService(
            new EnterpriseIdentityRolloutProperties(),
            mock(IdentityCoreActivation.class),
            mock(LocalAuthService.class),
            mock(OrganizationRepository.class),
            mock(OrganizationMembershipRepository.class),
            connections,
            transactions,
            mock(OrganizationQueryRepository.class),
            originalProofs,
            Clock.fixed(Instant.parse("2026-12-10T00:00:00Z"), ZoneOffset.UTC));

    @Test
    void startsTheDingTalkTransactionAfterAnOidcProofForTheActiveTarget() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationDingTalk("org-1", "DingTalk", "admin", now);
        var revision = LoginConnectionRevision.createDingTalk(connection.getId(), 1,
                new DingTalkConnectionConfiguration(APP_KEY, null, null, null, null, null),
                1L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        when(connections.findByOrganizationIdAndId("org-1", connection.getId()))
                .thenReturn(Optional.of(connection));
        var actor = new OrganizationOidcSelfLinkService.ActorProof("user-1", "member-1", 1,
                "a".repeat(64), now);
        var proof = new SamlOriginalAccountProofService.Proof(
                new SamlOriginalAccountProofService.Binding("org-1", connection.getId(), revision.getId(),
                        null, 1, actor),
                SamlOriginalAccountProofService.Method.OIDC, null);
        when(transactions.startSelfLink(eq(connection.getPublicHandle()), eq("org-1"), eq(revision.getId()), any()))
                .thenReturn(new DingTalkLoginStartService.StartResult(
                        URI.create("https://login.dingtalk.com/oauth2/auth?state=proof"), "b".repeat(43)));

        assertThat(service.isDingTalkTarget(proof)).isTrue();
        assertThat(service.publicHandle(proof)).isEqualTo(connection.getPublicHandle());
        var result = service.startAfterOidcProof(proof, request);

        assertThat(result.authorizationUri().toString()).contains("login.dingtalk.com/oauth2/auth");
        verify(originalProofs).requireCurrent(proof, "org-1", connection.getId(), revision.getId(), request);
    }

    @Test
    void rejectsAnOldRevisionOrWrongProtocolTarget() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationDingTalk("org-1", "DingTalk", "admin", now);
        var revision = LoginConnectionRevision.createDingTalk(connection.getId(), 1,
                new DingTalkConnectionConfiguration(APP_KEY, null, null, null, null, null),
                1L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        when(connections.findByOrganizationIdAndId("org-1", connection.getId()))
                .thenReturn(Optional.of(connection));
        var actor = new OrganizationOidcSelfLinkService.ActorProof("user-1", "member-1", 1,
                "a".repeat(64), now);
        var wrongRevision = new SamlOriginalAccountProofService.Proof(
                new SamlOriginalAccountProofService.Binding("org-1", connection.getId(), "old-revision",
                        null, 1, actor),
                SamlOriginalAccountProofService.Method.OIDC, null);

        assertThat(service.isDingTalkTarget(wrongRevision)).isFalse();
        assertThatThrownBy(() -> service.startAfterOidcProof(wrongRevision, request))
                .isInstanceOf(com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException.class);
    }
}
