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

/** Employee-owned DingTalk binding after fresh local or original OIDC proof. */
@Service
public class DingTalkSelfLinkService {
    private final EnterpriseIdentityRolloutProperties rollout;
    private final IdentityCoreActivation identityCore;
    private final LocalAuthService localAuth;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final LoginConnectionRepository connections;
    private final DingTalkLoginStartService transactions;
    private final OrganizationQueryRepository queries;
    private final SamlOriginalAccountProofService originalProofs;
    private final Clock clock;

    public DingTalkSelfLinkService(
            EnterpriseIdentityRolloutProperties rollout,
            IdentityCoreActivation identityCore,
            LocalAuthService localAuth,
            OrganizationRepository organizations,
            OrganizationMembershipRepository memberships,
            LoginConnectionRepository connections,
            DingTalkLoginStartService transactions,
            OrganizationQueryRepository queries,
            SamlOriginalAccountProofService originalProofs,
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
        this.originalProofs = originalProofs;
        this.clock = clock;
    }

    LinkAvailability discoverForActiveMemberships(String userId, List<String> organizationIds) {
        var candidates = organizationIds.stream().filter(rollout.getOrganizationAllowlist()::contains).toList();
        if (!rollout.isOidcSelfLinkEnabled() || !rollout.isOidcLoginEnabled() || candidates.isEmpty()) {
            return new LinkAvailability(Set.of(), Set.of());
        }
        var states = queries.findConnectionAvailability(userId, candidates, LoginConnection.DINGTALK_ADAPTER_KEY);
        var linked = states.stream().filter(OrganizationQueryRepository.OidcConnectionAvailability::linked)
                .map(OrganizationQueryRepository.OidcConnectionAvailability::organizationId)
                .collect(Collectors.toUnmodifiableSet());
        var eligible = states.stream().filter(OrganizationQueryRepository.OidcConnectionAvailability::available)
                .map(OrganizationQueryRepository.OidcConnectionAvailability::organizationId).distinct()
                .filter(this::isRolloutEnabled).collect(Collectors.toUnmodifiableSet());
        return new LinkAvailability(linked, eligible);
    }

    public OrganizationOidcLinkOptionsResponse options(String organizationId, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (eligibleMembership(organizationId, actor.userId()).isEmpty()) {
            return new OrganizationOidcLinkOptionsResponse(List.of());
        }
        var available = queries.findConnectionAvailability(actor.userId(), List.of(organizationId),
                        LoginConnection.DINGTALK_ADAPTER_KEY).stream()
                .filter(OrganizationQueryRepository.OidcConnectionAvailability::available)
                .map(connection -> new OrganizationOidcLinkOptionsResponse.Connection(
                        connection.publicHandle(), connection.displayName()))
                .toList();
        return new OrganizationOidcLinkOptionsResponse(available);
    }

    public DingTalkLoginStartService.StartResult start(String organizationId, String publicHandle,
                                                       String password, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var membership = eligibleMembership(organizationId, actor.userId())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        var connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .filter(DingTalkSelfLinkService::isActiveDingTalk)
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

    public EnterpriseLoginStartService.StartResult startOidc(String organizationId, String publicHandle,
                                                             HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        eligibleMembership(organizationId, actor.userId())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        var connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .filter(DingTalkSelfLinkService::isActiveDingTalk)
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        if (!originalProofs.canUseOidc(organizationId, request)) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        return originalProofs.startOidc(organizationId, connection.getId(), connection.getActiveRevisionId(),
                null, request);
    }

    public boolean isDingTalkTarget(SamlOriginalAccountProofService.Proof proof) {
        return proof != null && connections.findByOrganizationIdAndId(
                        proof.organizationId(), proof.targetConnectionId())
                .filter(DingTalkSelfLinkService::isActiveDingTalk)
                .filter(item -> proof.targetRevisionId().equals(item.getActiveRevisionId()))
                .isPresent();
    }

    public String publicHandle(SamlOriginalAccountProofService.Proof proof) {
        return connections.findByOrganizationIdAndId(proof.organizationId(), proof.targetConnectionId())
                .filter(DingTalkSelfLinkService::isActiveDingTalk)
                .map(LoginConnection::getPublicHandle)
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
    }

    public DingTalkLoginStartService.StartResult startAfterOidcProof(SamlOriginalAccountProofService.Proof proof,
                                                                     HttpServletRequest request) {
        var connection = connections.findByOrganizationIdAndId(proof.organizationId(), proof.targetConnectionId())
                .filter(DingTalkSelfLinkService::isActiveDingTalk)
                .filter(item -> proof.targetRevisionId().equals(item.getActiveRevisionId()))
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        originalProofs.requireCurrent(proof, proof.organizationId(), proof.targetConnectionId(),
                proof.targetRevisionId(), request);
        return transactions.startSelfLink(connection.getPublicHandle(), proof.organizationId(),
                proof.targetRevisionId(), proof.actor());
    }

    public void requireProof(String organizationId, OrganizationOidcSelfLinkService.ActorProof proof,
                             HttpServletRequest request) {
        if (proof == null) {
            return;
        }
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (!proof.userId().equals(actor.userId()) || !proof.sessionHash().equals(actor.sessionHash())
                || !clock.instant().isBefore(proof.expiresAt())) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        eligibleMembership(organizationId, actor.userId())
                .filter(member -> proof.membershipId().equals(member.getId()))
                .filter(member -> proof.membershipAuthorityVersion() == member.getAuthorityVersion())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
    }

    private Optional<OrganizationMembership> eligibleMembership(String organizationId, String userId) {
        if (!isRolloutEnabled(organizationId)) {
            return Optional.empty();
        }
        return organizations.findById(organizationId)
                .filter(organization -> organization.getStatus() == OrganizationStatus.ACTIVE)
                .flatMap(organization -> memberships.findCurrentByOrganizationIdAndUserId(organizationId, userId))
                .filter(member -> member.getStatus() == OrganizationMembershipStatus.ACTIVE);
    }

    private boolean isRolloutEnabled(String organizationId) {
        return rollout.isOidcSelfLinkEnabled() && rollout.isOidcLoginEnabled()
                && rollout.getOrganizationAllowlist().contains(organizationId)
                && identityCore.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE;
    }

    private static boolean isActiveDingTalk(LoginConnection connection) {
        return connection.getStatus() == LoginConnectionStatus.ACTIVE
                && connection.getActiveRevisionId() != null
                && connection.isDingtalk();
    }

    record LinkAvailability(Set<String> linked, Set<String> linkable) {}
}
