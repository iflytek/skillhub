package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.requireBrowserActor;
import static com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.unavailable;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.Member;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.OidcIdentity;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.Source;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.BrowserActor;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.HttpServletRequest;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Proves ownership of the existing browser account before it can acquire a second sign-in method. */
@Service
public class SamlOriginalAccountProofService {
    private final SamlOriginalAccountQueryRepository authorities;
    private final EnterpriseLoginStartService transactions;
    private final EnterpriseLoginCallbackService callbacks;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final LocalAuthService local;
    private final Clock clock;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;

    public SamlOriginalAccountProofService(SamlOriginalAccountQueryRepository authorities,
                                           EnterpriseLoginStartService transactions,
                                           EnterpriseLoginCallbackService callbacks,
                                           EnterpriseIdentityRolloutProperties rollout,
                                           LocalAuthService local, Clock clock, AuditLogService audit,
                                           RequestIdAccessor requestIds) {
        this.authorities = authorities;
        this.transactions = transactions;
        this.callbacks = callbacks;
        this.rollout = rollout;
        this.local = local;
        this.clock = clock;
        this.audit = audit;
        this.requestIds = requestIds;
    }

    public boolean canUsePassword(String userId) {
        return local.canReauthenticate(userId);
    }

    public boolean canUseOidc(String organizationId, HttpServletRequest request) {
        var actor = requireBrowserActor(request);
        return authorities.activeMember(organizationId, actor.userId())
                .flatMap(member -> oidcAuthority(organizationId, actor, member, request)).isPresent();
    }

    public Proof provePassword(String organizationId, String targetConnectionId, String targetRevisionId,
                               String password, HttpServletRequest request) {
        var actor = requireBrowserActor(request);
        var member = requireMember(organizationId, actor);
        try {
            local.reauthenticate(actor.userId(), password);
        } catch (AuthFlowException rejected) {
            recordDenial(actor.userId(), organizationId, targetConnectionId, targetRevisionId, Method.PASSWORD);
            if (rejected.getStatus() == HttpStatus.UNAUTHORIZED) {
                throw new DomainBadRequestException("error.auth.enterprise.linkPasswordInvalid");
            }
            throw rejected;
        }
        var binding = binding(organizationId, targetConnectionId, targetRevisionId, null, actor, member);
        var proof = new Proof(binding, Method.PASSWORD, null);
        requireCurrent(proof, organizationId, targetConnectionId, targetRevisionId, request);
        return proof;
    }

    public EnterpriseLoginStartService.StartResult startOidc(String organizationId, String targetConnectionId,
                                                             String targetRevisionId, Instant targetRevokedAt,
                                                             HttpServletRequest request) {
        var actor = requireBrowserActor(request);
        var member = requireMember(organizationId, actor);
        var identity = oidcAuthority(organizationId, actor, member, request)
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        var binding = binding(organizationId, targetConnectionId, targetRevisionId, targetRevokedAt, actor, member);
        return transactions.startOriginalProof(identity.publicHandle(), new OidcChallenge(binding, identity.source()));
    }

    public Proof finishOidc(String publicHandle, String state, String code, String cookie, HttpServletRequest request) {
        var actor = requireBrowserActor(request);
        var transaction = transactions.consumeOriginalProof(state, cookie, publicHandle, actor);
        try {
            return verifyOriginal(transaction, publicHandle, state, code, actor, request);
        } catch (RuntimeException rejected) {
            var binding = transaction.originalProof().binding();
            String target = recordDenial(actor.userId(), binding.organizationId(), binding.targetConnectionId(),
                    binding.targetRevisionId(), Method.OIDC);
            if (!"saml".equals(target)) throw new TargetProofRejected(target);
            throw rejected;
        }
    }

    public static final class TargetProofRejected extends DomainBadRequestException {
        private final String provider;

        private TargetProofRejected(String provider) {
            super("error.auth.enterprise.linkUnavailable");
            this.provider = provider;
        }

        public String provider() { return provider; }
    }

    private String recordDenial(String userId, String organizationId, String targetId, String revisionId, Method method) {
        String provider = authorities.targetAdapter(organizationId, targetId)
                .filter(key -> switch (key) {
                    case "saml", "feishu", "dingtalk", "wecom", "gateway" -> true;
                    default -> false;
                }).orElse("enterprise");
        var detail = JsonNodeFactory.instance.objectNode().put("revisionId", revisionId).put("purpose", "SELF_LINK")
                .put("category", "ORIGINAL_ACCOUNT_PROOF").put("method", method.name());
        String action = provider.toUpperCase(java.util.Locale.ROOT) + "_AUTHENTICATION_DENIED";
        audit.recordOrganizationLoginConnection(userId, action, organizationId, targetId,
                requestIds.current(), false, detail.toString());
        return provider;
    }

