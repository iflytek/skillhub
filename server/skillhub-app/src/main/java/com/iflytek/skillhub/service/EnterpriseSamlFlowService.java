package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.service.SamlBrowserTransactionStore.unavailable;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginService;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.EnterpriseSamlAuthDtos.SamlConfirmationResponse;
import com.iflytek.skillhub.dto.EnterpriseSamlAuthDtos.SamlSelfLinkOption;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.EnterpriseSamlConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Pending;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Ticket;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Transaction;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.Proof;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

@Service
public class EnterpriseSamlFlowService {
    private static final String DASHBOARD = OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION;
    private final EnterpriseSamlConnectionService connections;
    private final SamlAccessProperties access;
    private final SamlProtocolClient protocol;
    private final SamlBrowserTransactionStore browser;
    private final SamlOriginalAccountProofService proofs;
    private final ObjectProvider<EnterpriseIdentityAssociationService> associations;
    private final SamlLoginSessionService sessions;
    private final LoginConnectionRepository connectionRows;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository members;
    private final ExternalIdentityRepository identities;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;

    public EnterpriseSamlFlowService(EnterpriseSamlConnectionService connections, SamlAccessProperties access,
            SamlProtocolClient protocol, SamlBrowserTransactionStore browser, SamlOriginalAccountProofService proofs,
            ObjectProvider<EnterpriseIdentityAssociationService> associations, SamlLoginSessionService sessions,
            LoginConnectionRepository connectionRows, OrganizationRepository organizations,
            OrganizationMembershipRepository members, ExternalIdentityRepository identities,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock) {
        this.connections = connections;
        this.access = access;
        this.protocol = protocol;
        this.browser = browser;
        this.proofs = proofs;
        this.associations = associations;
        this.sessions = sessions;
        this.connectionRows = connectionRows;
        this.organizations = organizations;
        this.members = members;
        this.identities = identities;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
    }

    public Start startLogin(String handle, String returnTo, HttpServletRequest request) {
        requireAssociations();
        return start(connections.requireActive(handle), Purpose.LOGIN,
                EnterpriseLoginReturnTarget.resolve(returnTo, access.publicBasePath()), null, request);
    }

    public Start startTrial(String org, String connectionId, String revision, String returnTo, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var connection = connections.requireTrial(org, connectionId, revision, actor.userId());
        String destination = EnterpriseLoginReturnTarget.sanitize(returnTo, access.publicBasePath());
        return start(connection, Purpose.TRIAL, destination == null ? DASHBOARD : destination, null, request);
    }

    public List<SamlSelfLinkOption> linkOptions(String org, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (!connections.allowsOrganization(org) || associations.getIfAvailable() == null || members
                .findCurrentByOrganizationIdAndUserId(org, actor.userId())
                .filter(m -> m.getStatus() == OrganizationMembershipStatus.ACTIVE).isEmpty()) {
            return List.of();
        }
        boolean password = proofs.canUsePassword(actor.userId());
        boolean oidc = proofs.canUseOidc(org, request);
        var options = new ArrayList<SamlSelfLinkOption>();
        for (var row : connectionRows.findByOrganizationIdAndStatusOrderByDisplayNameAsc(org, LoginConnectionStatus.ACTIVE)) {
            if (row.isSaml() && !identities.existsByOrganizationIdAndUserIdAndConnectionId(org, actor.userId(), row.getId())) {
                try {
                    var active = connections.requireActive(org, row.getId());
                    options.add(new SamlSelfLinkOption(active.connectionId(), active.displayName(), password, oidc));
                } catch (DomainNotFoundException unavailableConnection) {
                    // A single unavailable connection does not hide other eligible methods.
                }
            }
        }
        return List.copyOf(options);
    }

    public EnterpriseLoginStartService.StartResult prepareOidc(String org, String id, HttpServletRequest request) {
        var target = linkTarget(org, id, request);
        return proofs.startOidc(org, id, target.revisionId(), target.revokedAt(), request);
    }

    public Start preparePassword(String org, String id, String password, HttpServletRequest request) {
        var target = linkTarget(org, id, request);
        var proof = proofs.provePassword(org, id, target.revisionId(), password, request);
        return start(target, Purpose.SELF_LINK, DASHBOARD, proof, request);
    }

