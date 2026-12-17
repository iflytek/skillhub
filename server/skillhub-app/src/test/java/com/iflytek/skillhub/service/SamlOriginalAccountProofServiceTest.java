package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.Member;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.OidcIdentity;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.Source;
import com.iflytek.skillhub.service.EnterpriseLoginStartService.EnterpriseLoginTransaction;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.OidcChallenge;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.Proof;
import com.nimbusds.jwt.JWTClaimsSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SamlOriginalAccountProofServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-09T11:11:11.234Z");
    private static final Instant CHALLENGE = NOW.minusSeconds(2);
    private static final String CLIENT_ID = "employee-client";
    private static final String ISSUER = "https://idp.example.test/issuer";
    private static final String SUBJECT = "Employee 42";
    private final Member member = new Member("member", 7, 2);
    private final Source source = new Source("source", "source-revision", 5, "identity");
    private final OidcIdentity identity = new OidcIdentity(source, "public-handle", ISSUER, SUBJECT);
    private final SamlOriginalAccountQueryRepository query = mock(SamlOriginalAccountQueryRepository.class);
    private final EnterpriseLoginStartService transactions = mock(EnterpriseLoginStartService.class);
    private final EnterpriseLoginCallbackService callbacks = mock(EnterpriseLoginCallbackService.class);
    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private final LocalAuthService local = mock(LocalAuthService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final MockHttpServletRequest request = browser("employee");
    private final OrganizationOidcSelfLinkService.BrowserActor actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
    private final SamlOriginalAccountProofService proofs = serviceAt(NOW);

    @BeforeEach
    void activeOidcOrigin() {
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(Set.of("org"));
        when(query.activeMember("org", "employee")).thenReturn(Optional.of(member));
        when(query.targetAdapter("org", "target")).thenReturn(Optional.of("saml"));
        when(query.currentOidc(actor.sessionHash(), "org", "employee", member)).thenReturn(Optional.of(identity));
    }

    @Test
    void pureOidcEmployeeProvesTheOriginalAccountWithoutReplacingTheSessionOrRequiringAPassword() {
        var originalSession = request.getSession();
        var originalPrincipal = originalSession.getAttribute("platformPrincipal");
        assertThat(proofs.canUseOidc("org", request)).isTrue();
        var proof = finishWith(claims(ISSUER, SUBJECT, NOW.getEpochSecond()));
        proofs.requireCurrent(proof, "org", "target", "target-revision", request);

        assertThat(proof.method()).isEqualTo(SamlOriginalAccountProofService.Method.OIDC);
        assertThat(proof.actor().userId()).isEqualTo("employee");
        assertThat(proof.actor().membershipId()).isEqualTo("member");
        assertThat(proof.source()).isEqualTo(source);
        assertThat(proof.binding().targetRevokedAt()).isEqualTo(NOW.minusSeconds(300));
        assertThat(request.getSession(false)).isSameAs(originalSession);
        assertThat(originalSession.getAttribute("platformPrincipal")).isSameAs(originalPrincipal);
        verifyNoInteractions(local);
    }

    static Stream<Arguments> unusableIdTokens() {
        return Stream.of(Arguments.of(ISSUER, SUBJECT, null), Arguments.of(ISSUER, SUBJECT, "not-a-date"),
                Arguments.of(ISSUER, SUBJECT, CHALLENGE.minusSeconds(1).getEpochSecond()),
                Arguments.of(ISSUER, SUBJECT, CHALLENGE.getEpochSecond()),
                Arguments.of(ISSUER, SUBJECT, NOW.plusSeconds(1).getEpochSecond()),
                Arguments.of(ISSUER + "/", SUBJECT, NOW.getEpochSecond()),
                Arguments.of(ISSUER, SUBJECT.toLowerCase(java.util.Locale.ROOT), NOW.getEpochSecond()));
    }

    @ParameterizedTest
    @MethodSource("unusableIdTokens")
    void rejectsUnmatchedOrStaleEvidenceWithoutPasswordFallback(String issuer, String subject, Object time) {
        var original = request.getSession().getAttribute("platformPrincipal");
        assertThatThrownBy(() -> finishWith(claims(issuer, subject, time))).isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(local);
        var detail = ArgumentCaptor.forClass(String.class);
        verify(audit).recordOrganizationLoginConnection(eq("employee"), eq("SAML_AUTHENTICATION_DENIED"),
                eq("org"), eq("target"), eq(null), eq(false), detail.capture());
        assertThat(detail.getValue()).contains("target-revision", "ORIGINAL_ACCOUNT_PROOF").doesNotContain(issuer, subject, "cookie");
        assertThat(request.getSession().getAttribute("platformPrincipal")).isSameAs(original);
    }

    @Test
    void acceptsExplicitAuthorizedPartyMatchingTheOriginalClient() {
        var claims = new JWTClaimsSet.Builder(claims(ISSUER, SUBJECT, NOW.getEpochSecond()))
                .claim("azp", CLIENT_ID).build();

        assertThat(finishWith(claims).source()).isEqualTo(source);
    }

    static Stream<Arguments> invalidIssuanceOrParty() {
        return Stream.of(Arguments.of(null, CLIENT_ID),
                Arguments.of(Date.from(NOW.minusSeconds(1)), CLIENT_ID),
                Arguments.of(Date.from(NOW.plusSeconds(1)), CLIENT_ID),
                Arguments.of(Date.from(NOW), "another-client"));
    }

    @ParameterizedTest
    @MethodSource("invalidIssuanceOrParty")
    void rejectsMissingOrInconsistentIssuanceAndConflictingPartyEvenForSingleAudience(Date issued, String party) {
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject(SUBJECT).audience(CLIENT_ID)
                .claim("auth_time", NOW.getEpochSecond()).issueTime(issued).claim("azp", party).build();

        assertThatThrownBy(() -> finishWith(claims)).isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(local);
    }

    @Test
    void proofRemainsBoundToSessionUserTargetMembershipAndItsOriginalDeadline() {
        Proof proof = finishWith(claims(ISSUER, SUBJECT, NOW.getEpochSecond()));
        assertThatThrownBy(() -> proofs.requireCurrent(proof, "org", "other", "target-revision", request))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> proofs.requireCurrent(proof, "org", "target", "newer", request))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> proofs.requireCurrent(proof, "org", "target", "target-revision", browser("employee")))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> proofs.requireCurrent(proof, "org", "target", "target-revision", browser("other")))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> serviceAt(CHALLENGE.plusSeconds(300)).requireCurrent(proof, "org", "target", "target-revision", request))
                .isInstanceOf(DomainBadRequestException.class);
        when(query.activeMember("org", "employee")).thenReturn(Optional.of(new Member("member", 8, 2)));
        assertThatThrownBy(() -> proofs.requireCurrent(proof, "org", "target", "target-revision", request))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void checksTheExactOriginalBindingAndConnectionAgainAtConfirmation() {
        Proof proof = finishWith(claims(ISSUER, SUBJECT, NOW.getEpochSecond()));
        var resumed = new Source("source", "source-revision", 7, "identity");
        when(query.currentOidc(actor.sessionHash(), "org", "employee", member))
                .thenReturn(Optional.of(new OidcIdentity(resumed, "public-handle", ISSUER, SUBJECT)), Optional.empty());
        assertThatThrownBy(() -> proofs.requireCurrent(proof, "org", "target", "target-revision", request))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> proofs.requireCurrent(proof, "org", "target", "target-revision", request))
                .isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(local);
    }

    @Test
    void revokedOriginCannotStartAChallengeOrDowngradeToPassword() {
        when(query.currentOidc(actor.sessionHash(), "org", "employee", member)).thenReturn(Optional.empty());
        assertThat(proofs.canUseOidc("org", request)).isFalse();
        assertThatThrownBy(() -> proofs.startOidc("org", "target", "target-revision", null, request))
                .isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(transactions, callbacks, local);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"dingtalk", "wecom", "gateway", "feishu"})
    void deniedOidcEvidenceUsesTheOriginalTrustedTargetForAuditAndRedirect(String provider) {
        when(query.targetAdapter("org", "target")).thenReturn(Optional.of(provider));
        assertThatThrownBy(() -> finishWith(claims(ISSUER, "different-employee", NOW.getEpochSecond())))
                .isInstanceOfSatisfying(SamlOriginalAccountProofService.TargetProofRejected.class,
                        rejected -> assertThat(rejected.provider()).isEqualTo(provider));
        verify(audit).recordOrganizationLoginConnection(eq("employee"),
                eq(provider.toUpperCase(java.util.Locale.ROOT) + "_AUTHENTICATION_DENIED"),
                eq("org"), eq("target"), eq(null), eq(false), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void passwordMustBeVerifiedForTheOriginalSessionAccount() {
        when(local.canReauthenticate("employee")).thenReturn(true);
        var proof = proofs.provePassword("org", "target", "target-revision", "correct", request);
        assertThat(proof.method()).isEqualTo(SamlOriginalAccountProofService.Method.PASSWORD);
        verify(local).reauthenticate("employee", "correct");
        org.mockito.Mockito.doThrow(new AuthFlowException(HttpStatus.UNAUTHORIZED, "error.auth.invalidCredentials"))
                .when(local).reauthenticate("employee", "wrong");
        assertThatThrownBy(() -> proofs.provePassword("org", "target", "target-revision", "wrong", request))
                .isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(transactions, callbacks);
    }

    private Proof finishWith(JWTClaimsSet claims) {
        serviceAt(CHALLENGE).startOidc("org", "target", "target-revision", NOW.minusSeconds(300), request);
        var capture = ArgumentCaptor.forClass(OidcChallenge.class);
        verify(transactions).startOriginalProof(eq("public-handle"), capture.capture());
        var transaction = new EnterpriseLoginTransaction("state", "public-handle", "source", "org", "source-revision",
                "nonce", "verifier", "cookie", "https://hub.example.test/callback", "/", null, capture.getValue());
        when(transactions.consumeOriginalProof("state", "cookie", "public-handle", actor)).thenReturn(transaction);
        when(callbacks.verifyCallback(transaction, "public-handle", "state", "code"))
                .thenReturn(new EnterpriseLoginCallbackService.VerifiedCallback(
                        new OidcConnectionConfiguration(ISSUER, CLIENT_ID), null, null, claims));
        return proofs.finishOidc("public-handle", "state", "code", "cookie", request);
    }

    private static JWTClaimsSet claims(String issuer, String subject, Object authenticationTime) {
        return new JWTClaimsSet.Builder().issuer(issuer).subject(subject).audience(CLIENT_ID)
                .issueTime(Date.from(NOW)).claim("auth_time", authenticationTime).build();
    }

    private SamlOriginalAccountProofService serviceAt(Instant time) {
        return new SamlOriginalAccountProofService(query, transactions, callbacks, rollout, local,
                Clock.fixed(time, ZoneOffset.UTC), audit, requestIds);
    }

    private static MockHttpServletRequest browser(String userId) {
        var principal = new PlatformPrincipal(userId, "Employee", null, null, "enterprise-oidc:source", Set.of("USER"));
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("platformPrincipal", principal);
        request.setUserPrincipal(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        return request;
    }
}
