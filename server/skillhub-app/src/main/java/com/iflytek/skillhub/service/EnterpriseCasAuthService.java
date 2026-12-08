package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolClient;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.oauth.OAuthLoginRedirectSupport;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.rbac.PlatformRoleDefaults;
import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginService;
import com.iflytek.skillhub.auth.session.PlatformSessionService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.service.EnterpriseCasConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.CasLinkProof;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.CasScope;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.CasTransaction;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.PendingCas;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.Ticket;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/** Coordinates CAS browser proof, ticket verification, and explicit login or self-link confirmation. */
@Service
public class EnterpriseCasAuthService {
    private static final Logger log = LoggerFactory.getLogger(EnterpriseCasAuthService.class);
    private static final String ORGANIZATIONS = OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION;
    private static final Pattern DOT_SEGMENT = Pattern.compile("(?:^|/)\\.{1,2}(?:/|$)");

    private final EnterpriseCasConnectionService connections;
    private final LoginConnectionRepository connectionRows;
    private final CasAccessProperties access;
    private final CasProtocolClient protocol;
    private final EnterpriseLoginConfirmationStore browserProofs;
    private final ObjectProvider<EnterpriseIdentityAssociationService> associations;
    private final ExternalIdentityRepository identities;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final UserAccountRepository accounts;
    private final UserRoleBindingRepository roles;
    private final PlatformSessionService sessions;
    private final IdentitySessionOriginService sessionOrigins;
    private final LocalAuthService localAuth;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public EnterpriseCasAuthService(EnterpriseCasConnectionService connections, LoginConnectionRepository connectionRows,
                                    CasAccessProperties access, CasProtocolClient protocol,
                                    EnterpriseLoginConfirmationStore browserProofs,
                                    ObjectProvider<EnterpriseIdentityAssociationService> associations,
                                    ExternalIdentityRepository identities, OrganizationRepository organizations,
                                    OrganizationMembershipRepository memberships, UserAccountRepository accounts,
                                    UserRoleBindingRepository roles, PlatformSessionService sessions,
                                    IdentitySessionOriginService sessionOrigins, LocalAuthService localAuth,
                                    PlatformTransactionManager transactionManager, Clock clock) {
        this.connections = connections;
        this.connectionRows = connectionRows;
        this.access = access;
        this.protocol = protocol;
        this.browserProofs = browserProofs;
        this.associations = associations;
        this.identities = identities;
        this.organizations = organizations;
        this.memberships = memberships;
        this.accounts = accounts;
        this.roles = roles;
        this.sessions = sessions;
        this.sessionOrigins = sessionOrigins;
        this.localAuth = localAuth;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public StartResult start(String publicHandle, String returnTo) {
        requireAssociations();
        return start(connections.requireActive(publicHandle), safeReturnTo(returnTo), null);
    }

    public List<CasSelfLinkOption> linkOptions(String organizationId, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (linkEligibility(organizationId, actor.userId()).isEmpty()) {
            return List.of();
        }
        return connectionRows.findByOrganizationIdAndStatusOrderByDisplayNameAsc(organizationId, LoginConnectionStatus.ACTIVE)
                .stream().filter(connection -> LoginConnection.CAS_ADAPTER_KEY.equals(connection.getAdapterKey()))
                .filter(connection -> !identities.existsByOrganizationIdAndUserIdAndConnectionId(
                        organizationId, actor.userId(), connection.getId()))
                .flatMap(connection -> {
                    try {
                        var active = connections.requireActive(organizationId, connection.getId());
                        return Stream.of(new CasSelfLinkOption(active.connectionId(), active.displayName()));
                    } catch (DomainNotFoundException unavailable) {
                        return Stream.empty();
                    }
                }).toList();
    }

    public StartResult prepareLink(String organizationId, String connectionId, String currentPassword,
                                   HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var eligibility = linkEligibility(organizationId, actor.userId())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        var active = requireLinkConnection(organizationId, connectionId);
        reauthenticate(actor.userId(), currentPassword);

        var member = eligibility.membership();
        var proof = new CasLinkProof(new ActorProof(actor.userId(), member.getId(), member.getAuthorityVersion(),
                actor.sessionHash(), clock.instant()), eligibility.organizationVersion());
        requireLinkProof(organizationId, proof, request);
        try {
            return start(active, ORGANIZATIONS, proof);
        } catch (CasProtocolException rejected) {
            log.debug("Enterprise CAS authorization rejected reason={}", rejected.reason());
            throw unavailable();
        }
    }

    private StartResult start(ActiveConnection active, String returnTo, CasLinkProof proof) {
        URI callbackUri = access.callbackUri(active.publicHandle());
        var scope = new CasScope(active.organizationId(), active.connectionId(), active.revisionId(),
                active.publicHandle(), callbackUri.toString(), active.revokedAt());
        var ticket = browserProofs.newCasTicket(proof != null);
        String service = serviceUri(scope.callbackUri(), ticket.attempt());
        URI authorizationUri = protocol.loginUri(active.configuration(), service);
        browserProofs.saveCasTransaction(ticket, new CasTransaction(scope, service, returnTo, proof));
        return new StartResult(authorizationUri, callbackUri, ticket);
    }

    public CallbackResult callback(String publicHandle, String state, String ticket, String binding,
                                   HttpServletRequest request) {
        if (!CasProtocolClient.isServiceTicket(ticket)) {
            throw unavailable();
        }
        var transaction = browserProofs.readCasTransaction(state, binding);
        var scope = transaction.scope();
        if (!publicHandle.equals(scope.publicHandle())
                || !transaction.service().equals(serviceUri(scope.callbackUri(), state))) {
            throw unavailable();
        }
        var active = requireCurrent(scope);
        requireAssociations();
        requireLinkProof(scope.organizationId(), transaction.selfLink(), request);
        // The snapshot is immutable. Only the callback that deletes it can submit the Service Ticket.
        browserProofs.consumeCasTransaction(state, binding);

        CasProtocolClient.CasIdentity verified;
        try {
            verified = protocol.validate(active.configuration(), transaction.service(), ticket);
        } catch (CasProtocolException rejected) {
            log.debug("Enterprise CAS ticket validation rejected reason={}", rejected.reason());
            throw unavailable();
        }
        requireCurrent(scope);
        requireLinkProof(scope.organizationId(), transaction.selfLink(), request);
        var coordinate = connections.coordinate(active, verified.subject());
        String accountName = safeLabel(verified.principal());
        if (accountName == null) {
            throw unavailable();
        }
        var assertion = new IdentityAssertion(coordinate.organizationId(), coordinate.connectionId(), coordinate.issuer(),
                coordinate.subject(), Optional.empty(), Optional.of(accountName), Optional.empty(), Optional.empty(),
                Set.of(new Assurance(IdentitySessionOriginService.CAS_ASSURANCE)), clock.instant(), Map.of());
        var confirmation = browserProofs.saveCasConfirmation(new PendingCas(scope, transaction.returnTo(), assertion,
                accountName, transaction.selfLink() == null ? verified.email() : null, transaction.selfLink()));
        return new CallbackResult(URI.create(scope.callbackUri()), confirmation);
    }

    public Confirmation confirmation(String attempt, String binding, HttpServletRequest request) {
        var pending = browserProofs.readCasConfirmation(attempt, binding);
        requireCurrent(pending.scope());
        requireAssociations();
        String organizationId = pending.scope().organizationId();
        requireLinkProof(organizationId, pending.selfLink(), request);
        var organization = requireOrganization(organizationId);
        String platformAccountName = null;
        if (pending.selfLink() != null) {
            platformAccountName = accounts.findById(pending.selfLink().actor().userId())
                    .map(UserAccount::getDisplayName).map(EnterpriseCasAuthService::safeLabel).orElse(null);
        }
        return new Confirmation(organization.getDisplayName(), pending.accountName(), pending.selfLink() != null,
                platformAccountName);
    }

    public String confirm(String attempt, String binding, HttpServletRequest request) {
        var pending = browserProofs.readCasConfirmation(attempt, binding);
        var active = requireCurrent(pending.scope());
        var associationService = requireAssociations();
        requireLinkProof(active.organizationId(), pending.selfLink(), request);
        browserProofs.consumeCasConfirmation(attempt, binding);
        try {
            if (pending.selfLink() != null) {
                var proof = pending.selfLink().actor();
                associationService.linkVerifiedActor(pending.assertion(), proof.userId(), proof.membershipId(),
                        proof.membershipAuthorityVersion(), proof.expiresAt(), () -> {
                            connections.lockCurrent(active);
                            requireLinkProof(active.organizationId(), pending.selfLink(), request);
                        });
                return ORGANIZATIONS + "?casLink=linked";
            }
            var association = associationService.associateCasWithAuthorityCheck(pending.assertion(),
                    pending.assertedEmail(), () -> connections.lockCurrent(active));
            issueSession(active, association, request);
            return pending.returnTo();
        } catch (DomainNotFoundException | EnterpriseIdentityAssociationException rejected) {
            throw unavailable();
        }
    }

    public String cancel(String attempt, String binding, HttpServletRequest request) {
        var pending = browserProofs.readCasConfirmation(attempt, binding);
        requireCurrent(pending.scope());
        requireLinkProof(pending.scope().organizationId(), pending.selfLink(), request);
        browserProofs.consumeCasConfirmation(attempt, binding);
        if (pending.selfLink() != null) {
            return ORGANIZATIONS + "?casLink=restart";
        }
        return UriComponentsBuilder.fromPath("/login").queryParam("returnTo", "{returnTo}")
                .encode().buildAndExpand(pending.returnTo()).toUriString();
    }

    private void issueSession(ActiveConnection active, EnterpriseIdentityAssociation association,
                              HttpServletRequest request) {
        boolean[] sessionStarted = {false};
        try {
            transactions.executeWithoutResult(transaction -> {
                connections.lockCurrent(active);
                var organization = requireOrganization(active.organizationId());
                var account = accounts.findLockedFreshById(association.userId())
                        .filter(UserAccount::isActive)
                        .filter(user -> !user.isSystemAccount() && user.getMergedToUserId() == null)
                        .orElseThrow(EnterpriseCasAuthService::unavailable);
                var member = memberships.findByOrganizationIdAndId(active.organizationId(), association.membershipId())
                        .orElseThrow(EnterpriseCasAuthService::unavailable);
                if (!memberships.lockActiveAuthorityForRead(active.organizationId(), member.getId(), account.getId(),
                        member.getAuthorityVersion()) || identities.findByOrganizationIdAndId(active.organizationId(),
                        association.externalIdentityId()).filter(identity -> identity.isActive()
                                && active.connectionId().equals(identity.getConnectionId())
                                && account.getId().equals(identity.getUserId())).isEmpty()) {
                    throw unavailable();
                }
                Set<String> platformRoles = new HashSet<>();
                roles.findByUserId(account.getId()).forEach(role -> platformRoles.add(role.getRole().getCode()));
                var principal = new PlatformPrincipal(account.getId(), account.getDisplayName(), account.getEmail(),
                        account.getAvatarUrl(), IdentitySessionOriginService.CAS_PROVIDER_PREFIX + active.connectionId(),
                        PlatformRoleDefaults.withDefaultUserRole(platformRoles));
                sessionStarted[0] = true;
                sessions.establishSession(principal, request);
                var session = request.getSession();
                sessionOrigins.recordCas(session.getId(), account.getId(), organization, member, active.connectionId(),
                        association, active.revokedAt());
                session.setAttribute("enterprise.organizationId", active.organizationId());
                session.setAttribute("enterprise.membershipId", member.getId());
                session.setAttribute("enterprise.connectionId", active.connectionId());
            });
        } catch (RuntimeException failure) {
            if (sessionStarted[0]) {
                SecurityContextHolder.clearContext();
                var session = request.getSession(false);
                if (session != null) {
                    session.invalidate();
                }
            }
            throw failure;
        }
    }

    private void requireLinkProof(String organizationId, CasLinkProof proof, HttpServletRequest request) {
        if (proof == null) {
            return;
        }
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var original = proof.actor();
        if (!actor.userId().equals(original.userId()) || !actor.sessionHash().equals(original.sessionHash())
                || !clock.instant().isBefore(original.expiresAt())) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        linkEligibility(organizationId, actor.userId())
                .filter(eligible -> eligible.organizationVersion() == proof.organizationAuthorityVersion())
                .map(LinkEligibility::membership)
                .filter(member -> member.getId().equals(original.membershipId())
                        && member.getAuthorityVersion() == original.membershipAuthorityVersion())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
    }

    private Optional<LinkEligibility> linkEligibility(String organizationId, String userId) {
        if (!access.isSelfLinkEnabled() || associations.getIfAvailable() == null) {
            return Optional.empty();
        }
        return organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE && access.allowsOrganization(org.getSlug()))
                .flatMap(org -> memberships.findCurrentByOrganizationIdAndUserId(organizationId, userId)
                        .filter(member -> member.getStatus() == OrganizationMembershipStatus.ACTIVE)
                        .filter(member -> localAuth.canReauthenticate(userId))
                        .map(member -> new LinkEligibility(member, org.getAuthorityVersion())));
    }

