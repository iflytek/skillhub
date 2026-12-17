package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.connection.workplace.WorkplaceProtocolClient;
import com.iflytek.skillhub.auth.federation.adapter.RemoteIdentityIoExecutor;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.dto.OrganizationOidcLinkOptionsResponse;
import jakarta.servlet.http.HttpServletRequest;
import com.iflytek.skillhub.repository.OrganizationQueryRepository.OidcConnectionAvailability;
import com.iflytek.skillhub.repository.OrganizationQueryRepository;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.PendingLogin;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.Ticket;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.WorkplaceEvidence;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.BrowserActor;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.Proof;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** One authorization-code flow with distinct transaction purposes and a per-state browser proof. */
@Service
public class WorkplaceLoginService {
    private final WorkplaceConnections workplace;
    private final LoginConnectionRepository connections;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final LoginConnectionSecretReader secrets;
    private final WorkplaceProtocolClient client;
    private final RemoteIdentityIoExecutor remote;
    private final EnterpriseLoginConfirmationStore store;
    private final OrganizationAuthorizationService authorization;
    private final EnterpriseConnectionAppService management;
    private final SamlOriginalAccountProofService proofs;
    private final OrganizationQueryRepository queries;
    private final Clock clock;

    public WorkplaceLoginService(WorkplaceConnections workplace, LoginConnectionRepository connections,
            EnterpriseIdentityRolloutProperties rollout, LoginConnectionSecretReader secrets,
            WorkplaceProtocolClient client, RemoteIdentityIoExecutor remote, EnterpriseLoginConfirmationStore store,
            OrganizationAuthorizationService authorization, EnterpriseConnectionAppService management,
            SamlOriginalAccountProofService proofs, OrganizationQueryRepository queries, Clock clock) {
        this.workplace = workplace;
        this.connections = connections;
        this.rollout = rollout;
        this.secrets = secrets;
        this.client = client;
        this.remote = remote;
        this.store = store;
        this.authorization = authorization;
        this.management = management;
        this.proofs = proofs;
        this.queries = queries;
        this.clock = clock;
    }

    public Optional<Start> start(String publicHandle, String returnTo) {
        if (!rollout.isDingtalkLoginEnabled() && !rollout.isWecomLoginEnabled()) return Optional.empty();
        return connections.findByPublicHandle(publicHandle).filter(c -> c.workplace() != null)
                .map(c -> begin(c, c.getActiveRevisionId(), returnTo, null, null));
    }

    public Start trial(Workplace provider, String org, String connectionId, String revisionId,
                       String returnTo, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        authorization.requireAllowed(org, actor.userId(), OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS);
        var connection = connections.findByOrganizationIdAndId(org, connectionId)
                .filter(c -> c.workplace() == provider).orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        return begin(connection, revisionId, returnTo, actor, null);
    }

    LinkAvailability availability(Workplace provider, String userId, List<String> orgs) {
        var enabled = orgs.stream().filter(org -> workplace.enabled(provider, org)).toList();
        if (enabled.isEmpty()) return new LinkAvailability(Set.of(), Set.of());
        var states = queries.findConnectionAvailability(userId, enabled, provider.key());
        var linked = states.stream().filter(OidcConnectionAvailability::linked)
                .map(OidcConnectionAvailability::organizationId).collect(Collectors.toSet());
        var available = rollout.isOidcSelfLinkEnabled() ? states.stream().filter(OidcConnectionAvailability::available)
                .map(OidcConnectionAvailability::organizationId).collect(Collectors.toSet()) : Set.<String>of();
        return new LinkAvailability(linked, available);
    }

