package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DIRECTORY_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DOMAINS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_DIRECTORY_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_LOGIN_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_ORGANIZATION;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.policy.OrganizationSetupLink;
import com.iflytek.skillhub.auth.policy.OrganizationSetupLinkRepository;
import com.iflytek.skillhub.auth.policy.OrganizationSetupScope;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.organization.SetupLinkAuthorizationContext;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.EnterpriseSetupContextResponse;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyResponse;
import com.iflytek.skillhub.dto.OrganizationSetupLinkCreateRequest;
import com.iflytek.skillhub.dto.OrganizationSetupLinkResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates, revokes and redeems temporary organization enterprise setup links. */
@Service
public class OrganizationSetupLinkAppService {
    public static final String SESSION_LINK_ID = "enterpriseSetup.linkId";
    public static final String SESSION_ORGANIZATION_ID = "enterpriseSetup.organizationId";
    public static final String SESSION_SCOPES = "enterpriseSetup.scopes";
    public static final String SESSION_EXPIRES_AT = "enterpriseSetup.expiresAt";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int DEFAULT_EXPIRY_DAYS = 7;
    private static final int MAX_EXPIRY_DAYS = 30;

    private final OrganizationSetupLinkRepository links;
    private final OrganizationRepository organizations;
    private final com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService authorization;
    private final OrganizationAuthorizationPolicy authorizationPolicy;
    private final OrganizationOnboardingOverviewAppService overview;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OrganizationSetupLinkAppService(
            OrganizationSetupLinkRepository links,
            OrganizationRepository organizations,
            com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService authorization,
            OrganizationAuthorizationPolicy authorizationPolicy,
            OrganizationOnboardingOverviewAppService overview,
            AuditLogService audit,
            RequestIdAccessor requestIds,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.links = links;
        this.organizations = organizations;
        this.authorization = authorization;
        this.authorizationPolicy = authorizationPolicy;
        this.overview = overview;
        this.audit = audit;
        this.requestIds = requestIds;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public record SetupSession(String linkId, String organizationId, Set<OrganizationSetupScope> scopes,
                               Instant expiresAt, String actorId) {
    }

    @Transactional
    public OrganizationSetupLinkResponse create(String organizationId, String actorId,
                                                OrganizationSetupLinkCreateRequest request) {
        Set<OrganizationSetupScope> scopes = parseScopes(request.scopes());
        requireScopePermissions(organizationId, actorId, scopes);
        Organization organization = activeOrganization(organizationId);
        int days = request.expiresInDays() == null ? DEFAULT_EXPIRY_DAYS : request.expiresInDays();
        if (days < 1 || days > MAX_EXPIRY_DAYS) {
            throw new DomainBadRequestException("error.setupLink.expiry.invalid");
        }
        Instant now = clock.instant();
        Instant expiresAt = now.plus(days, ChronoUnit.DAYS);
        String token = newToken();
        String canonicalScopes = canonicalScopes(scopes);
        List<OrganizationSetupLink> active = links.lockActiveByOrganizationId(organizationId);
        for (OrganizationSetupLink existing : active) {
            if (existing.getScopes().equals(canonicalScopes)) {
                existing.revoke(now);
                links.save(existing);
            }
        }
        OrganizationSetupLink saved = links.saveAndFlush(OrganizationSetupLink.create(
                java.util.UUID.randomUUID().toString(), organizationId, hash(token), canonicalScopes,
                expiresAt, actorId, now, trimToNull(request.recipientLabel())));
        audit(organizationId, actorId, "ORGANIZATION_SETUP_LINK_CREATED", saved.getId(),
                detail(saved, null));
        return response(saved, token);
    }

    @Transactional(readOnly = true)
    public List<OrganizationSetupLinkResponse> list(String organizationId, String actorId) {
        authorization.requireAllowed(organizationId, actorId, VIEW_ORGANIZATION);
        Instant now = clock.instant();
        return links.findByOrganizationIdOrderByCreatedAtDesc(organizationId).stream()
                .map(link -> response(link, null, now))
                .toList();
    }

    @Transactional
    public OrganizationSetupLinkResponse reissue(String organizationId, String linkId, String actorId) {
        OrganizationSetupLink original = links.findByOrganizationIdAndId(organizationId, linkId)
                .orElseThrow(() -> new DomainNotFoundException("error.setupLink.notFound"));
        Set<OrganizationSetupScope> scopes = parseStoredScopes(original);
        requireScopePermissions(organizationId, actorId, scopes);
        Organization organization = activeOrganization(organizationId);
        Instant now = clock.instant();
        long days = Math.max(1, Math.min(MAX_EXPIRY_DAYS,
                ChronoUnit.DAYS.between(original.getCreatedAt(), original.getExpiresAt())));
        if (original.getRevokedAt() == null) {
            original.revoke(now);
            links.save(original);
            audit(organizationId, actorId, "ORGANIZATION_SETUP_LINK_REVOKED", original.getId(), detail(original, null));
        }
        String token = newToken();
        OrganizationSetupLink replacement = links.saveAndFlush(OrganizationSetupLink.create(
                java.util.UUID.randomUUID().toString(), organizationId, hash(token),
                canonicalScopes(scopes), now.plus(days, ChronoUnit.DAYS), actorId, now,
                original.getRecipientLabel()));
        audit(organizationId, actorId, "ORGANIZATION_SETUP_LINK_REISSUED", replacement.getId(),
                detail(replacement, original.getId()));
        return response(replacement, token);
    }

    @Transactional
    public OrganizationSetupLinkResponse revoke(String organizationId, String linkId, String actorId) {
        Set<OrganizationRole> roles = authorization.requireAllowed(organizationId, actorId, VIEW_ORGANIZATION);
        boolean allowed = roles.contains(OrganizationRole.ORG_OWNER)
                || authorizationPolicy.isAllowed(roles, MANAGE_LOGIN_CONNECTIONS)
                || authorizationPolicy.isAllowed(roles, MANAGE_DOMAINS)
                || authorizationPolicy.isAllowed(roles, MANAGE_DIRECTORY_CONNECTIONS)
                || authorizationPolicy.isAllowed(roles, ROTATE_LOGIN_SECRETS)
                || authorizationPolicy.isAllowed(roles, ROTATE_DIRECTORY_SECRETS);
        if (!allowed) {
            throw new DomainForbiddenException("error.organization.permission.denied");
        }
        OrganizationSetupLink link = links.findByOrganizationIdAndId(organizationId, linkId)
                .orElseThrow(() -> new DomainNotFoundException("error.setupLink.notFound"));
        if (link.getRevokedAt() == null) {
            link.revoke(clock.instant());
            links.saveAndFlush(link);
            audit(organizationId, actorId, "ORGANIZATION_SETUP_LINK_REVOKED", link.getId(), detail(link, null));
        }
        return response(link, null);
    }

    @Transactional
    public SetupSession redeem(String token) {
        OrganizationSetupLink link = links.lockByTokenHash(hash(token))
                .orElseThrow(() -> new DomainForbiddenException("error.setupLink.invalid"));
        Instant now = clock.instant();
        if (!link.isRedeemable(now)) {
            throw new DomainForbiddenException("error.setupLink.invalid");
        }
        Organization organization = activeOrganization(link.getOrganizationId());
        link.markRedeemed(now);
        links.save(link);
        SetupSession session = new SetupSession(link.getId(), link.getOrganizationId(), parseStoredScopes(link),
                link.getExpiresAt(), link.getCreatedBy());
        audit(link.getOrganizationId(), session.actorId(), "ORGANIZATION_SETUP_LINK_REDEEMED", link.getId(), null);
        return session;
    }

    @Transactional(readOnly = true)
    public SetupSession requireSession(HttpSession session) {
        if (session == null) {
            throw new DomainForbiddenException("error.setupLink.invalid");
        }
        Object linkIdValue = session.getAttribute(SESSION_LINK_ID);
        Object organizationIdValue = session.getAttribute(SESSION_ORGANIZATION_ID);
        if (!(linkIdValue instanceof String linkId) || !(organizationIdValue instanceof String organizationId)) {
            throw new DomainForbiddenException("error.setupLink.invalid");
        }
        OrganizationSetupLink link = links.findByOrganizationIdAndId(organizationId, linkId)
                .orElse(null);
        if (link == null || !link.isActive(clock.instant()) || link.getRedeemedAt() == null) {
            clearSession(session);
            throw new DomainForbiddenException("error.setupLink.invalid");
        }
        try {
            activeOrganization(link.getOrganizationId());
        } catch (RuntimeException unavailable) {
            clearSession(session);
            throw new DomainForbiddenException("error.setupLink.invalid");
        }
        return new SetupSession(link.getId(), link.getOrganizationId(), parseStoredScopes(link),
                link.getExpiresAt(), link.getCreatedBy());
    }

    public void bindSession(HttpSession session, SetupSession setup) {
        session.setAttribute(SESSION_LINK_ID, setup.linkId());
        session.setAttribute(SESSION_ORGANIZATION_ID, setup.organizationId());
        session.setAttribute(SESSION_SCOPES, canonicalScopes(setup.scopes()));
        session.setAttribute(SESSION_EXPIRES_AT, setup.expiresAt());
    }

    public void clearSession(HttpSession session) {
        if (session == null) {
            return;
        }
        session.removeAttribute(SESSION_LINK_ID);
        session.removeAttribute(SESSION_ORGANIZATION_ID);
        session.removeAttribute(SESSION_SCOPES);
        session.removeAttribute(SESSION_EXPIRES_AT);
    }

    public void requireScope(SetupSession setup, OrganizationSetupScope scope) {
        if (!setup.scopes().contains(scope)) {
            throw new DomainForbiddenException("error.setupLink.scopeRequired");
        }
    }

    public <T> T runScoped(SetupSession setup, Supplier<T> action) {
        return SetupLinkAuthorizationContext.run(
                new SetupLinkAuthorizationContext.Grant(setup.organizationId(),
                        OrganizationSetupScope.actionsFor(setup.scopes())),
                action);
    }

    public void runScoped(SetupSession setup, Runnable action) {
        SetupLinkAuthorizationContext.run(
                new SetupLinkAuthorizationContext.Grant(setup.organizationId(),
                        OrganizationSetupScope.actionsFor(setup.scopes())),
                action);
    }

    @Transactional(readOnly = true)
    public EnterpriseSetupContextResponse context(SetupSession setup) {
        Organization organization = activeOrganization(setup.organizationId());
        var overviewResponse = runScoped(setup, () -> overview.get(
                setup.organizationId(), setup.actorId(), Map.of(), Set.of()));
        boolean loginVisible = setup.scopes().contains(OrganizationSetupScope.LOGIN)
                || setup.scopes().contains(OrganizationSetupScope.LOGIN_SECRETS);
        boolean directoryVisible = setup.scopes().contains(OrganizationSetupScope.DIRECTORY)
                || setup.scopes().contains(OrganizationSetupScope.DIRECTORY_SECRETS);
        boolean domainsVisible = setup.scopes().contains(OrganizationSetupScope.DOMAINS);
        var login = overviewResponse.login();
        var scopedLogin = loginVisible && login != null
                ? new OrganizationOnboardingOverviewResponse.Login(
                        login.unavailable(), login.available(),
                        setup.scopes().contains(OrganizationSetupScope.LOGIN),
                        setup.scopes().contains(OrganizationSetupScope.LOGIN_SECRETS),
                        setup.scopes().contains(OrganizationSetupScope.LOGIN)
                                ? login.shareableOrganizationSlug() : null,
                        login.connections())
                : null;
        var directory = overviewResponse.directory();
        var scopedDirectory = directoryVisible && directory != null
                ? new OrganizationOnboardingOverviewResponse.Directory(
                        directory.unavailable(), directory.scimEnabled(), directory.feishuEnabled(),
                        setup.scopes().contains(OrganizationSetupScope.DIRECTORY),
                        setup.scopes().contains(OrganizationSetupScope.DIRECTORY_SECRETS),
                        directory.sources())
                : null;
        var scopedOverview = new OrganizationOnboardingOverviewResponse(
                scopedLogin,
                domainsVisible ? overviewResponse.domains() : null,
                scopedDirectory,
                loginVisible ? overviewResponse.firstLogin() : null,
                null,
                null,
                overviewResponse.goals() == null ? List.of() : overviewResponse.goals().stream()
                        .filter(goal -> switch (goal.key()) {
                            case "EMPLOYEE_LOGIN" -> loginVisible;
                            case "DIRECTORY_SYNC" -> directoryVisible;
                            default -> false;
                        })
                        .toList());
        return new EnterpriseSetupContextResponse(
                organization.getId(), organization.getSlug(), organization.getDisplayName(),
                setup.scopes().stream().map(Enum::name).sorted().toList(),
                setup.expiresAt(), scopedOverview);
    }

    private Set<OrganizationSetupScope> parseScopes(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new DomainBadRequestException("error.setupLink.scopes.invalid");
        }
        EnumSet<OrganizationSetupScope> scopes = EnumSet.noneOf(OrganizationSetupScope.class);
        for (String value : raw) {
            OrganizationSetupScope scope = OrganizationSetupScope.parse(value)
                    .orElseThrow(() -> new DomainBadRequestException("error.setupLink.scopes.invalid"));
            scopes.add(scope);
        }
        return scopes;
    }