    private void reauthenticate(String userId, String password) {
        try {
            localAuth.reauthenticate(userId, password);
        } catch (AuthFlowException rejected) {
            if (rejected.getStatus() == HttpStatus.UNAUTHORIZED) {
                throw new DomainBadRequestException("error.auth.enterprise.linkPasswordInvalid");
            }
            throw rejected;
        }
    }

    private ActiveConnection requireLinkConnection(String organizationId, String connectionId) {
        try {
            return connections.requireActive(organizationId, connectionId);
        } catch (DomainNotFoundException rejected) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
    }

    private ActiveConnection requireCurrent(CasScope scope) {
        try {
            var active = connections.requireActive(scope.publicHandle());
            if (!scope.organizationId().equals(active.organizationId()) || !scope.connectionId().equals(active.connectionId())
                    || !scope.revisionId().equals(active.revisionId()) || !Objects.equals(scope.revokedAt(), active.revokedAt())
                    || !scope.callbackUri().equals(access.callbackUri(active.publicHandle()).toString())) {
                throw unavailable();
            }
            return active;
        } catch (DomainNotFoundException | CasProtocolException rejected) {
            throw unavailable();
        }
    }

    private EnterpriseIdentityAssociationService requireAssociations() {
        var service = associations.getIfAvailable();
        if (service == null) {
            throw unavailable();
        }
        return service;
    }

