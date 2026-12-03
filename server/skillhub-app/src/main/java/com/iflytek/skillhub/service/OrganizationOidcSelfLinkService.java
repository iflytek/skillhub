package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.dto.OrganizationOidcLinkOptionsResponse;
import com.iflytek.skillhub.repository.OrganizationQueryRepository;
import com.iflytek.skillhub.repository.OrganizationQueryRepository.OidcConnectionAvailability;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

/** Starts employee-owned binding and checks the original browser's fresh local proof. */
@Service
public class OrganizationOidcSelfLinkService {
    static final String ORGANIZATIONS_DESTINATION = "/dashboard/organizations";
    private static final Duration PROOF_LIFETIME = Duration.ofMinutes(5);
    private static final Duration AUTH_TIME_SKEW = Duration.ofSeconds(30);

    private final EnterpriseIdentityRolloutProperties rollout;
    private final IdentityCoreActivation identityCore;
    private final LocalAuthService localAuth;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final LoginConnectionRepository connections;
    private final EnterpriseLoginStartService transactions;
    private final OrganizationQueryRepository queries;
    private final Clock clock;

    public OrganizationOidcSelfLinkService(EnterpriseIdentityRolloutProperties rollout,
                                           IdentityCoreActivation identityCore,
                                           LocalAuthService localAuth,
                                           OrganizationRepository organizations,
                                           OrganizationMembershipRepository memberships,
                                           LoginConnectionRepository connections,
                                           EnterpriseLoginStartService transactions,
                                           OrganizationQueryRepository queries,
                                           Clock clock) {
        this.rollout = rollout;
        this.identityCore = identityCore;
        this.localAuth = localAuth;
        this.organizations = organizations;
        this.memberships = memberships;
        this.connections = connections;
        this.transactions = transactions;
        this.queries = queries;
        this.clock = clock;
    }

    LinkAvailability discoverForActiveMemberships(String userId, List<String> organizationIds) {
        var candidates = organizationIds.stream().filter(rollout.getOrganizationAllowlist()::contains).toList();
        if (!rollout.isOidcLoginEnabled() || candidates.isEmpty()) {
            return new LinkAvailability(Set.of(), Set.of());
        }
        var states = queries.findOidcConnectionAvailability(userId, candidates);
        var linked = states.stream().filter(OidcConnectionAvailability::linked)
                .map(OidcConnectionAvailability::organizationId).collect(Collectors.toUnmodifiableSet());
        var eligible = states.stream().filter(OidcConnectionAvailability::available)
                .map(OidcConnectionAvailability::organizationId).distinct().filter(this::isRolloutEnabled)
                .collect(Collectors.toUnmodifiableSet());
        var linkable = !eligible.isEmpty() && localAuth.canReauthenticate(userId) ? eligible : Set.<String>of();
        return new LinkAvailability(linked, linkable);
    }

    record LinkAvailability(Set<String> linked, Set<String> linkable) {}

    public OrganizationOidcLinkOptionsResponse options(String organizationId, HttpServletRequest request) {
        var actor = requireBrowserActor(request);
        if (eligibleMembership(organizationId, actor.userId()).isEmpty()) {
            return new OrganizationOidcLinkOptionsResponse(List.of());
        }
        var available = queries.findOidcConnectionAvailability(actor.userId(), List.of(organizationId)).stream()
                .filter(OidcConnectionAvailability::available)
                .map(connection -> new OrganizationOidcLinkOptionsResponse.Connection(
                        connection.publicHandle(), connection.displayName()))
                .toList();
        return new OrganizationOidcLinkOptionsResponse(available);
    }