    private Set<OrganizationSetupScope> parseStoredScopes(OrganizationSetupLink link) {
        EnumSet<OrganizationSetupScope> scopes = EnumSet.noneOf(OrganizationSetupScope.class);
        for (String value : link.getScopes().split(",")) {
            OrganizationSetupScope.parse(value).ifPresent(scopes::add);
        }
        return scopes;
    }

    private static String canonicalScopes(Set<OrganizationSetupScope> scopes) {
        return scopes.stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    private void requireScopePermissions(String organizationId, String actorId, Set<OrganizationSetupScope> scopes) {
        for (OrganizationSetupScope scope : scopes) {
            for (OrganizationAdministrativeAction action : scope.actions()) {
                if (action != VIEW_ORGANIZATION) {
                    authorization.requireAllowed(organizationId, actorId, action);
                }
            }
        }
    }

    private Organization activeOrganization(String organizationId) {
        Organization organization = organizations.findById(organizationId)
                .orElseThrow(() -> new DomainNotFoundException("error.setupLink.organizationUnavailable"));
        if (organization.getStatus() != OrganizationStatus.ACTIVE) {
            throw new DomainConflictException("error.setupLink.organizationUnavailable");
        }
        return organization;
    }

    private OrganizationSetupLinkResponse response(OrganizationSetupLink link, String token) {
        return response(link, token, clock.instant());
    }

    private OrganizationSetupLinkResponse response(OrganizationSetupLink link, String token, Instant now) {
        String status = link.getRevokedAt() != null ? "REVOKED"
                : link.isActive(now) ? "ACTIVE" : "EXPIRED";
        return new OrganizationSetupLinkResponse(
                link.getId(), link.getOrganizationId(),
                parseStoredScopes(link).stream().map(Enum::name).sorted().toList(),
                link.getRecipientLabel(), link.getExpiresAt(), link.getRevokedAt(), link.getCreatedAt(),
                link.getLastUsedAt(), link.getRedeemedAt(), link.getCreatedBy(), status, token);
    }

    private void audit(String organizationId, String actorId, String action, String targetRef, String detail) {
        audit.recordOrganizationAdministration(actorId, action, organizationId, targetRef,
                requestIds.current(), detail);
    }

    private String detail(OrganizationSetupLink link, String previousLinkId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("scopes", parseStoredScopes(link).stream().map(Enum::name).sorted().toList());
        detail.put("status", link.getRevokedAt() != null ? "REVOKED" : "ACTIVE");
        detail.put("expiresAt", link.getExpiresAt().toString());
        detail.put("recipientLabelPresent", link.getRecipientLabel() != null);
        if (previousLinkId != null) {
            detail.put("reissuedFrom", previousLinkId);
        }
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Unable to serialize setup link audit detail", failure);
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(Objects.requireNonNull(token).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