    private Organization requireOrganization(String organizationId) {
        return organizations.findById(organizationId).filter(org -> org.getStatus() == OrganizationStatus.ACTIVE)
                .orElseThrow(EnterpriseCasAuthService::unavailable);
    }

    private static String serviceUri(String callbackUri, String state) {
        return callbackUri + "?state=" + state;
    }

    static String safeReturnTo(String candidate) {
        String target = OAuthLoginRedirectSupport.sanitizeReturnTo(candidate);
        if (target == null || target.length() > 2048) {
            return "/";
        }
        try {
            String path = URI.create(target).getPath();
            if (path != null && path.startsWith("/") && !path.startsWith("//") && path.indexOf('\\') < 0
                    && path.codePoints().noneMatch(Character::isISOControl) && !DOT_SEGMENT.matcher(path).find()) {
                return target;
            }
        } catch (IllegalArgumentException invalid) {
            return "/";
        }
        return "/";
    }

    private static String safeLabel(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder safe = new StringBuilder();
        value.codePoints().filter(cp -> !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT)
                .limit(128).forEach(safe::appendCodePoint);
        String label = safe.toString().strip();
        return label.isEmpty() ? null : label;
    }

    static DomainBadRequestException unavailable() {
        return new DomainBadRequestException("error.auth.enterprise.casUnavailable");
    }

    public record StartResult(URI authorizationUri, URI callbackUri, Ticket browserProof) {
        @Override
        public String toString() {
            return "StartResult[redacted]";
        }
    }

    public record CallbackResult(URI callbackUri, Ticket confirmation) {}
    public record CasSelfLinkOption(String connectionId, String displayName) {}
    public record Confirmation(String organizationName, String accountName, boolean linking, String platformAccountName) {}
    private record LinkEligibility(OrganizationMembership membership, long organizationVersion) {}
}
