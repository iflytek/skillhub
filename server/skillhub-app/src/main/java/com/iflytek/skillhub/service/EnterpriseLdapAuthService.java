package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationFailure;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.rbac.PlatformRoleDefaults;
import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginService;
import com.iflytek.skillhub.auth.session.PlatformSessionService;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.security.AuthFailureThrottleService;
import com.iflytek.skillhub.service.EnterpriseLdapConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.BrowserActor;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EnterpriseLdapAuthService {
    private static final Logger log = LoggerFactory.getLogger(EnterpriseLdapAuthService.class);
    private static final Duration LINK_LIFETIME = Duration.ofMinutes(5);
    private static final String THROTTLE_CATEGORY = "enterprise-ldap";
    private static final String ATTEMPT_PREFIX = "skillhub:enterprise:ldap:self-link:";
    private final EnterpriseLdapConnectionService connections;
    private final LoginConnectionRepository connectionRows;
    private final LdapAccessProperties ldapAccess;
    private final LdapDirectoryClient directory;
    private final ObjectProvider<EnterpriseIdentityAssociationService> associations;
    private final ExternalIdentityRepository identities;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final UserAccountRepository accounts;
    private final UserRoleBindingRepository roles;
    private final PlatformSessionService sessions;
    private final IdentitySessionOriginService sessionOrigins;
    private final LocalAuthService localAuth;
    private final AuthFailureThrottleService throttle;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final SkillWebUrls webUrls;

    public EnterpriseLdapAuthService(EnterpriseLdapConnectionService connections, LoginConnectionRepository connectionRows,
                                     LdapAccessProperties ldapAccess, LdapDirectoryClient directory,
                                     ObjectProvider<EnterpriseIdentityAssociationService> associations,
                                     ExternalIdentityRepository identities, OrganizationRepository organizations,
                                     OrganizationMembershipRepository memberships, UserAccountRepository accounts,
                                     UserRoleBindingRepository roles, PlatformSessionService sessions,
                                     IdentitySessionOriginService sessionOrigins, LocalAuthService localAuth,
                                     AuthFailureThrottleService throttle, StringRedisTemplate redis,
                                     ObjectMapper mapper, PlatformTransactionManager transactionManager, Clock clock,
                                     SkillWebUrls webUrls) {
        this.connections = connections;
        this.connectionRows = connectionRows;
        this.ldapAccess = ldapAccess;
        this.directory = directory;
        this.associations = associations;
        this.identities = identities;
        this.organizations = organizations;
        this.memberships = memberships;
        this.accounts = accounts;
        this.roles = roles;
        this.sessions = sessions;
        this.sessionOrigins = sessionOrigins;
        this.localAuth = localAuth;
        this.throttle = throttle;
        this.redis = redis;
        this.mapper = mapper;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.webUrls = webUrls;
    }

    public String login(String handle, String username, String password, String returnTo, String clientIp,
                        HttpServletRequest request) {
        String identifier = handle + ":" + username;
        throttle.assertAllowed(THROTTLE_CATEGORY, identifier, clientIp);
        var associationService = associations.getIfAvailable();
        if (associationService == null) {
            throw loginUnavailable();
        }
        try {
            var active = connections.requireActive(handle);
            var identity = authenticate(active, username, password);
            var assertion = assertion(active, identity.subject(), identity.loginName(), identity.displayName(),
                    clock.instant());
            var association = associationService.associateLdapWithAuthorityCheck(
                    assertion, identity.email(), () -> connections.lockCurrent(active));
            throttle.resetIdentifier(THROTTLE_CATEGORY, identifier);
            issueSession(active, association, request);
        } catch (EnterpriseIdentityAssociationException rejected) {
            if (rejected.getFailure() == EnterpriseIdentityAssociationFailure.EXPLICIT_LINK_REQUIRED) {
                throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.enterprise.ldapLinkRequired");
            }
            throttle.recordFailure(THROTTLE_CATEGORY, identifier, clientIp);
            throw loginUnavailable();
        } catch (DomainNotFoundException | LdapDirectoryException unavailable) {
            throttle.recordFailure(THROTTLE_CATEGORY, identifier, clientIp);
            throw loginUnavailable();
        }
        return EnterpriseLoginReturnTarget.resolve(returnTo, webUrls.basePathOr(request.getContextPath()));
    }

    private void issueSession(ActiveConnection active, EnterpriseIdentityAssociation association,
                              HttpServletRequest request) {
        boolean[] sessionStarted = {false};
        try {
            transactions.executeWithoutResult(transaction -> {
                connections.lockCurrent(active);
                var organization = organizations.findById(active.organizationId()).orElseThrow(EnterpriseLdapAuthService::loginUnavailable);
                var account = accounts.findLockedFreshById(association.userId())
                        .filter(UserAccount::isActive)
                        .filter(candidate -> !candidate.isSystemAccount() && candidate.getMergedToUserId() == null)
                        .orElseThrow(EnterpriseLdapAuthService::loginUnavailable);
                var member = memberships.findByOrganizationIdAndId(active.organizationId(), association.membershipId())
                        .orElseThrow(EnterpriseLdapAuthService::loginUnavailable);
                if (!memberships.lockActiveAuthorityForRead(active.organizationId(), member.getId(), account.getId(),
                        member.getAuthorityVersion()) || identities.findByOrganizationIdAndId(active.organizationId(),
                        association.externalIdentityId()).filter(binding -> binding.isActive()
                                && active.connectionId().equals(binding.getConnectionId())
                                && account.getId().equals(binding.getUserId())).isEmpty()) {
                    throw loginUnavailable();
                }
                Set<String> platformRoles = new HashSet<>();
                roles.findByUserId(account.getId()).forEach(role -> platformRoles.add(role.getRole().getCode()));
                var principal = new PlatformPrincipal(account.getId(), account.getDisplayName(), account.getEmail(),
                        account.getAvatarUrl(), IdentitySessionOriginService.LDAP_PROVIDER_PREFIX + active.connectionId(),
                        PlatformRoleDefaults.withDefaultUserRole(platformRoles));
                sessionStarted[0] = true;
                sessions.establishSession(principal, request);
                var session = request.getSession();
                session.setAttribute("enterprise.organizationId", active.organizationId());
                session.setAttribute("enterprise.membershipId", member.getId());
                session.setAttribute("enterprise.connectionId", active.connectionId());
                sessionOrigins.recordLdap(session.getId(), account.getId(), organization, member,
                        active.connectionId(), active.revisionId(), association);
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

    public List<LinkOption> linkOptions(String organizationId, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (eligibleMembership(organizationId, actor.userId()).isEmpty()) {
            return List.of();
        }
        return connectionRows.findByOrganizationIdAndStatusOrderByDisplayNameAsc(organizationId, LoginConnectionStatus.ACTIVE)
                .stream().filter(connection -> LoginConnection.LDAP_ADAPTER_KEY.equals(connection.getAdapterKey()))
                .filter(connection -> !identities.existsByOrganizationIdAndUserIdAndConnectionId(
                        organizationId, actor.userId(), connection.getId()))
                .flatMap(connection -> {
                    try {
                        var active = connections.requireActive(organizationId, connection.getId());
                        return Stream.of(new LinkOption(active.connectionId(), active.displayName()));
                    } catch (DomainNotFoundException unavailable) {
                        return Stream.empty();
                    }
                }).toList();
    }

    public PreparedLink prepareLink(String organizationId, String connectionId, String username, String password,
                                    String currentPassword, String clientIp, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var eligibility = eligibleMembership(organizationId, actor.userId())
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        ActiveConnection active;
        try {
            active = connections.requireActive(organizationId, connectionId);
        } catch (DomainNotFoundException unavailable) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        String identifier = active.publicHandle() + ":" + username;
        throttle.assertAllowed(THROTTLE_CATEGORY, identifier, clientIp);
        try {
            reauthenticate(actor.userId(), currentPassword);
            Instant issuedAt = clock.instant();
            var identity = authenticate(active, username, password);
            throttle.resetIdentifier(THROTTLE_CATEGORY, identifier);
            if (!actor.equals(OrganizationOidcSelfLinkService.requireBrowserActor(request))) {
                throw OrganizationOidcSelfLinkService.unavailable();
            }
            String accountName = safeLabel(identity.loginName()).orElseGet(() -> safeLabel(identity.displayName())
                    .orElseThrow(OrganizationOidcSelfLinkService::unavailable));
            var member = eligibility.member();
            var state = new PendingLink(active.revisionId(), active.secretVersion(), actor.userId(), member.getId(),
                    member.getAuthorityVersion(), eligibility.organizationVersion(), identity.subject(), issuedAt);
            String attempt = UUID.randomUUID().toString();
            redis.opsForValue().set(attemptKey(attempt, actor, organizationId, connectionId),
                    mapper.writeValueAsString(state), LINK_LIFETIME);
            return new PreparedLink(attempt, accountName);
        } catch (LdapDirectoryException invalidIdentity) {
            throttle.recordFailure(THROTTLE_CATEGORY, identifier, clientIp);
            throw OrganizationOidcSelfLinkService.unavailable();
        } catch (DomainNotFoundException | JsonProcessingException unavailable) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
    }

    public void confirmLink(String organizationId, String connectionId, String attempt, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var pending = consume(attempt, actor, organizationId, connectionId);
        var associationService = associations.getIfAvailable();
        if (associationService == null) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        try {
            var active = connections.requireActive(organizationId, connectionId);
            if (!active.revisionId().equals(pending.revisionId()) || active.secretVersion() != pending.secretVersion()) {
                throw OrganizationOidcSelfLinkService.unavailable();
            }
            var assertion = assertion(active, pending.subject(), null, null, pending.issuedAt());
            associationService.linkVerifiedActor(assertion, actor.userId(), pending.membershipId(),
                    pending.membershipVersion(), pending.issuedAt().plus(LINK_LIFETIME), () -> {
                        connections.lockCurrent(active);
                        if (!actor.equals(OrganizationOidcSelfLinkService.requireBrowserActor(request))
                                || eligibleMembership(organizationId, actor.userId())
                                        .filter(proof -> proof.organizationVersion() == pending.organizationVersion())
                                        .isEmpty()) {
                            throw OrganizationOidcSelfLinkService.unavailable();
                        }
                    });
        } catch (DomainNotFoundException | EnterpriseIdentityAssociationException rejected) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
    }

    public void cancelLink(String organizationId, String connectionId, String attempt, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        consume(attempt, actor, organizationId, connectionId);
    }

    private PendingLink consume(String attempt, BrowserActor actor, String organizationId, String connectionId) {
        var serialized = redis.opsForValue().getAndDelete(attemptKey(attempt, actor, organizationId, connectionId));
        if (serialized == null) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        try {
            var pending = mapper.readValue(serialized, PendingLink.class);
            if (!actor.userId().equals(pending.userId()) || !clock.instant().isBefore(pending.issuedAt().plus(LINK_LIFETIME))) {
                throw OrganizationOidcSelfLinkService.unavailable();
            }
            return pending;
        } catch (JsonProcessingException malformed) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
    }

    private static String attemptKey(String attempt, BrowserActor actor, String organizationId, String connectionId) {
        return ATTEMPT_PREFIX + actor.sessionHash() + ":" + actor.userId().length() + ":" + actor.userId()
                + ":" + organizationId.length() + ":" + organizationId
                + ":" + connectionId.length() + ":" + connectionId + ":" + attempt;
    }

    private Optional<LinkEligibility> eligibleMembership(String organizationId, String userId) {
        if (!ldapAccess.isSelfLinkEnabled() || associations.getIfAvailable() == null) {
            return Optional.empty();
        }
        return organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE && ldapAccess.allowsOrganization(org.getSlug()))
                .flatMap(org -> memberships.findCurrentByOrganizationIdAndUserId(organizationId, userId)
                        .filter(member -> member.getStatus() == OrganizationMembershipStatus.ACTIVE)
                        .filter(member -> localAuth.canReauthenticate(userId))
                        .map(member -> new LinkEligibility(member, org.getAuthorityVersion())));
    }

    private void reauthenticate(String userId, String currentPassword) {
        try {
            localAuth.reauthenticate(userId, currentPassword);
        } catch (AuthFlowException rejected) {
            if (rejected.getStatus() == HttpStatus.UNAUTHORIZED) {
                throw new DomainBadRequestException("error.auth.enterprise.linkPasswordInvalid");
            }
            throw rejected;
        }
    }

    private LdapDirectoryIdentity authenticate(ActiveConnection active, String username, String password) {
        try {
            return directory.authenticate(active.configuration(), connections.secret(active), username, password);
        } catch (LdapDirectoryException rejected) {
            log.debug("Enterprise LDAP authentication rejected reason={}", rejected.reason());
            throw rejected;
        }
    }

    private IdentityAssertion assertion(ActiveConnection active, String subject, String loginName,
                                        String displayName, Instant authenticatedAt) {
        var coordinate = connections.coordinate(active, subject);
        return new IdentityAssertion(coordinate.organizationId(), coordinate.connectionId(), coordinate.issuer(),
                coordinate.subject(), Optional.empty(), safeLabel(loginName), safeLabel(displayName),
                Optional.empty(), Set.of(new Assurance(IdentitySessionOriginService.LDAP_ASSURANCE)), authenticatedAt, Map.of());
    }

    private static Optional<String> safeLabel(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        StringBuilder safe = new StringBuilder();
        value.codePoints().filter(cp -> !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT)
                .limit(64).forEach(safe::appendCodePoint);
        return Optional.of(safe.toString().strip()).filter(label -> !label.isBlank());
    }

    private static AuthFlowException loginUnavailable() {
        return new AuthFlowException(HttpStatus.UNAUTHORIZED, "error.auth.enterprise.ldapLoginUnavailable");
    }

    public record PreparedLink(String attempt, String accountName) {}
    public record LinkOption(String connectionId, String displayName) {}
    private record PendingLink(String revisionId, long secretVersion, String userId, String membershipId,
                               long membershipVersion, long organizationVersion, String subject, Instant issuedAt) {}
    private record LinkEligibility(OrganizationMembership member, long organizationVersion) {}
}