    public OrganizationOidcLinkOptionsResponse options(Workplace provider, String org, HttpServletRequest request) {
        var actor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        requireLink(provider, org);
        if (queries.findActiveMembership(org, actor.userId()).isEmpty()
                || (!proofs.canUsePassword(actor.userId()) && !proofs.canUseOidc(org, request))) {
            return new OrganizationOidcLinkOptionsResponse(List.of());
        }
        return new OrganizationOidcLinkOptionsResponse(queries.findConnectionAvailability(actor.userId(), List.of(org),
                        provider.key()).stream().filter(OidcConnectionAvailability::available)
                .map(c -> new OrganizationOidcLinkOptionsResponse.Connection(c.publicHandle(), c.displayName())).toList());
    }

    public Start password(Workplace provider, String org, String handle, String password, HttpServletRequest request) {
        var connection = target(provider, org, handle);
        var proof = proofs.provePassword(org, connection.getId(), connection.getActiveRevisionId(), password, request);
        return begin(connection, proof.targetRevisionId(), null, null, proof);
    }

    public EnterpriseLoginStartService.StartResult oidc(Workplace provider, String org, String handle,
                                                        HttpServletRequest request) {
        var connection = target(provider, org, handle);
        return proofs.startOidc(org, connection.getId(), connection.getActiveRevisionId(),
                connection.getWorkplaceRevokedAt(), request);
    }

    public Optional<Start> afterOidc(Proof proof, HttpServletRequest request) {
        if (!rollout.isDingtalkLoginEnabled() && !rollout.isWecomLoginEnabled()) return Optional.empty();
        return connections.findByOrganizationIdAndId(proof.organizationId(), proof.targetConnectionId())
                .filter(c -> c.workplace() != null).map(connection -> {
                    requireLink(connection.workplace(), proof.organizationId());
                    proofs.requireCurrent(proof, proof.organizationId(), connection.getId(), proof.targetRevisionId(), request);
                    if (!Objects.equals(proof.binding().targetRevokedAt(), connection.getWorkplaceRevokedAt())) {
                        throw OrganizationOidcSelfLinkService.unavailable();
                    }
                    return begin(connection, proof.targetRevisionId(), null, null, proof);
                });
    }

    private void requireLink(Workplace provider, String org) {
        if (!rollout.isOidcSelfLinkEnabled()) throw OrganizationOidcSelfLinkService.unavailable();
        workplace.requireEnabled(provider, org);
    }

    private LoginConnection target(Workplace provider, String org, String handle) {
        requireLink(provider, org);
        var connection = connections.findByPublicHandle(handle)
                .filter(c -> c.workplace() == provider && org.equals(c.getOrganizationId()))
                .orElseThrow(OrganizationOidcSelfLinkService::unavailable);
        workplace.requireActive(connection, connection.getActiveRevisionId(), connection.getWorkplaceRevokedAt());
        return connection;
    }

    private Start begin(LoginConnection connection, String revisionId, String returnTo, BrowserActor actor, Proof proof) {
        var revokedAt = connection.getWorkplaceRevokedAt();
        var revision = actor != null ? workplace.requireTrial(connection, revisionId, revokedAt)
                : workplace.requireActive(connection, revisionId, revokedAt);
        String safeTarget = EnterpriseLoginReturnTarget.resolve(returnTo, rollout.callbackBasePath());
        var tx = new Transaction(connection.workplace(), connection.getOrganizationId(), connection.getId(),
                connection.getPublicHandle(), revisionId, revokedAt, safeTarget, actor, proof);
        var ticket = store.saveWorkplace(tx);
        return new Start(client.authorize(revision.getWorkplaceConfiguration(), ticket.attempt()), tx.publicHandle(), ticket);
    }

