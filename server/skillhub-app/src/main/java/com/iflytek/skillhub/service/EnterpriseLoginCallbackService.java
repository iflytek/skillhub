package com.iflytek.skillhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.oidc.OidcLoginProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationPolicySettings;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.federation.core.VerifiedEmail;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.rbac.PlatformRoleDefaults;
import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.auth.session.PlatformSessionService;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginService;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.PendingLogin;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.context.annotation.Lazy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.util.UriComponentsBuilder;

/** Verifies a callback before the user confirms the verified identity for SkillHub sign-in. */
@Service
public class EnterpriseLoginCallbackService {
    private final EnterpriseLoginStartService transactions;
    private final EnterpriseLoginConfirmationStore confirmations;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final LoginConnectionSecretReader secrets;
    private final OidcLoginProtocolClient oidc;
    private final ObjectProvider<EnterpriseIdentityAssociationService> associations;
    private final UserAccountRepository accounts;
    private final UserRoleBindingRepository roles;
    private final PlatformSessionService sessions;
    private final IdentitySessionOriginService sessionOrigins;
    private final OrganizationOidcSelfLinkService selfLinks;
    private final FeishuSelfLinkService feishuSelfLinks;
    private final WorkplaceLoginService workplace;
    private final DingTalkSelfLinkService dingtalkSelfLinks;
    private final DingTalkLoginAudit dingtalkAudit;
    private final IdentityCoreActivation activation;
    private final TransactionTemplate transactionTemplate;