    public Start startProvenLink(String org, String id, String revision, Proof proof, HttpServletRequest request) {
        var target = linkTarget(org, id, request);
        if (!revision.equals(target.revisionId()) || !Objects.equals(target.revokedAt(), proof.binding().targetRevokedAt())) {
            throw unavailable();
        }
        proofs.requireCurrent(proof, org, id, revision, request);
        return start(target, Purpose.SELF_LINK, DASHBOARD, proof, request);
    }

    private ActiveConnection linkTarget(String org, String id, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        requireAssociations();
        if (identities.existsByOrganizationIdAndUserIdAndConnectionId(org, actor.userId(), id)) {
            throw unavailable();
        }
        return connections.requireActive(org, id);
    }

    private Start start(ActiveConnection target, Purpose purpose, String returnTo, Proof proof, HttpServletRequest request) {
        Ticket ticket = browser.ticket();
        String requestId = "_" + UUID.randomUUID();
        String user = currentUser(request);
        var state = new Transaction(purpose, target.organizationId(), target.connectionId(), target.revisionId(),
                target.publicHandle(), target.revokedAt(), target.acsUrl(), target.spEntityId(), trustDigest(target), requestId,
                returnTo, SamlBrowserTransactionStore.hash(request.getSession(true).getId()), user, proof);
        URI authorization = protocol.loginUri(target.spEntityId(), target.acsUrl(), target.configuration().ssoUrl(),
                requestId, ticket.handle(), connections.signingKey(target));
        browser.start(ticket, state);
        return new Start(authorization, URI.create(target.acsUrl()), ticket);
    }

    public Callback callback(String handle, String relay, String binding, String response) {
        var state = browser.transaction(relay, binding);
        if (!state.publicHandle().equals(handle)) {
            throw unavailable();
        }
        var target = current(state);
        var config = target.configuration();
        try {
            var identity = protocol.validate(response, state.requestId(), target.spEntityId(), target.acsUrl(), config.issuer(),
                    config.idpCertificates(), config.subjectAttribute());
            var next = browser.validated(relay, binding, state, identity, clock.instant());
            return new Callback("/login/organization-confirmation?attempt=" + next.handle(), next, URI.create(target.acsUrl()));
        } catch (SamlProtocolException rejected) {
            // The cross-site POST proves a request binding, not the initiating administrator's current session.
            rejected(state, rejected.reason().name());
            String destination = switch (state.purpose()) {
                case TRIAL -> trialReturn(state, "failed");
                case SELF_LINK -> DASHBOARD + "?samlLink=unavailable";
                case LOGIN -> "/login?enterpriseError=unavailable";
            };
            return new Callback(destination, null, URI.create(target.acsUrl()));
        }
    }

    public SamlConfirmationResponse preview(String attempt, String binding, HttpServletRequest request) {
        Pending pending = browser.confirmation(attempt, binding);
        var state = pending.transaction();
        requireOriginalBrowser(state, request);
        var target = current(state);
        var organization = organizations.findById(state.organizationId()).orElseThrow(SamlBrowserTransactionStore::unavailable);
        var session = request.getSession(false);
        String display = session != null && session.getAttribute("platformPrincipal") instanceof PlatformPrincipal p
                ? p.displayName() : null;
        return new SamlConfirmationResponse(state.purpose(), organization.getDisplayName(), target.displayName(),
                summary(pending.subject()), state.actorId(), display);
    }

