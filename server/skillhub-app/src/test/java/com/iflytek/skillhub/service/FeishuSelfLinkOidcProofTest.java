package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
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
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FeishuSelfLinkOidcProofTest {
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final FeishuLoginStartService transactions = mock(FeishuLoginStartService.class);
    private final SamlOriginalAccountProofService originalProofs = mock(SamlOriginalAccountProofService.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final FeishuSelfLinkService service = new FeishuSelfLinkService(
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
    void startsTheFeishuTransactionAfterAnOidcProofForTheActiveTarget() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1,
                new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(), null, null, null),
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
                .thenReturn(new FeishuLoginStartService.StartResult(
                        URI.create("https://accounts.feishu.cn/open-apis/authen/v1/authorize?state=proof"),
                        "b".repeat(43)));

        assertThat(service.isFeishuTarget(proof)).isTrue();
        var result = service.startAfterOidcProof(proof, request);

        assertThat(result.authorizationUri().toString()).contains("accounts.feishu.cn");
        verify(originalProofs).requireCurrent(proof, "org-1", connection.getId(), revision.getId(), request);
    }
}