    public Result callback(String handle, String state, String code, String binding, HttpServletRequest request) {
        var tx = store.consumeWorkplace(state, binding, handle);
        var connection = connections.findByOrganizationIdAndId(tx.organizationId(), tx.connectionId())
                .filter(c -> c.workplace() == tx.provider() && handle.equals(c.getPublicHandle()))
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        boolean trial = tx.actor() != null;
        if (trial) {
            if (!tx.actor().equals(OrganizationOidcSelfLinkService.requireBrowserActor(request))) {
                throw EnterpriseLoginConfirmationStore.unavailable();
            }
            authorization.requireAllowed(tx.organizationId(), tx.actor().userId(),
                    OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS);
        }
        if (tx.proof() != null) {
            requireLink(tx.provider(), tx.organizationId());
            proofs.requireCurrent(tx.proof(), tx.organizationId(), tx.connectionId(), tx.revisionId(), request);
        }
        var revision = trial ? workplace.requireTrial(connection, tx.revisionId(), tx.revokedAt())
                : workplace.requireActive(connection, tx.revisionId(), tx.revokedAt());
        var configuration = revision.getWorkplaceConfiguration();
        String secret = secrets.readWorkplace(tx.organizationId(), tx.connectionId(), revision.getSecretBindingVersion())
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        String subject;
        try {
            subject = remote.execute(() -> client.authenticate(configuration, secret, code));
        } catch (WorkplaceProtocolClient.Failure rejected) {
            if (trial) management.recordWorkplaceTrial(tx, tx.actor().userId(), rejected.reason().name(), null);
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        String masked = subject.length() <= 6 ? "***" : subject.substring(0, 2) + "…" + subject.substring(subject.length() - 2);
        if (trial) {
            management.recordWorkplaceTrial(tx, tx.actor().userId(), null, masked);
            return new Result(tx.returnTo(), null);
        }
        var coordinate = configuration.coordinate(tx.organizationId(), tx.connectionId(), subject);
        var assertion = new IdentityAssertion(coordinate.organizationId(), coordinate.connectionId(), coordinate.issuer(),
                coordinate.subject(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Set.of(new Assurance(tx.provider().assurance())), clock.instant(), Map.of());
        var ticket = store.save(new PendingLogin(handle, tx.revisionId(), tx.returnTo(), assertion, masked,
                tx.proof() == null ? null : tx.proof().actor(), new WorkplaceEvidence(tx.revokedAt(), tx.proof())));
        return new Result(null, ticket);
    }

    void requireCurrent(LoginConnection connection, PendingLogin pending) {
        if (pending.workplace() == null || connection.workplace() == null
                || !connection.workplace().type().equals(pending.assertion().subject().type())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        var revision = workplace.requireActive(connection, pending.revisionId(), pending.workplace().revokedAt());
        var expected = revision.getWorkplaceConfiguration().coordinate(connection.getOrganizationId(), connection.getId(),
                pending.assertion().subject().value());
        if (!expected.issuer().equals(pending.assertion().issuer())) throw EnterpriseLoginConfirmationStore.unavailable();
    }

    void requireProof(PendingLogin pending, HttpServletRequest request) {
        var assertion = pending.assertion();
        var org = assertion.organizationId().orElseThrow();
        requireLink(Workplace.fromKey(assertion.subject().type().value()), org);
        var proof = pending.workplace().proof();
        if (proof == null || !proof.actor().equals(pending.selfLink())) throw OrganizationOidcSelfLinkService.unavailable();
        proofs.requireCurrent(proof, org, assertion.connectionId(), pending.revisionId(), request);
    }

    public static boolean isState(String state) {
        return state != null && state.length() == 45 && state.matches("[dw][tbl][a-zA-Z0-9_-]{43}");
    }

    public static Workplace provider(String state) {
        return state.charAt(0) == 'd' ? Workplace.DINGTALK : Workplace.WECOM;
    }

    record LinkAvailability(Set<String> linked, Set<String> linkable) {}
    public record Start(URI authorizationUri, String publicHandle, Ticket ticket) {
        @Override public String toString() { return "Start[redacted]"; }
    }
    public record Result(String trialTarget, Ticket ticket) {}
    public record Transaction(Workplace provider, String organizationId, String connectionId, String publicHandle,
                              String revisionId, Instant revokedAt, String returnTo, BrowserActor actor, Proof proof) {
        String prefix() { return provider.key().substring(0, 1) + (actor != null ? "t" : proof != null ? "b" : "l"); }
        @Override public String toString() { return "Transaction[redacted]"; }
    }
}