    public String accept(String attempt, String binding, HttpServletRequest request) {
        var pending = browser.confirmation(attempt, binding);
        var state = pending.transaction();
        requireOriginalBrowser(state, request);
        var target = current(state);
        browser.consume(attempt, binding);
        if (state.purpose() == Purpose.TRIAL) {
            connections.recordSuccessfulTrial(target, state.actorId(), summary(pending.subject()));
            return trialReturn(state, "passed");
        }
        var coordinate = connections.coordinate(target, pending.subject());
        var assertion = new IdentityAssertion(coordinate.organizationId(), coordinate.connectionId(), coordinate.issuer(),
                coordinate.subject(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Set.of(new Assurance(IdentitySessionOriginService.SAML_ASSURANCE)), pending.verifiedAt(), Map.of());
        var associationService = requireAssociations();
        Runnable authority = () -> {
            connections.lockCurrent(target);
            requireOriginalBrowser(state, request);
        };
        try {
            if (state.purpose() == Purpose.SELF_LINK) {
                var actor = state.originalProof().actor();
                associationService.linkVerifiedActor(assertion, actor.userId(), actor.membershipId(),
                        actor.membershipAuthorityVersion(), actor.expiresAt(), authority);
                return DASHBOARD + "?samlLink=linked";
            }
            sessions.login(associationService, target, assertion, pending.email(), authority, request);
            return state.returnTo();
        } catch (EnterpriseIdentityAssociationException denied) {
            rejected(state, denied.getFailure().name());
            throw unavailable();
        }
    }

    public String cancel(String attempt, String binding, HttpServletRequest request) {
        var state = browser.confirmation(attempt, binding).transaction();
        requireOriginalBrowser(state, request);
        browser.consume(attempt, binding);
        return switch (state.purpose()) {
            case SELF_LINK -> DASHBOARD + "?samlLink=restart";
            case TRIAL -> trialReturn(state, "cancelled");
            case LOGIN -> UriComponentsBuilder.fromPath("/login").queryParam("returnTo", "{returnTo}")
                    .encode().buildAndExpand(state.returnTo()).toUriString();
        };
    }

    private void requireOriginalBrowser(Transaction state, HttpServletRequest request) {
        if (!Objects.equals(state.actorId(), currentUser(request))
                || !state.sessionHash().equals(sessionHash(request))) {
            throw unavailable();
        }
        if (state.purpose() == Purpose.SELF_LINK) {
            proofs.requireCurrent(state.originalProof(), state.organizationId(), state.connectionId(), state.revisionId(), request);
        }
    }

    private static String currentUser(HttpServletRequest request) {
        var session = request.getSession(false);
        if (request.getHeader("Authorization") == null && request.getUserPrincipal() == null
                && (session == null || session.getAttribute("platformPrincipal") == null)) {
            return null;
        }
        return OrganizationOidcSelfLinkService.requireBrowserActor(request).userId();
    }

    private static String sessionHash(HttpServletRequest request) {
        var session = request.getSession(false);
        return session == null ? null : SamlBrowserTransactionStore.hash(session.getId());
    }

    private ActiveConnection current(Transaction state) {
        var target = state.purpose() == Purpose.TRIAL
                ? connections.requireTrial(state.organizationId(), state.connectionId(), state.revisionId(), state.actorId())
                : connections.requireActive(state.organizationId(), state.connectionId());
        if (!state.revisionId().equals(target.revisionId()) || !state.publicHandle().equals(target.publicHandle())
                || !Objects.equals(state.revokedAt(), target.revokedAt()) || !state.acsUrl().equals(target.acsUrl())
                || !state.spEntityId().equals(target.spEntityId()) || !state.trustDigest().equals(trustDigest(target))) {
            throw unavailable();
        }
        return target;
    }

    private static String trustDigest(ActiveConnection target) {
        return SamlBrowserTransactionStore.hash(String.join("\n", target.configuration().idpCertificates()));
    }

    private EnterpriseIdentityAssociationService requireAssociations() {
        var service = associations.getIfAvailable();
        if (service == null) {
            throw unavailable();
        }
        return service;
    }

    private void rejected(Transaction state, String category) {
        var detail = JsonNodeFactory.instance.objectNode().put("revisionId", state.revisionId())
                .put("purpose", state.purpose().name()).put("category", category);
        audit.recordOrganizationLoginConnection(state.actorId(), "SAML_AUTHENTICATION_DENIED", state.organizationId(),
                state.connectionId(), requestIds.current(), false, detail.toString());
    }

    private static String summary(String subject) {
        int count = subject.codePointCount(0, subject.length());
        if (count < 5) {
            return "•••• (" + SamlBrowserTransactionStore.hash(subject).substring(0, 6) + ")";
        }
        String tail = subject.substring(subject.offsetByCodePoints(0, count - Math.min(4, count / 2)));
        StringBuilder result = new StringBuilder("••••");
        tail.codePoints().filter(c -> !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT)
                .forEach(result::appendCodePoint);
        return result.toString();
    }

    private static String trialReturn(Transaction state, String result) {
        return UriComponentsBuilder.fromUriString(state.returnTo()).replaceQueryParam("samlTrial", result)
                .build(true).toUriString();
    }

    public record Start(URI authorizationUri, URI acs, Ticket ticket) {
        @Override public String toString() { return "Start[redacted]"; }
    }
    public record Callback(String destination, Ticket confirmation, URI acs) {
        @Override public String toString() { return "Callback[redacted]"; }
    }
}