    private Proof verifyOriginal(EnterpriseLoginStartService.EnterpriseLoginTransaction transaction, String publicHandle,
                                 String state, String code, BrowserActor actor, HttpServletRequest request) {
        var challenge = transaction.originalProof();
        var binding = challenge.binding();
        var member = requireCurrentMember(binding, actor);
        var identity = requireSource(binding.organizationId(), actor, member, challenge.source(), request);
        if (!identity.publicHandle().equals(publicHandle) || !identity.source().connectionId().equals(transaction.connectionId())
                || !binding.organizationId().equals(transaction.organizationId())
                || !identity.source().revisionId().equals(transaction.revisionId())) {
            throw unavailable();
        }
        // verifyCallback performs the ordinary code exchange and signature, audience, issuer and nonce checks.
        var exchange = callbacks.verifyCallback(transaction, publicHandle, state, code);
        var claims = exchange.idToken();
        if (!identity.issuer().equals(claims.getIssuer()) || !identity.subject().equals(claims.getSubject())
                || (claims.getClaims().containsKey("azp") && !exchange.configuration().clientId().equals(claims.getClaim("azp")))
                || !freshAuthentication(claims, binding.actor(), clock.instant())) {
            throw unavailable();
        }
        return new Proof(binding, Method.OIDC, identity.source());
    }

    public void requireCurrent(Proof proof, String organizationId, String targetConnectionId, String targetRevisionId,
                               HttpServletRequest request) {
        if (proof == null || !organizationId.equals(proof.organizationId())
                || !targetConnectionId.equals(proof.targetConnectionId()) || !targetRevisionId.equals(proof.targetRevisionId())) {
            throw unavailable();
        }
        var actor = requireBrowserActor(request);
        var member = requireCurrentMember(proof.binding(), actor);
        if (proof.method() == Method.OIDC) {
            requireSource(organizationId, actor, member, proof.source(), request);
        } else if (proof.method() != Method.PASSWORD || proof.source() != null || !canUsePassword(actor.userId())) {
            throw unavailable();
        }
    }

    private Binding binding(String organizationId, String targetConnectionId, String targetRevisionId,
                            Instant targetRevokedAt, BrowserActor actor, Member member) {
        return new Binding(organizationId, targetConnectionId, targetRevisionId, targetRevokedAt, member.organizationVersion(),
                new ActorProof(actor.userId(), member.id(), member.version(), actor.sessionHash(), clock.instant()));
    }

    private Member requireMember(String organizationId, BrowserActor actor) {
        return authorities.activeMember(organizationId, actor.userId()).orElseThrow(OrganizationOidcSelfLinkService::unavailable);
    }

    private Member requireCurrentMember(Binding binding, BrowserActor actor) {
        var original = binding.actor();
        if (!original.userId().equals(actor.userId()) || !original.sessionHash().equals(actor.sessionHash())
                || !clock.instant().isBefore(original.expiresAt())) {
            throw unavailable();
        }
        var member = requireMember(binding.organizationId(), actor);
        if (!member.id().equals(original.membershipId()) || member.version() != original.membershipAuthorityVersion()
                || member.organizationVersion() != binding.organizationVersion()) {
            throw unavailable();
        }
        return member;
    }

    private OidcIdentity requireSource(String organizationId, BrowserActor actor, Member member, Source expected,
                                       HttpServletRequest request) {
        return oidcAuthority(organizationId, actor, member, request)
                .filter(identity -> identity.source().equals(expected)).orElseThrow(OrganizationOidcSelfLinkService::unavailable);
    }

    private Optional<OidcIdentity> oidcAuthority(String organizationId, BrowserActor actor, Member member,
                                                HttpServletRequest request) {
        if (!rollout.allowsOidcLogin(organizationId)) {
            return Optional.empty();
        }
        var session = request.getSession(false);
        var principal = (PlatformPrincipal) session.getAttribute("platformPrincipal");
        return authorities.currentOidc(actor.sessionHash(), organizationId, actor.userId(), member)
                .filter(identity -> ("enterprise-oidc:" + identity.source().connectionId()).equals(principal.oauthProvider()));
    }

    private static boolean freshAuthentication(JWTClaimsSet claims, ActorProof actor, Instant now) {
        try {
            Date authenticated = claims.getDateClaim("auth_time");
            Date issued = claims.getDateClaim("iat");
            // NumericDate cannot establish ordering within the second the challenge was created.
            return authenticated != null && issued != null
                    && authenticated.toInstant().getEpochSecond() > actor.issuedAt().getEpochSecond()
                    && !issued.before(authenticated) && !issued.toInstant().isAfter(now) && now.isBefore(actor.expiresAt());
        } catch (ParseException invalid) {
            return false;
        }
    }

    public enum Method { PASSWORD, OIDC }
    public record Binding(String organizationId, String targetConnectionId, String targetRevisionId,
                          Instant targetRevokedAt, long organizationVersion, ActorProof actor) {}
    public record OidcChallenge(Binding binding, Source source) {}
    /** Server-side evidence, carried only inside a one-time SAML binding transaction and confirmation. */
    public record Proof(Binding binding, Method method, Source source) {
        public ActorProof actor() { return binding.actor(); }
        public String organizationId() { return binding.organizationId(); }
        public String targetConnectionId() { return binding.targetConnectionId(); }
        public String targetRevisionId() { return binding.targetRevisionId(); }
    }
}