    public EnterpriseLoginCallbackService(
            EnterpriseLoginStartService transactions,
            EnterpriseLoginConfirmationStore confirmations,
            LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations,
            OrganizationMembershipRepository memberships,
            EnterpriseIdentityRolloutProperties rollout,
            LoginConnectionSecretReader secrets,
            OidcLoginProtocolClient oidc,
            ObjectProvider<EnterpriseIdentityAssociationService> associations,
            UserAccountRepository accounts,
            UserRoleBindingRepository roles,
            PlatformSessionService sessions,
            IdentitySessionOriginService sessionOrigins,
            OrganizationOidcSelfLinkService selfLinks,
            @Lazy FeishuSelfLinkService feishuSelfLinks, @Lazy WorkplaceLoginService workplace,
            @Lazy DingTalkSelfLinkService dingtalkSelfLinks,
            DingTalkLoginAudit dingtalkAudit,
            IdentityCoreActivation activation,
            PlatformTransactionManager transactionManager
    ) {
        this.transactions = transactions;
        this.confirmations = confirmations;
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.memberships = memberships;
        this.rollout = rollout;
        this.secrets = secrets;
        this.oidc = oidc;
        this.associations = associations;
        this.accounts = accounts;
        this.roles = roles;
        this.sessions = sessions;
        this.sessionOrigins = sessionOrigins;
        this.selfLinks = selfLinks;
        this.feishuSelfLinks = feishuSelfLinks;
        this.workplace = workplace;
        this.dingtalkSelfLinks = dingtalkSelfLinks;
        this.dingtalkAudit = dingtalkAudit;
        this.activation = activation;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public EnterpriseLoginConfirmationStore.Ticket prepare(String publicHandle, String state, String code,
                                                           String binding, HttpServletRequest request) {
        var transaction = transactions.consume(state, binding);
        try {
            return prepare(transaction, publicHandle, state, code, request);
        } catch (RuntimeException rejected) {
            if (transaction.selfLink() != null) {
                throw new SelfLinkCallbackRejected();
            }
            throw rejected;
        }
    }

    private EnterpriseLoginConfirmationStore.Ticket prepare(
            EnterpriseLoginStartService.EnterpriseLoginTransaction transaction, String publicHandle,
            String state, String code, HttpServletRequest request
    ) {
        selfLinks.requireProof(transaction.organizationId(), transaction.selfLink(), request);
        var exchange = verifyCallback(transaction, publicHandle, state, code);
        var idToken = exchange.idToken();
        selfLinks.requireFreshIdentity(idToken, transaction.selfLink());
        JsonNode userInfo = oidc.userInfo(exchange.metadata(), exchange.accessToken());
        verifyUserInfoSubject(userInfo, idToken.getSubject());
        IdentityAssertion assertion = assertion(transaction, exchange.configuration(), idToken, userInfo);
        return confirmations.save(new PendingLogin(publicHandle, transaction.revisionId(), transaction.returnTo(),
                assertion, accountName(idToken, userInfo), transaction.selfLink()));
    }

    record VerifiedCallback(OidcConnectionConfiguration configuration, OidcLoginProtocolClient.ProviderMetadata metadata,
                            String accessToken, JWTClaimsSet idToken) {
        @Override public String toString() { return "VerifiedCallback[REDACTED]"; }
    }

    VerifiedCallback verifyCallback(EnterpriseLoginStartService.EnterpriseLoginTransaction transaction,
                                    String publicHandle, String state, String code) {
        if (!publicHandle.equals(transaction.publicHandle()) || !state.equals(transaction.state())
                || code == null || code.isBlank()
                || !transaction.redirectUri().equals(rollout.callbackUri(publicHandle).toString())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        ActiveConnection active = requireActiveConnection(publicHandle, transaction.connectionId(),
                transaction.organizationId(), transaction.revisionId());
        LoginConnectionRevision revision = revisions.findById(transaction.revisionId())
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        OidcConnectionConfiguration config = revision.getConfiguration();
        long version = revision.getSecretBindingVersion() == null ? 0 : revision.getSecretBindingVersion();
        String secret = secrets.read(transaction.organizationId(), active.connection().getId(), version)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        OidcLoginProtocolClient.ProviderMetadata metadata = oidc.metadata(config);
        OidcLoginProtocolClient.TokenResponse token = oidc.exchangeCode(
                metadata, config.clientId(), secret, code, transaction.redirectUri(), transaction.codeVerifier());
        JWTClaimsSet idToken = oidc.verifyIdToken(token.idToken(), metadata, config.issuer(),
                config.clientId(), transaction.nonce());
        return new VerifiedCallback(config, metadata, token.accessToken(), idToken);
    }

    public Confirmation confirmation(String attempt, String binding, HttpServletRequest request) {
        PendingLogin pending = confirmations.read(attempt, binding);
        ActiveConnection active = requireActiveConnection(pending);
        requireSelfLinkProof(pending, request);
        var type = pending.assertion().subject().type();
        String protocol = SubjectType.DINGTALK.equals(type) ? "DINGTALK"
                : SubjectType.WECOM.equals(type) ? "WECOM"
                : SubjectType.FEISHU.equals(type) ? "FEISHU" : "OIDC";
        String target = pending.selfLink() != null ? OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION
                : EnterpriseLoginReturnTarget.resolve(pending.returnTo(), rollout.callbackBasePath());
        return new Confirmation(active.organization().getDisplayName(), pending.accountName(),
                pending.selfLink() != null, protocol, URI.create(target).getRawPath());
    }

    public String confirm(String attempt, String binding, HttpServletRequest request) {
        PendingLogin pending = consumeAuthorizedAttempt(attempt, binding, request);
        String organizationId = requireActiveConnection(pending).organization().getId();
        EnterpriseIdentityAssociationService associationService = associations.getIfAvailable();
        if (associationService == null) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        if (pending.selfLink() != null) {
            var proof = pending.selfLink();
            boolean dingtalkLink = SubjectType.DINGTALK.equals(pending.assertion().subject().type());
            try {
                associationService.linkVerifiedActor(
                        pending.assertion(), proof.userId(), proof.membershipId(),
                        proof.membershipAuthorityVersion(), proof.expiresAt(), () -> {
                            lockActiveConnection(pending, organizationId);
                            requireSelfLinkProof(pending, request);
                        });
            } catch (EnterpriseIdentityAssociationException rejected) {
                if (dingtalkLink) {
                    dingtalkAudit.linkRejected(proof.userId(), organizationId,
                            pending.assertion().connectionId(), pending.revisionId(),
                            rejected.getFailure().name());
                }
                throw OrganizationOidcSelfLinkService.unavailable();
            }
            if (dingtalkLink) {
                dingtalkAudit.linkSucceeded(proof.userId(), organizationId,
                        pending.assertion().connectionId(), pending.revisionId(), subjectValue(pending));
            }
            return linkTarget(pending, "linked");
        }
        boolean dingtalkLogin = SubjectType.DINGTALK.equals(pending.assertion().subject().type());
        EnterpriseIdentityAssociation association;
        try {
            association = associationService.associateWithAuthorityCheck(
                    pending.assertion(), IdentityCorrelationPolicySettings.disabled(),
                    () -> lockActiveConnection(pending, organizationId));
        } catch (EnterpriseIdentityAssociationException rejected) {
            if (dingtalkLogin) {
                dingtalkAudit.loginRejected(null, organizationId, pending.assertion().connectionId(),
                        pending.revisionId(), rejected.getFailure().name());
            }
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        UserAccount account = accounts.findById(association.userId()).filter(UserAccount::isActive)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        var membership = memberships.findByOrganizationIdAndId(organizationId, association.membershipId())
                .filter(item -> item.getUserId().equals(account.getId()))
                .filter(item -> item.getStatus() == OrganizationMembershipStatus.ACTIVE)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        Set<String> platformRoles = new HashSet<>();
        roles.findByUserId(account.getId()).forEach(bindingRole -> platformRoles.add(bindingRole.getRole().getCode()));
        // A writer can change authority after the association transaction releases its locks.
        ActiveConnection active = requireActiveConnection(pending);
        LoginConnection connection = active.connection();
        Organization organization = active.organization();
        String destination = EnterpriseLoginReturnTarget.resolve(pending.returnTo(), rollout.callbackBasePath());
        if (connection.isDingtalk()) {
            issueDingtalkSession(organizationId, pending, association, request);
            dingtalkAudit.loginSucceeded(account.getId(), organizationId, connection.getId(),
                    pending.revisionId(), subjectValue(pending), association.accountCreated());
            return destination;
        }
        PlatformPrincipal principal = new PlatformPrincipal(account.getId(), account.getDisplayName(), account.getEmail(),
                account.getAvatarUrl(), enterpriseProvider(connection),
                PlatformRoleDefaults.withDefaultUserRole(platformRoles));
        try {
            sessions.establishSession(principal, request, true);
            var session = request.getSession();
            session.setAttribute("enterprise.organizationId", organization.getId());
            session.setAttribute("enterprise.connectionId", connection.getId());
            session.setAttribute("enterprise.membershipId", association.membershipId());
            if (connection.workplace() != null) {
                sessionOrigins.recordWorkplace(session.getId(), account.getId(), organization, membership,
                        connection.getId(), pending.revisionId(), association, connection.workplace(),
                        pending.workplace().revokedAt());
            } else if (connection.isFeishu()) {
                sessionOrigins.recordFeishu(session.getId(), account.getId(), organization, membership,
                        connection.getId(), pending.revisionId(), association);
            } else {
                sessionOrigins.record(session.getId(), account.getId(), organization, membership,
                        connection.getId(), pending.revisionId(), association);
            }
        } catch (RuntimeException failure) {
            SecurityContextHolder.clearContext();
            var session = request.getSession(false);
            if (session != null) {
                session.invalidate();
            }
            throw failure;
        }
        return destination;
    }

    public String switchAccount(String attempt, String binding, HttpServletRequest request) {
        PendingLogin pending = consumeAuthorizedAttempt(attempt, binding, request);
        requireActiveConnection(pending);
        if (pending.selfLink() != null) {
            return linkTarget(pending, "restart");
        }
        return UriComponentsBuilder.fromPath("/api/v1/auth/enterprise/{handle}/start")
                .queryParam("reauthenticate", "true")
                .queryParam("returnTo", "{returnTo}")
                .encode()
                .buildAndExpand(pending.publicHandle(), EnterpriseLoginReturnTarget.resolve(pending.returnTo(), rollout.callbackBasePath()))
                .toUriString();
    }

    public String cancel(String attempt, String binding, HttpServletRequest request) {
        PendingLogin pending = consumeAuthorizedAttempt(attempt, binding, request);
        if (pending.selfLink() != null) {
            return OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION;
        }
        return UriComponentsBuilder.fromPath("/login")
                .queryParam("returnTo", "{returnTo}")
                .encode()
                .buildAndExpand(EnterpriseLoginReturnTarget.resolve(pending.returnTo(), rollout.callbackBasePath()))
                .toUriString();
    }

    private static String linkTarget(PendingLogin pending, String outcome) {
        return OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION + "?"
                + pending.assertion().subject().type().value() + "Link=" + outcome;
    }

    private PendingLogin consumeAuthorizedAttempt(String attempt, String binding, HttpServletRequest request) {
        // Validate the original platform session before burning a self-link attempt.
        // The Redis consume operation still arbitrates concurrent actions on the same immutable attempt.
        PendingLogin pending = confirmations.read(attempt, binding);
        if (pending.selfLink() != null) {
            requireSelfLinkProof(pending, request);
        }
        return confirmations.consume(attempt, binding);
    }

    private void requireSelfLinkProof(PendingLogin pending, HttpServletRequest request) {
        if (pending.selfLink() == null) {
            return;
        }
        if (SubjectType.WECOM.equals(pending.assertion().subject().type())) {
            workplace.requireProof(pending, request);
        } else if (SubjectType.FEISHU.equals(pending.assertion().subject().type())) {
            feishuSelfLinks.requireProof(pending.assertion().organizationId()
                    .orElseThrow(OrganizationOidcSelfLinkService::unavailable), pending.selfLink(), request);
        } else if (SubjectType.DINGTALK.equals(pending.assertion().subject().type())) {
            dingtalkSelfLinks.requireProof(pending.assertion().organizationId()
                    .orElseThrow(OrganizationOidcSelfLinkService::unavailable), pending.selfLink(), request);
        } else {
            selfLinks.requireProof(pending.assertion().organizationId()
                    .orElseThrow(OrganizationOidcSelfLinkService::unavailable), pending.selfLink(), request);
        }
    }

    private ActiveConnection requireActiveConnection(PendingLogin pending) {
        IdentityAssertion assertion = pending.assertion();
        String org = assertion.organizationId().orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        if (SubjectType.WECOM.equals(assertion.subject().type())) {
            var connection = connections.findByOrganizationIdAndId(org, assertion.connectionId())
                    .filter(item -> pending.publicHandle().equals(item.getPublicHandle()))
                    .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
            workplace.requireCurrent(connection, pending);
            return new ActiveConnection(connection, organizations.findById(org)
                    .filter(item -> item.getStatus() == OrganizationStatus.ACTIVE)
                    .orElseThrow(EnterpriseLoginConfirmationStore::unavailable));
        }
        if (SubjectType.DINGTALK.equals(assertion.subject().type())
                && activation.modeFor(assertion.organizationId()) != IdentityCoreMode.ACTIVE) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        return requireActiveConnection(pending.publicHandle(), assertion.connectionId(), org, pending.revisionId());
    }

    private ActiveConnection requireActiveConnection(String publicHandle, String connectionId, String organizationId,
                                                      String revisionId) {
        requireRollout(organizationId);
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> connectionId.equals(item.getId()))
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .filter(item -> isActiveRevision(item, revisionId))
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        Organization organization = organizations.findById(organizationId)
                .filter(item -> item.getStatus() == OrganizationStatus.ACTIVE)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        return new ActiveConnection(connection, organization);
    }

    private static String enterpriseProvider(LoginConnection connection) {
        if (connection.workplace() != null) return connection.workplace().providerPrefix() + connection.getId();
        return (connection.isDingtalk() ? IdentitySessionOriginService.DINGTALK_PROVIDER_PREFIX
                : connection.isFeishu() ? IdentitySessionOriginService.FEISHU_PROVIDER_PREFIX
                : "enterprise-oidc:") + connection.getId();
    }

    private void lockActiveConnection(PendingLogin pending, String organizationId) {
        boolean internal = SubjectType.WECOM.equals(pending.assertion().subject().type());
        if (!internal) requireRollout(organizationId);
        if (SubjectType.DINGTALK.equals(pending.assertion().subject().type())
                && activation.modeFor(Optional.of(organizationId)) != IdentityCoreMode.ACTIVE) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        // Match the management writer's organization-then-connection lock order.
        organizations.findByIdForUpdate(organizationId)
                .filter(item -> item.getStatus() == OrganizationStatus.ACTIVE)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        String connectionId = pending.assertion().connectionId();
        // Serialize competing self-links on the same connection before inspecting identity claims.
        var connection = pending.selfLink() == null
                ? connections.findByOrganizationIdAndIdForRead(organizationId, connectionId)
                : connections.lockByOrganizationIdAndId(organizationId, connectionId);
        var current = connection.filter(item -> pending.publicHandle().equals(item.getPublicHandle()))
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        if (internal) {
            workplace.requireCurrent(current, pending);
        } else if (!isActiveRevision(current, pending.revisionId())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
    }

    private void requireRollout(String organizationId) {
        if (!rollout.isOidcLoginEnabled() || !rollout.getOrganizationAllowlist().contains(organizationId)) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
    }

    private static boolean isActiveRevision(LoginConnection connection, String revisionId) {
        boolean supported = LoginConnection.OIDC_ADAPTER_KEY.equals(connection.getAdapterKey())
                || LoginConnection.FEISHU_ADAPTER_KEY.equals(connection.getAdapterKey())
                || LoginConnection.DINGTALK_ADAPTER_KEY.equals(connection.getAdapterKey());
        return supported
                && connection.getStatus() == LoginConnectionStatus.ACTIVE
                && revisionId.equals(connection.getActiveRevisionId());
    }

    private void issueDingtalkSession(String organizationId, PendingLogin pending,
                                      EnterpriseIdentityAssociation association, HttpServletRequest request) {
        boolean[] sessionStarted = {false};
        try {
            transactionTemplate.executeWithoutResult(status -> {
                requireRollout(organizationId);
                if (activation.modeFor(Optional.of(organizationId)) != IdentityCoreMode.ACTIVE) {
                    throw EnterpriseLoginConfirmationStore.unavailable();
                }
                Organization organization = organizations.findByIdForUpdate(organizationId)
                        .filter(item -> item.getStatus() == OrganizationStatus.ACTIVE)
                        .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
                String connectionId = pending.assertion().connectionId();
                LoginConnection connection = connections.lockByOrganizationIdAndId(organizationId, connectionId)
                        .filter(item -> pending.publicHandle().equals(item.getPublicHandle()))
                        .filter(item -> isActiveRevision(item, pending.revisionId()))
                        .filter(LoginConnection::isDingtalk)
                        .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
                UserAccount account = accounts.findLockedFreshById(association.userId())
                        .filter(UserAccount::isActive)
                        .filter(user -> !user.isSystemAccount() && user.getMergedToUserId() == null)
                        .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
                var membership = memberships.findByOrganizationIdAndId(organizationId, association.membershipId())
                        .filter(item -> account.getId().equals(item.getUserId()))
                        .filter(item -> item.getStatus() == OrganizationMembershipStatus.ACTIVE)
                        .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
                if (!memberships.lockActiveAuthorityForRead(
                        organizationId, membership.getId(), account.getId(), membership.getAuthorityVersion())) {
                    throw EnterpriseLoginConfirmationStore.unavailable();
                }
                Set<String> platformRoles = new HashSet<>();
                roles.findByUserId(account.getId()).forEach(binding -> platformRoles.add(binding.getRole().getCode()));
                PlatformPrincipal principal = new PlatformPrincipal(account.getId(), account.getDisplayName(),
                        account.getEmail(), account.getAvatarUrl(),
                        IdentitySessionOriginService.DINGTALK_PROVIDER_PREFIX + connection.getId(),
                        PlatformRoleDefaults.withDefaultUserRole(platformRoles));
                sessionStarted[0] = true;
                sessions.establishSession(principal, request, true);
                var session = request.getSession();
                session.setAttribute("enterprise.organizationId", organizationId);
                session.setAttribute("enterprise.connectionId", connection.getId());
                session.setAttribute("enterprise.membershipId", membership.getId());
                sessionOrigins.recordDingtalk(session.getId(), account.getId(), organization, membership,
                        connection.getId(), pending.revisionId(), association, connection.getDingtalkRevokedAt());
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

    private static IdentityAssertion assertion(
            EnterpriseLoginStartService.EnterpriseLoginTransaction transaction,
            OidcConnectionConfiguration config,
            JWTClaimsSet idToken,
            JsonNode userInfo
    ) {
        String subject = idToken.getSubject();
        String email = firstText(idToken, "email");
        boolean emailVerified = Boolean.TRUE.equals(idToken.getClaim("email_verified"))
                || userInfo.path("email_verified").asBoolean(false);
        if (!emailVerified) {
            email = null;
        }
        String displayName = firstNonBlank(
                firstText(idToken, "name"), firstText(idToken, "preferred_username"),
                userInfo.path("name").asText(null), email, subject);
        Set<Assurance> assurance = new HashSet<>();
        assurance.add(new Assurance("oidc.id_token"));
        if (userInfo.size() > 0) {
            assurance.add(new Assurance("oidc.userinfo"));
        }
        return new IdentityAssertion(
                Optional.of(transaction.organizationId()), transaction.connectionId(), URI.create(config.issuer()),
                new SubjectRef(new SubjectType("oidc"), subject),
                email == null ? Optional.empty() : Optional.of(new VerifiedEmail(email)),
                Optional.ofNullable(firstNonBlank(firstText(idToken, "preferred_username"), subject)),
                Optional.of(displayName), Optional.ofNullable(userInfo.path("picture").asText(null)),
                assurance, Instant.now(), Map.of());
    }

    private static String firstText(JWTClaimsSet claims, String name) {
        Object value = claims.getClaim(name);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }

    private static String subjectValue(PendingLogin pending) {
        return pending.assertion().subject().value();
    }

    private static String accountName(JWTClaimsSet idToken, JsonNode userInfo) {
        String[] candidates = {firstText(idToken, "preferred_username"), userInfo.path("preferred_username").textValue(),
                firstText(idToken, "name"), userInfo.path("name").textValue()};
        for (String candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            String label = sanitizeAccountName(candidate);
            if (!label.isEmpty() && !label.equals(idToken.getSubject())) {
                return label;
            }
        }
        return null;
    }

    private static String sanitizeAccountName(String label) {
        StringBuilder sanitized = new StringBuilder();
        label.strip().codePoints()
                .filter(character -> !Character.isISOControl(character)
                        && Character.getType(character) != Character.FORMAT)
                .limit(128)
                .forEach(sanitized::appendCodePoint);
        return sanitized.toString().strip();
    }

    private static void verifyUserInfoSubject(JsonNode userInfo, String idSubject) {
        if (!userInfo.isEmpty() && !idSubject.equals(userInfo.path("sub").textValue())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
    }

    private record ActiveConnection(LoginConnection connection, Organization organization) {}

    public record Confirmation(String organizationName, String accountName, boolean linking, String protocol,
                               String destination) {}

    public static final class SelfLinkCallbackRejected extends RuntimeException {
        private SelfLinkCallbackRejected() {
            super("organization OIDC self-link callback rejected");
        }
    }
}
