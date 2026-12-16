package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.service.GatewayBrowserTransactionStore.denied;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAccessProperties;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAssertionVerifier;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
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
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewayConfirmationResponse;
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewaySelfLinkOption;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.EnterpriseGatewayConnectionService.Snapshot;
import com.iflytek.skillhub.service.GatewayBrowserTransactionStore.Pending;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Ticket;
import com.iflytek.skillhub.service.GatewayBrowserTransactionStore.State;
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
public class EnterpriseGatewayFlowService {
    private static final String DASHBOARD = OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION;
    private final EnterpriseGatewayConnectionService connections;
    private final GatewayAccessProperties access;
    private final GatewayBrowserTransactionStore browser;
    private final SamlOriginalAccountProofService proofs;
    private final ObjectProvider<EnterpriseIdentityAssociationService> associations;
    private final GatewayLoginSessionService sessions;
    private final LoginConnectionRepository connectionRows;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository members;
    private final ExternalIdentityRepository identities;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;

    public EnterpriseGatewayFlowService(EnterpriseGatewayConnectionService connections, GatewayAccessProperties access,
            GatewayBrowserTransactionStore browser, SamlOriginalAccountProofService proofs,
            ObjectProvider<EnterpriseIdentityAssociationService> associations, GatewayLoginSessionService sessions,
            LoginConnectionRepository connectionRows, OrganizationRepository organizations,
            OrganizationMembershipRepository members, ExternalIdentityRepository identities,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock) {
        this.connections = connections;
        this.access = access;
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
        var connection = connections.current(org, connectionId, revision, actor.userId());
        String destination = EnterpriseLoginReturnTarget.sanitize(returnTo, access.publicBasePath());
        return start(connection, Purpose.TRIAL, destination == null ? DASHBOARD : destination, null, request);
    }

