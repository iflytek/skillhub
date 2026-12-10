package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.dto.OrganizationOidcLinkOptionsResponse;
import com.iflytek.skillhub.repository.OrganizationQueryRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Employee-owned Feishu binding after fresh local proof. */
@Service
public class FeishuSelfLinkService {
    private final EnterpriseIdentityRolloutProperties rollout;
    private final IdentityCoreActivation identityCore;
    private final LocalAuthService localAuth;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final LoginConnectionRepository connections;
    private final FeishuLoginStartService transactions;
    private final OrganizationQueryRepository queries;
    private final OrganizationOidcSelfLinkService oidcSelfLinks;
    private final Clock clock;

    public FeishuSelfLinkService(
            EnterpriseIdentityRolloutProperties rollout,
            IdentityCoreActivation identityCore,
            LocalAuthService localAuth,
            OrganizationRepository organizations,
            OrganizationMembershipRepository memberships,
            LoginConnectionRepository connections,
            FeishuLoginStartService transactions,
            OrganizationQueryRepository queries,
            OrganizationOidcSelfLinkService oidcSelfLinks,
            Clock clock
    ) {
        this.rollout = rollout;
        this.identityCore = identityCore;
        this.localAuth = localAuth;
        this.organizations = organizations;
        this.memberships = memberships;
        this.connections = connections;
        this.transactions = transactions;
        this.queries = queries;
        this.oidcSelfLinks = oidcSelfLinks;
        this.clock = clock;
    }

    LinkAvailability discoverForActiveMemberships(String userId, List<String> organizationIds) {
        var candidates = organizationIds.stream().filter(rollout.getOrganizationAllowlist()::contains).toList();
        if (!rollout.isOidcSelfLinkEnabled() || !rollout.isOidcLoginEnabled() || candidates.isEmpty()) {
            return new LinkAvailability(Set.of(), Set.of());
        }
        var states = queries.findConnectionAvailability(userId, candidates, LoginConnection.FEISHU_ADAPTER_KEY);
        var linked = states.stream().filter(OrganizationQueryRepository.OidcConnectionAvailability::linked)
                .map(OrganizationQueryRepository.OidcConnectionAvailability::organizationId)
                .collect(Collectors.toUnmodifiableSet());
        var eligible = states.stream().filter(OrganizationQueryRepository.OidcConnectionAvailability::available)
                .map(OrganizationQueryRepository.OidcConnectionAvailability::organizationId).distinct()
                .filter(this::isRolloutEnabled).collect(Collectors.toUnmodifiableSet());
        var linkable = !eligible.isEmpty() && localAuth.canReauthenticate(userId) ? eligible : Set.<String>of();
        return new LinkAvailability(linked, linkable);
    }

    public OrganizationOidcLinkOptionsResponse options(String organizationId, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (eligibleMembership(organizationId, actor.userId()).isEmpty()) {
            return new OrganizationOidcLinkOptionsResponse(List.of());
        }
        var available = queries.findConnectionAvailability(actor.userId(), List.of(organizationId),
                        LoginConnection.FEISHU_ADAPTER_KEY).stream()
                .filter(OrganizationQueryRepository.OidcConnectionAvailability::available)
                .map(connection -> new OrganizationOidcLinkOptionsResponse.Connection(
                        connection.publicHandle(), connection.displayName()))
                .toList();
        return new OrganizationOidcLinkOptionsResponse(available);
    }

    public FeishuLoginStartService.StartResult start(String organizationId, String publicHandle,
                                                    String password, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var membership = eligibleMembership(organizationId, actor.userId())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        var connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .filter(FeishuSelfLinkService::isActiveFeishu)
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        try {
            localAuth.reauthenticate(actor.userId(), password);
        } catch (AuthFlowException rejected) {
            if (rejected.getStatus() == HttpStatus.UNAUTHORIZED) {
                throw new DomainBadRequestException("error.auth.enterprise.linkPasswordInvalid");
            }
            throw rejected;
        }
        var verifiedActor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (!actor.equals(verifiedActor)) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        var proof = new OrganizationOidcSelfLinkService.ActorProof(actor.userId(), membership.getId(),
                membership.getAuthorityVersion(), actor.sessionHash(), clock.instant());
        return transactions.startSelfLink(publicHandle, organizationId, connection.getActiveRevisionId(), proof);
    }

    void requireProof(String organizationId, OrganizationOidcSelfLinkService.ActorProof proof,
                      HttpServletRequest request) {
        oidcSelfLinks.requireProof(organizationId, proof, request);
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

    private static boolean isActiveFeishu(LoginConnection connection) {
        return connection.getStatus() == LoginConnectionStatus.ACTIVE
                && connection.getActiveRevisionId() != null
                && connection.isFeishu();
    }

    record LinkAvailability(Set<String> linked, Set<String> linkable) {}
}