    public EnterpriseLoginStartService.StartResult start(String organizationId, String publicHandle,
                                                        String password, HttpServletRequest request) {
        var actor = requireBrowserActor(request);
        var membership = eligibleMembership(organizationId, actor.userId())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        var connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .filter(OrganizationOidcSelfLinkService::isActiveOidc)
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        try {
            localAuth.reauthenticate(actor.userId(), password);
        } catch (AuthFlowException rejected) {
            if (rejected.getStatus() == HttpStatus.UNAUTHORIZED) {
                throw new DomainBadRequestException("error.auth.enterprise.linkPasswordInvalid");
            }
            throw rejected;
        }

        var verifiedActor = requireBrowserActor(request);
        if (!actor.equals(verifiedActor)) {
            throw unavailable();
        }
        var proof = new ActorProof(actor.userId(), membership.getId(), membership.getAuthorityVersion(),
                actor.sessionHash(), clock.instant());
        return transactions.startSelfLink(publicHandle, organizationId, connection.getActiveRevisionId(), proof);
    }

    void requireProof(String organizationId, ActorProof proof, HttpServletRequest request) {
        if (proof == null) {
            return;
        }
        var actor = requireBrowserActor(request);
        if (!proof.userId().equals(actor.userId()) || !proof.sessionHash().equals(actor.sessionHash())
                || !clock.instant().isBefore(proof.expiresAt())) {
            throw unavailable();
        }
        eligibleMembership(organizationId, actor.userId())
                .filter(member -> proof.membershipId().equals(member.getId()))
                .filter(member -> proof.membershipAuthorityVersion() == member.getAuthorityVersion())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
    }

    void requireFreshIdentity(JWTClaimsSet idToken, ActorProof proof) {
        if (proof == null) {
            return;
        }
        try {
            Date value = idToken.getDateClaim("auth_time");
            if (value != null && !value.toInstant().isBefore(proof.issuedAt().minus(AUTH_TIME_SKEW))
                    && !value.toInstant().isAfter(clock.instant().plus(AUTH_TIME_SKEW))) {
                return;
            }
        } catch (ParseException ignored) {
            throw unavailable();
        }
        throw unavailable();
    }

    private Optional<OrganizationMembership> eligibleMembership(String organizationId, String userId) {
        if (!isRolloutEnabled(organizationId)) {
            return Optional.empty();
        }
        return organizations.findById(organizationId)
                .filter(organization -> organization.getStatus() == OrganizationStatus.ACTIVE)
                .flatMap(organization -> memberships.findCurrentByOrganizationIdAndUserId(organizationId, userId))
                .filter(member -> member.getStatus() == OrganizationMembershipStatus.ACTIVE)
                .filter(member -> localAuth.canReauthenticate(userId));
    }

    private boolean isRolloutEnabled(String organizationId) {
        return rollout.isOidcSelfLinkEnabled() && rollout.isOidcLoginEnabled()
                && rollout.getOrganizationAllowlist().contains(organizationId)
                && identityCore.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE;
    }

    private static boolean isActiveOidc(LoginConnection connection) {
        return connection.getStatus() == LoginConnectionStatus.ACTIVE
                && connection.getActiveRevisionId() != null
                && LoginConnection.OIDC_ADAPTER_KEY.equals(connection.getAdapterKey());
    }

    private static BrowserActor requireBrowserActor(HttpServletRequest request) {
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null
                || !(request.getUserPrincipal() instanceof Authentication auth)
                || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof PlatformPrincipal principal)) {
            throw forbidden();
        }
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute("platformPrincipal") instanceof PlatformPrincipal sessionPrincipal)
                || !principal.userId().equals(sessionPrincipal.userId())) {
            throw forbidden();
        }
        return new BrowserActor(principal.userId(), sessionHash(session.getId()));
    }

    private static String sessionHash(String sessionId) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(sessionId.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    static DomainBadRequestException unavailable() {
        return new DomainBadRequestException("error.auth.enterprise.linkUnavailable");
    }

    private static DomainForbiddenException forbidden() {
        return new DomainForbiddenException("error.auth.enterprise.linkUnavailable");
    }

    private record BrowserActor(String userId, String sessionHash) {}

    /** Server-side only. The user ID comes from the authenticated session. */
    public record ActorProof(String userId, String membershipId, long membershipAuthorityVersion,
                             String sessionHash, Instant issuedAt) {
        Instant expiresAt() {
            return issuedAt.plus(PROOF_LIFETIME);
        }

        @Override
        public String toString() {
            return "ActorProof[REDACTED]";
        }
    }
}