    public List<GatewaySelfLinkOption> linkOptions(String org, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        if (!connections.allowsOrganization(org) || associations.getIfAvailable() == null || members
                .findCurrentByOrganizationIdAndUserId(org, actor.userId())
                .filter(m -> m.getStatus() == OrganizationMembershipStatus.ACTIVE).isEmpty()) {
            return List.of();
        }
        boolean password = proofs.canUsePassword(actor.userId());
        boolean oidc = proofs.canUseOidc(org, request);
        var options = new ArrayList<GatewaySelfLinkOption>();
        for (var row : connectionRows.findByOrganizationIdAndStatusOrderByDisplayNameAsc(org, LoginConnectionStatus.ACTIVE)) {
            if (row.isGateway() && !identities.existsByOrganizationIdAndUserIdAndConnectionId(org, actor.userId(), row.getId())) {
                try {
                    var active = connections.requireActive(org, row.getId());
                    options.add(new GatewaySelfLinkOption(active.connectionId(), active.displayName(), password, oidc));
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
            throw denied();
        }
        proofs.requireCurrent(proof, org, id, revision, request);
        return start(target, Purpose.SELF_LINK, DASHBOARD, proof, request);
    }

    private Snapshot linkTarget(String org, String id, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        requireAssociations();
        if (identities.existsByOrganizationIdAndUserIdAndConnectionId(org, actor.userId(), id)) {
            throw denied();
        }
        return connections.requireActive(org, id);
    }

    public boolean isGatewayTarget(Proof proof) {
        return connectionRows.findByOrganizationIdAndId(proof.organizationId(), proof.targetConnectionId())
                .filter(row -> row.isGateway()).isPresent();
    }

    private Start start(Snapshot target, Purpose purpose, String returnTo, Proof proof, HttpServletRequest request) {
        var user = currentUser(request);
        var state = new State(purpose, target.organizationId(), target.connectionId(), target.revisionId(),
                target.publicHandle(), target.revokedAt(), target.callback(), UUID.randomUUID().toString(), returnTo,
                SamlBrowserTransactionStore.hash(request.getSession(true).getId()), user, proof);
        Ticket ticket = browser.start(state);
        var authorization = UriComponentsBuilder.fromUriString(target.configuration().loginUrl())
                .queryParam("state", "{state}").queryParam("nonce", "{nonce}")
                .queryParam("redirect_uri", "{callback}").queryParam("audience", "{audience}")
                .encode().buildAndExpand(ticket.handle(), state.nonce(), state.callback(), target.configuration().audience()).toUri();
        return new Start(authorization, URI.create(state.callback()), ticket);
    }

    public Callback callback(String handle, String token, String binding, String assertion, String origin) {
        var state = browser.request(token, binding);
        if (!state.handle().equals(handle)) {
            throw denied();
        }
        try {
            var target = current(state);
            var config = target.configuration();
            var now = clock.instant();
            var identity = GatewayAssertionVerifier.verify(config, origin, state.nonce(), assertion, now);
            var next = browser.validated(token, binding, state, config.issuer(), identity, now);
            return new Callback("/login/organization-confirmation?attempt=" + next.handle(), next, URI.create(target.callback()));
        } catch (DomainBadRequestException | DomainNotFoundException invalid) {
            record(state, "ASSERTION_DENIED", false);
            String destination = switch (state.purpose()) {
                case TRIAL -> trialReturn(state, "failed");
                case SELF_LINK -> DASHBOARD + "?gatewayLink=unavailable";
                case LOGIN -> "/login?enterpriseError=unavailable";
            };
            return new Callback(destination, null, URI.create(state.callback()));
        }
    }

    public GatewayConfirmationResponse preview(String attempt, String binding, HttpServletRequest request) {
        Pending pending = browser.confirmation(attempt, binding);
        var state = pending.state();
        requireOriginalBrowser(state, request);
        var target = current(state);
        requireLive(pending);
        var organization = organizations.findById(state.organizationId()).orElseThrow(GatewayBrowserTransactionStore::denied);
        var session = request.getSession(false);
        String display = session != null && session.getAttribute("platformPrincipal") instanceof PlatformPrincipal p
                ? p.displayName() : null;
        return new GatewayConfirmationResponse(state.purpose(), organization.getDisplayName(), target.displayName(),
                summary(pending.subject()), state.actorId(), display, state.returnTo());
    }

    public String accept(String attempt, String binding, HttpServletRequest request) {
        var pending = browser.confirmation(attempt, binding);
        var state = pending.state();
        requireOriginalBrowser(state, request);
        var target = current(state);
        requireLive(pending);
        browser.consume(attempt, binding);
        if (state.purpose() == Purpose.TRIAL) {
            connections.recordTrial(target, state.actorId(), summary(pending.subject()), pending.deadline());
            return trialReturn(state, "passed");
        }
        var coordinate = connections.coordinate(target, pending.subject());
        var assertion = new IdentityAssertion(coordinate.organizationId(), coordinate.connectionId(), coordinate.issuer(),
                coordinate.subject(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Set.of(new Assurance(IdentitySessionOriginService.GATEWAY_ASSURANCE)), pending.verifiedAt(), Map.of());
        var associationService = requireAssociations();
        Runnable authority = () -> {
            connections.lockCurrent(target);
            requireOriginalBrowser(state, request);
            requireLive(pending);
        };
        try {
            if (state.purpose() == Purpose.SELF_LINK) {
                var actor = state.originalProof().actor();
                associationService.linkVerifiedActor(assertion, actor.userId(), actor.membershipId(),
                        actor.membershipAuthorityVersion(), actor.expiresAt(), authority);
                record(state, "LINKED", true);
                return DASHBOARD + "?gatewayLink=linked";
            }
            sessions.login(associationService, target, assertion, authority, request);
            return state.returnTo();
        } catch (EnterpriseIdentityAssociationException rejected) {
            record(state, rejected.getFailure().name(), false);
            throw denied();
        }
    }

    public String cancel(String attempt, String binding, HttpServletRequest request) {
        var state = browser.confirmation(attempt, binding).state();
        requireOriginalBrowser(state, request);
        browser.consume(attempt, binding);
        return switch (state.purpose()) {
            case SELF_LINK -> DASHBOARD + "?gatewayLink=restart";
            case TRIAL -> trialReturn(state, "cancelled");
            case LOGIN -> UriComponentsBuilder.fromPath("/login").queryParam("returnTo", "{returnTo}")
                    .encode().buildAndExpand(state.returnTo()).toUriString();
        };
    }

    private void requireLive(Pending pending) {
        if (!clock.instant().isBefore(pending.deadline())) {
            throw denied();
        }
    }

    private void requireOriginalBrowser(State state, HttpServletRequest request) {
        if (!Objects.equals(state.actorId(), currentUser(request))
                || !state.sessionHash().equals(sessionHash(request))) {
            throw denied();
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

    private Snapshot current(State state) {
        var target = connections.current(state.organizationId(), state.connectionId(),
                state.purpose() == Purpose.TRIAL ? state.revisionId() : null, state.actorId());
        if (!state.revisionId().equals(target.revisionId()) || !state.handle().equals(target.publicHandle())
                || !Objects.equals(state.revokedAt(), target.revokedAt()) || !state.callback().equals(target.callback())) {
            throw denied();
        }
        return target;
    }

    private EnterpriseIdentityAssociationService requireAssociations() {
        var service = associations.getIfAvailable();
        if (service == null) {
            throw denied();
        }
        return service;
    }

    private void record(State state, String category, boolean success) {
        var detail = JsonNodeFactory.instance.objectNode().put("revisionId", state.revisionId())
                .put("purpose", state.purpose().name()).put("category", category);
        audit.recordOrganizationLoginConnection(state.actorId(), success ? "GATEWAY_IDENTITY_LINKED" : "GATEWAY_AUTHENTICATION_DENIED",
                state.organizationId(), state.connectionId(), requestIds.current(), success, detail.toString());
    }

    private static String summary(String subject) {
        return "•••• (" + SamlBrowserTransactionStore.hash(subject).substring(0, 8) + ")";
    }

    private static String trialReturn(State state, String result) {
        return UriComponentsBuilder.fromUriString(state.returnTo()).replaceQueryParam("gatewayTrial", result)
                .build(true).toUriString();
    }

    public record Start(URI authorizationUri, URI callback, Ticket ticket) {
        @Override public String toString() { return "Start[redacted]"; }
    }
    public record Callback(String destination, Ticket confirmation, URI callback) {
        @Override public String toString() { return "Callback[redacted]"; }
    }
}
