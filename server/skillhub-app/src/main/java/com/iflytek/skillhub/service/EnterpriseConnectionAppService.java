package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.connection.workplace.WorkplaceConfiguration;
import com.iflytek.skillhub.auth.connection.workplace.WorkplaceProtocolClient;
import com.iflytek.skillhub.dto.WorkplaceLoginConnectionRequest;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_LOGIN_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolClient;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolClient;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolException;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.oidc.EnterpriseOidcProperties;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolClient;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolException;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionProbe;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretService;
import com.iflytek.skillhub.auth.federation.adapter.RemoteIdentityIoExecutor;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginRepository;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.CasLoginConnectionRequest;
import com.iflytek.skillhub.dto.GatewayLoginConnection;
import com.iflytek.skillhub.dto.LdapLoginConnectionRequest;
import com.iflytek.skillhub.dto.LoginConnectionCreateRequest;
import com.iflytek.skillhub.dto.LoginConnectionManagementResponse;
import com.iflytek.skillhub.dto.LoginConnectionResponse;
import com.iflytek.skillhub.dto.LoginConnectionResponse.LoginConnectionHealthResponse;
import com.iflytek.skillhub.dto.LoginConnectionResponse.LoginConnectionRevisionResponse;
import com.iflytek.skillhub.dto.LoginConnectionRevisionCreateRequest;
import com.iflytek.skillhub.dto.LoginConnectionSecretRequest;
import com.iflytek.skillhub.dto.FeishuLoginConnectionRequest;
import com.iflytek.skillhub.dto.DingTalkLoginConnectionRequest;
import com.iflytek.skillhub.dto.LoginConnectionTestResponse;
import com.iflytek.skillhub.dto.OidcMetadataDiscoveryResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.LdapChecks;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.ProbeOutcome;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EnterpriseConnectionAppService {
    private static final String LDAP_TARGET = "LDAP_TARGET";

    private final OrganizationAuthorizationService authorization;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final LoginConnectionRepository connections;
    private final IdentitySessionOriginRepository sessionOrigins;
    private final LoginConnectionRevisionRepository revisions;
    private final LoginConnectionSecretService secrets;
    private final LoginConnectionProbeRepository probes;
    private final OidcConnectionProbe oidcProbe;
    private final EnterpriseOidcProperties settings;
    private final LdapDirectoryClient ldap;
    private final LdapAccessProperties ldapSettings;
    private final CasProtocolClient cas;
    private final CasAccessProperties casSettings;
    private final SamlAccessProperties samlSettings;
    private final EnterpriseSamlConnectionService saml;
    private final EnterpriseSamlTrust samlTrust;
    private final EnterpriseGatewayConnectionService gateway;
    private final LoginConnectionSecretReader secretReader;
    private final FeishuProtocolClient feishuProtocol;
    private final WorkplaceConnections workplace;
    private final WorkplaceProtocolClient workplaceClient;
    private final DingTalkProtocolClient dingtalkProtocol;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final RemoteIdentityIoExecutor remoteIo;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final OrganizationLoginPolicyAppService loginPolicy;

    public EnterpriseConnectionAppService(
            OrganizationAuthorizationService authorization, OrganizationRepository organizations,
            OrganizationMembershipRepository memberships,
            LoginConnectionRepository connections, LoginConnectionRevisionRepository revisions,
            IdentitySessionOriginRepository sessionOrigins,
            LoginConnectionSecretService secrets, LoginConnectionProbeRepository probes,
            OidcConnectionProbe oidcProbe, EnterpriseOidcProperties settings, RemoteIdentityIoExecutor remoteIo,
            AuditLogService audit, RequestIdAccessor requestIds, ObjectMapper mapper, Clock clock,
            PlatformTransactionManager transactionManager, LdapDirectoryClient ldap,
            LdapAccessProperties ldapSettings, LoginConnectionSecretReader secretReader,
            CasProtocolClient cas, CasAccessProperties casSettings, SamlAccessProperties samlSettings,
            EnterpriseSamlConnectionService saml, EnterpriseSamlTrust samlTrust,
            EnterpriseGatewayConnectionService gateway,
            FeishuProtocolClient feishuProtocol, WorkplaceConnections workplace, WorkplaceProtocolClient workplaceClient,
            DingTalkProtocolClient dingtalkProtocol, EnterpriseIdentityRolloutProperties rollout,
            OrganizationLoginPolicyAppService loginPolicy
    ) {
        this.authorization = authorization;
        this.organizations = organizations;
        this.memberships = memberships;
        this.connections = connections;
        this.sessionOrigins = sessionOrigins;
        this.revisions = revisions;
        this.secrets = secrets;
        this.probes = probes;
        this.oidcProbe = oidcProbe;
        this.settings = settings;
        this.ldap = ldap;
        this.ldapSettings = ldapSettings;
        this.cas = cas;
        this.casSettings = casSettings;
        this.samlSettings = samlSettings;
        this.saml = saml;
        this.samlTrust = samlTrust;
        this.gateway = gateway;
        this.secretReader = secretReader;
        this.feishuProtocol = feishuProtocol;
        this.workplace = workplace;
        this.workplaceClient = workplaceClient;
        this.dingtalkProtocol = dingtalkProtocol;
        this.rollout = rollout;
        this.remoteIo = remoteIo;
        this.audit = audit;
        this.requestIds = requestIds;
        this.mapper = mapper;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactionManager);
        this.loginPolicy = loginPolicy;
    }

    @Transactional(readOnly = true)
    public LoginConnectionManagementResponse management(String organizationId, String actorId) {
        authorization.requireAllowed(organizationId, actorId, VIEW_LOGIN_CONNECTIONS);
        return new LoginConnectionManagementResponse(settings.isEnabled(), allowsLdap(organizationId),
                allowsCas(organizationId), saml.allowsOrganization(organizationId),
                workplace.enabled(Workplace.DINGTALK, organizationId), workplace.enabled(Workplace.WECOM, organizationId),
                gateway.allowsOrganization(organizationId));
    }

    @Transactional(readOnly = true)
    public LoginConnectionResponse get(String organizationId, String connectionId, String actorId) {
        authorization.requireAllowed(organizationId, actorId, VIEW_LOGIN_CONNECTIONS);
        LoginConnection connection = requireOrganizationConnection(organizationId, connectionId);
        return response(connection, latestRevision(connectionId));
    }

    @Transactional
    public LoginConnectionResponse create(String organizationId, LoginConnectionCreateRequest request, String actorId) {
        requireMutationAuthority(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireEnabled();
        OidcConnectionConfiguration configuration = new OidcConnectionConfiguration(request.issuer(), request.clientId());
        Instant now = clock.instant();
        LoginConnection connection = connections.save(LoginConnection.createOrganization(
                organizationId, request.displayName(), actorId, now));
        LoginConnectionRevision revision = revisions.save(LoginConnectionRevision.create(
                connection.getId(), 1, configuration, null, actorId, now));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_CREATED", revision.getId(), null, "DRAFT", true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createLdap(String organizationId, LdapLoginConnectionRequest.Create request,
                                              String actorId) {
        requireMutationAuthority(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireLdapEnabled(organizationId);
        var configuration = ldapConfiguration(organizationId, request.configuration());
        Instant now = clock.instant();
        var connection = connections.save(LoginConnection.createOrganizationLdap(
                organizationId, request.displayName(), actorId, now));
        var revision = revisions.save(LoginConnectionRevision.createLdap(
                connection.getId(), 1, configuration, null, actorId, now));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_CREATED", revision.getId(), null, "DRAFT", true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createCas(String organizationId, CasLoginConnectionRequest.Create request,
                                             String actorId) {
        requireMutationAuthority(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireCasEnabled(organizationId);
        var configuration = casConfiguration(request.configuration());
        Instant now = clock.instant();
        var draft = LoginConnection.createOrganizationCas(organizationId, request.displayName(), actorId, now);
        requireCasService(draft, configuration);
        var connection = connections.save(draft);
        var revision = revisions.save(LoginConnectionRevision.createCas(
                connection.getId(), 1, configuration, actorId, now));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_CREATED", revision.getId(), null, "DRAFT", true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createWorkplace(String organizationId, Workplace provider,
            WorkplaceLoginConnectionRequest.Create request, String actorId) {
        requireMutationAuthority(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        workplace.requireEnabled(provider, organizationId);
        var now = clock.instant();
        var connection = LoginConnection.createOrganizationWorkplace(organizationId, request.displayName(), actorId, now, provider);
        var configuration = workplace.configuration(connection, request.configuration());
        connections.save(connection);
        var revision = revisions.save(LoginConnectionRevision.createWorkplace(
                connection.getId(), 1, configuration, null, actorId, now));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_CREATED", revision.getId(), null, "DRAFT", true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createWorkplaceRevision(String organizationId, Workplace provider, String connectionId,
            WorkplaceLoginConnectionRequest.Revision request, String actorId) {
        var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (connection.workplace() != provider) throw notFound();
        requireEditable(connection);
        var previous = requireLatestRevision(connectionId, request.expectedRevisionId());
        var configuration = workplace.configuration(connection, request.configuration());
        var old = previous.getWorkplaceConfiguration();
        if (!configuration.appId().equals(old.appId()) || !configuration.corpId().equals(old.corpId())) {
            throw new DomainConflictException("error.loginConnection.workplace.changed");
        }
        if (configuration.equals(old)) return response(connection, previous);
        var revision = revisions.save(LoginConnectionRevision.createWorkplace(connectionId, previous.getRevision() + 1,
                configuration, previous.getSecretBindingVersion(), actorId, clock.instant()));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_REVISION_CREATED", revision.getId(),
                previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createGateway(String org, GatewayLoginConnection.CreateGatewayConnection input, String actor) {
        requireMutationAuthority(org, actor, MANAGE_LOGIN_CONNECTIONS);
        var now = clock.instant();
        var draft = LoginConnection.createOrganizationGateway(org, input.displayName(), actor, now);
        gateway.validate(draft, input.configuration(), true);
        var connection = connections.save(draft);
        var revision = revisions.save(LoginConnectionRevision.createGateway(connection.getId(), 1, input.configuration(), actor, now));
        recordAudit(connection, actor, "LOGIN_CONNECTION_CREATED", revision.getId(), null, "DRAFT", true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse reviseGateway(String org, String id, GatewayLoginConnection.ReviseGatewayConnection input,
                                                  String actor) {
        var connection = lockConnection(org, id, actor, MANAGE_LOGIN_CONNECTIONS);
        if (!connection.isGateway()) {
            throw notFound();
        }
        requireEditable(connection);
        var previous = requireLatestRevision(id, input.expectedRevisionId());
        var prior = previous.getGatewayConfiguration();
        var config = input.configuration();
        gateway.validate(connection, config, true);
        if (!prior.issuer().equals(config.issuer()) || !prior.audience().equals(config.audience())) {
            throw new DomainConflictException("error.loginConnection.gateway.identityDomainChanged");
        }
        if (config.equals(prior)) {
            return response(connection, previous);
        }
        var revision = revisions.save(LoginConnectionRevision.createGateway(id, previous.getRevision() + 1, config, actor, clock.instant()));
        recordAudit(connection, actor, "LOGIN_CONNECTION_REVISION_CREATED", revision.getId(), previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    @Transactional(readOnly = true)
    public PageResponse<LoginConnectionRevisionResponse> gatewayRevisions(String org, String id, String actor, int page, int size) {
        authorization.requireAllowed(org, actor, VIEW_LOGIN_CONNECTIONS);
        if (!requireOrganizationConnection(org, id).isGateway()) {
            throw notFound();
        }
        return revisionPage(id, page, size, Set.of());
    }

    @Transactional
    public LoginConnectionResponse createFeishu(String organizationId, FeishuLoginConnectionRequest.Create request,
                                                String actorId) {
        requireMutationAuthority(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireEnabled();
        var configuration = feishuConfiguration(request.configuration());
        Instant now = clock.instant();
        var connection = connections.save(LoginConnection.createOrganizationFeishu(
                organizationId, request.displayName(), actorId, now));
        var revision = revisions.save(LoginConnectionRevision.createFeishu(
                connection.getId(), 1, configuration, null, actorId, now));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_CREATED", revision.getId(), null, "DRAFT", true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createFeishuRevision(String organizationId, String connectionId,
                                                        FeishuLoginConnectionRequest.Revision request,
                                                        String actorId) {
        var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (!connection.isFeishu()) {
            throw notFound();
        }
        requireEditable(connection);
        var previous = requireLatestRevision(connectionId, request.expectedRevisionId());
        var configuration = feishuConfiguration(request.configuration());
        if (configuration.equals(previous.getFeishuConfiguration())) {
            return response(connection, previous);
        }
        var revision = revisions.save(LoginConnectionRevision.createFeishu(
                connectionId, previous.getRevision() + 1, configuration, null, actorId, clock.instant()));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_REVISION_CREATED",
                revision.getId(), previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    private static FeishuConnectionConfiguration feishuConfiguration(FeishuLoginConnectionRequest.Settings settings) {
        return new FeishuConnectionConfiguration(settings.appId(), settings.tenantKeys(),
                settings.authorizeUri(), settings.tokenUri(), settings.userInfoUri());
    }

    @Transactional
    public LoginConnectionResponse createDingTalk(String organizationId, DingTalkLoginConnectionRequest.Create request,
                                                   String actorId) {
        requireMutationAuthority(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireEnabled();
        var configuration = dingtalkConfiguration(request.configuration());
        Instant now = clock.instant();
        var connection = connections.save(LoginConnection.createOrganizationDingTalk(
                organizationId, request.displayName(), actorId, now));
        var revision = revisions.save(LoginConnectionRevision.createDingTalk(
                connection.getId(), 1, configuration, null, actorId, now));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_CREATED", revision.getId(), null, "DRAFT", true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createDingTalkRevision(String organizationId, String connectionId,
                                                           DingTalkLoginConnectionRequest.Revision request,
                                                           String actorId) {
        var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (!connection.isDingtalk()) {
            throw notFound();
        }
        requireEditable(connection);
        var previous = requireLatestRevision(connectionId, request.expectedRevisionId());
        var configuration = dingtalkConfiguration(request.configuration());
        var prior = previous.getDingtalkConfiguration();
        if (prior == null) {
            throw notFound();
        }
        if (!prior.appKey().equals(configuration.appKey())) {
            throw new DomainConflictException("error.loginConnection.dingtalk.identityDomainChanged");
        }
        if (configuration.equals(prior)) {
            return response(connection, previous);
        }
        var revision = revisions.save(LoginConnectionRevision.createDingTalk(
                connectionId, previous.getRevision() + 1, configuration, null, actorId, clock.instant()));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_REVISION_CREATED",
                revision.getId(), previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    private static DingTalkConnectionConfiguration dingtalkConfiguration(DingTalkLoginConnectionRequest.Settings settings) {
        return new DingTalkConnectionConfiguration(settings.appKey(), settings.authorizeUri(), settings.tokenUri(),
                settings.userInfoUri(), settings.corpTokenUri(), settings.corpMemberUri());
    }

    @Transactional
    public LoginConnectionResponse createRevision(
            String organizationId, String connectionId, LoginConnectionRevisionCreateRequest request, String actorId
    ) {
        var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (!LoginConnection.OIDC_ADAPTER_KEY.equals(connection.getAdapterKey())) {
            throw notFound();
        }
        requireEditable(connection);
        var previous = requireLatestRevision(connectionId, request.expectedRevisionId());
        var configuration = new OidcConnectionConfiguration(request.issuer(), request.clientId());
        if (configuration.equals(previous.getConfiguration())) {
            return response(connection, previous);
        }
        var revision = revisions.save(LoginConnectionRevision.create(
                connectionId, previous.getRevision() + 1, configuration, null, actorId, clock.instant()));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_REVISION_CREATED",
                revision.getId(), previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createLdapRevision(String organizationId, String connectionId,
                                                      LdapLoginConnectionRequest.Revision request, String actorId) {
        var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (!connection.isLdap()) {
            throw notFound();
        }
        requireEditable(connection);
        var previous = requireLatestRevision(connectionId, request.expectedRevisionId());
        var configuration = ldapConfiguration(organizationId, request.configuration());
        requireSameLdapIdentityDomain(connection, configuration);
        var priorConfiguration = previous.getLdapConfiguration();
        if (configuration.equals(priorConfiguration)) {
            return response(connection, previous);
        }
        Long credential = sameLdapIdentityDomain(configuration, priorConfiguration)
                && configuration.bindDn().equals(priorConfiguration.bindDn())
                ? previous.getSecretBindingVersion() : null;
        var revision = revisions.save(LoginConnectionRevision.createLdap(connectionId, previous.getRevision() + 1,
                configuration, credential, actorId, clock.instant()));
        invalidateLdapTests(connection, revision.getId());
        recordAudit(connection, actorId, "LOGIN_CONNECTION_REVISION_CREATED",
                revision.getId(), previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    @Transactional
    public LoginConnectionResponse createCasRevision(String organizationId, String connectionId,
                                                     CasLoginConnectionRequest.Revision request, String actorId) {
        var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (!connection.isCas()) {
            throw notFound();
        }
        requireEditable(connection);
        var previous = requireLatestRevision(connectionId, request.expectedRevisionId());
        var priorConfiguration = previous.getCasConfiguration();
        var configuration = casConfiguration(request.configuration());
        requireCasService(connection, configuration);
        if (!priorConfiguration.authority().equals(configuration.authority())
                || !Objects.equals(priorConfiguration.subjectAttribute(), configuration.subjectAttribute())) {
            throw new DomainConflictException("error.loginConnection.cas.identityDomainChanged");
        }
        if (configuration.equals(priorConfiguration)) {
            return response(connection, previous);
        }
        var revision = revisions.save(LoginConnectionRevision.createCas(
                connectionId, previous.getRevision() + 1, configuration, actorId, clock.instant()));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_REVISION_CREATED",
                revision.getId(), previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    @Transactional(readOnly = true)
    public PageResponse<LoginConnectionRevisionResponse> ldapRevisions(String organizationId, String connectionId,
                                                                       String actorId, int page, int size) {
        authorization.requireAllowed(organizationId, actorId, VIEW_LOGIN_CONNECTIONS);
        if (!requireOrganizationConnection(organizationId, connectionId).isLdap()) {
            throw notFound();
        }
        var pagination = PageRequest.of(Math.max(0, page), Math.clamp(size, 1, 100));
        var history = revisions.findByConnectionIdOrderByRevisionDesc(connectionId, pagination);
        var checks = probes.ldapChecks(organizationId, connectionId, history.stream().map(LoginConnectionRevision::getId).toList());
        return PageResponse.from(history.map(revision -> revisionResponse(revision, Set.of(), checks)));
    }

    @Transactional(readOnly = true)
    public PageResponse<LoginConnectionRevisionResponse> casRevisions(String organizationId, String connectionId,
                                                                      String actorId, int page, int size) {
        authorization.requireAllowed(organizationId, actorId, VIEW_LOGIN_CONNECTIONS);
        if (!requireOrganizationConnection(organizationId, connectionId).isCas()) {
            throw notFound();
        }
        return revisionPage(connectionId, page, size, Set.of());
    }

    @Transactional(readOnly = true)
    public PageResponse<LoginConnectionRevisionResponse> samlRevisions(String organizationId, String connectionId,
                                                                       String actorId, int page, int size) {
        authorization.requireAllowed(organizationId, actorId, VIEW_LOGIN_CONNECTIONS);
        if (!requireOrganizationConnection(organizationId, connectionId).isSaml()) {
            throw notFound();
        }
        return revisionPage(connectionId, page, size, samlTrust.revoked(organizationId, connectionId));
    }

    private PageResponse<LoginConnectionRevisionResponse> revisionPage(String connectionId, int page, int size, Set<String> revoked) {
        var pagination = PageRequest.of(Math.max(0, page), Math.clamp(size, 1, 100));
        return PageResponse.from(revisions.findByConnectionIdOrderByRevisionDesc(connectionId, pagination)
                .map(revision -> revisionResponse(revision, revoked, Map.of())));
    }

    @Transactional
    public LoginConnectionResponse writeSecret(
            String organizationId, String connectionId, String revisionId, LoginConnectionSecretRequest request,
            String actorId
    ) {
        LoginConnection connection = lockConnection(organizationId, connectionId, actorId, ROTATE_LOGIN_SECRETS);
        if (connection.isCas() || connection.isSaml() || connection.isGateway()) {
            throw notFound();
        }
        requireEditable(connection);
        LoginConnectionRevision previous = requireLatestRevision(connectionId, revisionId);
        Instant now = clock.instant();
        byte[] plaintext = request.clientSecret().getBytes(StandardCharsets.UTF_8);
        long version;
        try {
            version = connection.isLdap() ? secrets.writeLdap(organizationId, connectionId, actorId, plaintext, now)
                    : connection.workplace() != null ? secrets.writeWorkplace(organizationId, connectionId, actorId, plaintext, now)
                    : secrets.write(organizationId, connectionId, actorId, plaintext, now);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
        var revision = revisions.save(connection.isLdap()
                ? LoginConnectionRevision.createLdap(connectionId, previous.getRevision() + 1,
                        previous.getLdapConfiguration(), version, actorId, now)
                : connection.isFeishu()
                ? LoginConnectionRevision.createFeishu(connectionId, previous.getRevision() + 1,
                        previous.getFeishuConfiguration(), version, actorId, now)
                : connection.workplace() != null
                ? LoginConnectionRevision.createWorkplace(connectionId, previous.getRevision() + 1,
                        workplace.withCurrentCallback(connection, previous.getWorkplaceConfiguration()), version, actorId, now)
                : connection.isDingtalk()
                ? LoginConnectionRevision.createDingTalk(connectionId, previous.getRevision() + 1,
                        previous.getDingtalkConfiguration(), version, actorId, now)
                : LoginConnectionRevision.create(connectionId, previous.getRevision() + 1,
                        previous.getConfiguration(), version, actorId, now));
        if (connection.isLdap()) {
            invalidateLdapTests(connection, revision.getId());
        }
        recordAudit(connection, actorId, "LOGIN_CONNECTION_SECRET_WRITTEN", revision.getId(),
                previous.getId(), revision.getId(), true);
        return response(connection, revision);
    }

    public OidcMetadataDiscoveryResponse discoverOidcMetadata(String metadataUrl) {
        try {
            var metadata = oidcProbe.discover(metadataUrl);
            return new OidcMetadataDiscoveryResponse(metadata.issuer(), metadata.authorizationEndpoint(),
                    metadata.tokenEndpoint(), metadata.jwksUri());
        } catch (OidcConnectionProbe.Failure failure) {
            throw new DomainBadRequestException("error.loginConnection.oidc.metadata");
        }
    }

    public LoginConnectionTestResponse testRevision(String organizationId, String connectionId, String revisionId, String actorId) {
        return runCheck(organizationId, connectionId, revisionId, actorId, null);
    }

    public LoginConnectionTestResponse checkLdapEmployee(String organizationId, String connectionId, String revisionId,
                                                         String actorId, String username) {
        return runCheck(organizationId, connectionId, revisionId, actorId, Objects.requireNonNull(username));
    }

    private void invalidateLdapTests(LoginConnection connection, String revisionId) {
        probes.invalidateLdapChecks(connection.getOrganizationId(), connection.getId(), revisionId);
        connection.recordFailedTest(connection.getLastTestedRevisionId(), clock.instant());
    }

    private LoginConnectionTestResponse runCheck(String organizationId, String connectionId, String revisionId,
                                                   String actorId, String username) {
        boolean employee = username != null;
        Instant started = clock.instant();
        var target = transactions.execute(transaction -> {
            var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
            if (employee && !connection.isLdap()) {
                throw notFound();
            }
            if (connection.isGateway()) {
                throw new DomainConflictException("error.loginConnection.gateway.trialRequired");
            }
            if (connection.isSaml()) {
                throw new DomainConflictException("error.loginConnection.saml.trialRequired");
            }
            requireEditable(connection);
            var candidate = requireTestableRevision(connection, revisionId);
            String service = requireProbeConfiguration(connection, candidate);
            if (!connection.isLdap()) {
                return new ProbeTarget(candidate, service, null, null, false);
            }
            boolean rejected = !isLdapApproved(organizationId, candidate.getLdapConfiguration());
            if (!employee) {
                invalidateLdapTests(connection, revisionId);
            } else if (!rejected) {
                requireSuccessfulProbe(connection, revisionId);
            }
            var checks = ldapChecks(connection, revisionId);
            var previous = employee ? checks.employee() : checks.connection();
            long version = probes.beginLdapCheck(organizationId, connectionId, revisionId, requestIds.current(), started, employee);
            return new ProbeTarget(candidate, null, version, previous == null ? "UNTESTED" : previous.status(), rejected);
        });
        String failure = target.rejected() ? LDAP_TARGET : remoteIo.execute(() -> {
            var revision = target.revision();
            try {
                if (target.casService() != null) {
                    cas.probe(revision.getCasConfiguration(), target.casService());
                } else if (revision.getLdapConfiguration() != null) {
                    var credential = secretReader.readLdap(organizationId, connectionId, revision.getSecretBindingVersion());
                    if (credential.isEmpty()) {
                        return "LDAP_SERVICE_BIND";
                    }
                    if (employee) {
                        ldap.lookup(revision.getLdapConfiguration(), credential.get(), username);
                    } else {
                        ldap.probe(revision.getLdapConfiguration(), credential.get());
                    }
                } else if (revision.getFeishuConfiguration() != null) {
                    var credential = secretReader.read(organizationId, connectionId,
                            revision.getSecretBindingVersion());
                    if (credential.isEmpty()) {
                        return "INVALID_CONFIGURATION";
                    }
                    feishuProtocol.verifyAppCredentials(revision.getFeishuConfiguration(), credential.get());
                } else if (revision.getWorkplaceConfiguration() != null) {
                    var credential = secretReader.readWorkplace(organizationId, connectionId, revision.getSecretBindingVersion());
                    if (credential.isEmpty()) return "INVALID_CONFIGURATION";
                    workplaceClient.probe(revision.getWorkplaceConfiguration(), credential.get());
                } else if (revision.getDingtalkConfiguration() != null) {
                    var credential = secretReader.read(organizationId, connectionId,
                            revision.getSecretBindingVersion());
                    if (credential.isEmpty()) {
                        return "INVALID_CONFIGURATION";
                    }
                    dingtalkProtocol.verifyAppCredentials(revision.getDingtalkConfiguration(), credential.get());
                } else {
                    oidcProbe.verify(revision.getConfiguration());
                }
                return null;
            } catch (OidcConnectionProbe.Failure failed) {
                return failed.getReason().name();
            } catch (LdapDirectoryException failed) {
                return failed.diagnosticCode();
            } catch (CasProtocolException failed) {
                return failed.reason().name();
            } catch (FeishuProtocolException failed) {
                return failed.getMessage();
            } catch (WorkplaceProtocolClient.Failure failed) {
                return failed.reason().name();
            } catch (DingTalkProtocolException failed) {
                return failed.getMessage();
            } catch (IllegalStateException unavailable) {
                if (revision.getLdapConfiguration() == null) {
                    throw unavailable;
                }
                return "LDAP_UNAVAILABLE";
            }
        });
        var response = transactions.execute(transaction -> {
            LoginConnection connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
            requireEditable(connection);
            var revision = requireTestableRevision(connection, revisionId);
            requireProbeConfiguration(connection, revision);
            boolean withdrawn = connection.isLdap() && !target.rejected()
                    && !isLdapApproved(organizationId, revision.getLdapConfiguration());
            String reason = withdrawn ? LDAP_TARGET : failure;
            String before = target.previousStatus();
            Instant checkedAt = clock.instant();
            boolean success = reason == null;
            if (!employee) {
                if (success && connection.workplace() == null) {
                    connection.recordSuccessfulTest(revisionId, checkedAt);
                } else if (!success) {
                    connection.recordFailedTest(revisionId, checkedAt);
                }
            }
            String result = success ? "SUCCEEDED" : "FAILED";
            var previousProbe = probes.find(organizationId, connectionId, revisionId).orElse(null);
            String maskedSubject = connection.isDingtalk() && !employee && previousProbe != null
                    ? previousProbe.maskedSubject() : null;
            var outcome = new ProbeOutcome(result, reason, checkedAt, maskedSubject, requestIds.current());
            if (target.ldapVersion() != null) {
                if (!probes.completeLdapCheck(organizationId, connectionId, revisionId, employee, target.ldapVersion(), outcome)) {
                    throw new DomainConflictException("error.loginConnection.revision.changed");
                }
                // Only the current employee attempt may invalidate the base result it depended on.
                if (employee && LDAP_TARGET.equals(reason)) {
                    connection.recordFailedTest(revisionId, checkedAt);
                    probes.record(organizationId, connectionId, revisionId, requestIds.current(), started, outcome);
                }
            } else {
                before = probes.find(organizationId, connectionId, revisionId).map(ProbeOutcome::status).orElse("UNTESTED");
                probes.record(organizationId, connectionId, revisionId, requestIds.current(), started, outcome);
            }
            recordAudit(connection, actorId, employee ? "LDAP_EMPLOYEE_CHECKED" : "LOGIN_CONNECTION_TESTED",
                    revisionId, before, result, success);
            // Commit the failed check before rejecting a result obtained under withdrawn approval.
            return withdrawn ? null : new LoginConnectionTestResponse(success, revisionId, reason, checkedAt);
        });
        if (response == null) {
            throw new DomainBadRequestException("error.loginConnection.ldap.invalidConfiguration");
        }
        return response;
    }

    private LdapChecks ldapChecks(LoginConnection connection, String revisionId) {
        return probes.ldapChecks(connection.getOrganizationId(), connection.getId(), Set.of(revisionId))
                .getOrDefault(revisionId, LdapChecks.EMPTY);
    }

    private void requireSuccessfulProbe(LoginConnection connection, String revisionId) {
        if (connection.isDingtalk()) {
            DingTalkLiveTrialGate.require(connection, revisionId, probes);
            return;
        }
        if (!revisionId.equals(connection.getLastTestedRevisionId()) || probes.find(connection.getOrganizationId(),
                connection.getId(), revisionId).filter(ProbeOutcome::succeeded).isEmpty()) {
            throw new DomainConflictException("error.loginConnection.revision.notTested");
        }
    }

    private void requireEmployeeCheck(LoginConnection connection, LoginConnectionRevision revision) {
        if (connection.isLdap() && (revision.getLdapConfiguration().directoryType() == LdapDirectoryType.AUTHENTIK
                || revision.getLdapConfiguration().directoryType() == LdapDirectoryType.CUSTOM)) {
            var checks = ldapChecks(connection, revision.getId());
            if (checks.connection() == null || !checks.connection().succeeded()
                    || checks.employee() == null || !checks.employee().succeeded()) {
                throw new DomainConflictException("error.loginConnection.ldap.employeeCheckRequired");
            }
        }
    }

    @Transactional
    public void recordWorkplaceTrial(WorkplaceLoginService.Transaction trial, String actorId,
                                     String failure, String maskedSubject) {
        var connection = lockConnection(trial.organizationId(), trial.connectionId(), actorId, MANAGE_LOGIN_CONNECTIONS);
        workplace.requireTrial(connection, trial.revisionId(), trial.revokedAt());
        var now = clock.instant();
        boolean passed = failure == null;
        if (passed) connection.recordSuccessfulTest(trial.revisionId(), now);
        else connection.recordFailedTest(trial.revisionId(), now);
        String outcome = passed ? "SUCCEEDED" : "FAILED";
        probes.record(trial.organizationId(), trial.connectionId(), trial.revisionId(), requestIds.current(), now,
                new ProbeOutcome(outcome, failure, now, maskedSubject, requestIds.current()));
        recordAudit(connection, actorId, "LOGIN_CONNECTION_TESTED", trial.revisionId(), "MEMBER_TRIAL", outcome, passed);
    }

    @Transactional
    public LoginConnectionResponse activate(String organizationId, String connectionId, String revisionId, String actorId) {
        LoginConnection connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireEditable(connection);
        LoginConnectionRevision revision = requireTestableRevision(connection, revisionId);
        if (connection.isLdap()) {
            requireLdapApproval(organizationId, revision.getLdapConfiguration());
        }
        if (connection.isSaml()) {
            if (connection.getStatus() == LoginConnectionStatus.ACTIVE && revisionId.equals(connection.getActiveRevisionId())) {
                throw new DomainConflictException("error.loginConnection.revision.changed");
            }
            samlTrust.usable(connection, revision.getSamlConfiguration(), true);
            saml.signingKey(connection, revision);
        } else if (connection.isGateway()) {
            gateway.validate(connection, revision.getGatewayConfiguration(), true);
        } else {
            requireProbeConfiguration(connection, revision);
        }
        requireSuccessfulProbe(connection, revisionId);
        requireEmployeeCheck(connection, revision);
        if (connection.getStatus() != LoginConnectionStatus.ACTIVE || !revisionId.equals(connection.getActiveRevisionId())) {
            String before = connection.getStatus().name();
            Instant now = clock.instant();
            if (connection.getActiveRevisionId() != null && !revisionId.equals(connection.getActiveRevisionId())) {
                sessionOrigins.revokeForConnection(organizationId, connectionId, now);
            }
            connection.activate(revisionId, now);
            recordAudit(connection, actorId, "LOGIN_CONNECTION_ACTIVATED", revisionId,
                    before, connection.getStatus().name(), true);
            loginPolicy.autoSuspendIfRequired(organizationId, connectionId, revisionId,
                    "CONNECTION_ACTIVATED", actorId);
        }
        return response(connection, connection.isLdap() || connection.isCas() ? latestRevision(connectionId) : revision);
    }

    @Transactional
    public LoginConnectionResponse suspend(String organizationId, String connectionId, String actorId) {
        var connection = lockConnectionForRevocation(organizationId, connectionId, actorId);
        if (connection.getStatus() != LoginConnectionStatus.SUSPENDED) {
            String before = connection.getStatus().name();
            Instant now = clock.instant();
            connection.suspend(now);
            sessionOrigins.revokeForConnection(organizationId, connectionId, now);
            recordAudit(connection, actorId, "LOGIN_CONNECTION_SUSPENDED", connection.getActiveRevisionId(),
                    before, connection.getStatus().name(), true);
            loginPolicy.autoSuspendIfRequired(organizationId, connectionId, connection.getActiveRevisionId(),
                    "CONNECTION_SUSPENDED", actorId);
        }
        return response(connection, latestRevision(connectionId));
    }

    @Transactional
    public LoginConnectionResponse resume(String organizationId, String connectionId, String revisionId, String actorId) {
        var connection = lockConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (connection.isLdap()) {
            var revision = requireRevision(connectionId, revisionId);
            requireCredential(revision);
            requireLdapApproval(organizationId, revision.getLdapConfiguration());
            requireEmployeeCheck(connection, revision);
        } else if (connection.isCas()) {
            requireCasService(connection, requireRevision(connectionId, revisionId).getCasConfiguration());
        } else if (connection.isSaml()) {
            var revision = requireRevision(connectionId, revisionId);
            samlTrust.usable(connection, revision.getSamlConfiguration(), false);
            saml.signingKey(connection, revision);
        } else if (connection.isDingtalk()) {
            var revision = requireRevision(connectionId, revisionId);
            requireCredential(revision);
        } else if (connection.workplace() != null) {
            requireProbeConfiguration(connection, requireRevision(connectionId, revisionId));
        } else if (connection.isGateway()) {
            gateway.validate(connection, requireRevision(connectionId, revisionId).getGatewayConfiguration(), false);
        }
        if (connection.resume(revisionId, clock.instant())) {
            recordAudit(connection, actorId, "LOGIN_CONNECTION_RESUMED", revisionId,
                    LoginConnectionStatus.SUSPENDED.name(), LoginConnectionStatus.ACTIVE.name(), true);
            loginPolicy.autoSuspendIfRequired(organizationId, connectionId, revisionId,
                    "CONNECTION_RESUMED", actorId);
        }
        return response(connection, latestRevision(connectionId));
    }

    @Transactional
    public LoginConnectionResponse disable(String organizationId, String connectionId, String actorId) {
        var connection = lockConnectionForRevocation(organizationId, connectionId, actorId);
        if (connection.getStatus() != LoginConnectionStatus.DISABLED) {
            String before = connection.getStatus().name();
            String activeRevisionId = connection.getActiveRevisionId();
            Instant now = clock.instant();
            connection.disable(now);
            sessionOrigins.revokeForConnection(organizationId, connectionId, now);
            recordAudit(connection, actorId, "LOGIN_CONNECTION_DISABLED", activeRevisionId,
                    before, connection.getStatus().name(), true);
            loginPolicy.autoSuspendIfRequired(organizationId, connectionId, activeRevisionId,
                    "CONNECTION_DISABLED", actorId);
        }
        return response(connection, latestRevision(connectionId));
    }

    private LoginConnection lockConnection(
            String organizationId, String connectionId, String actorId, OrganizationAdministrativeAction action
    ) {
        var connection = lockOrganizationConnection(organizationId, connectionId, actorId, action);
        requireProtocolEnabled(connection);
        return connection;
    }

    private LoginConnection lockConnectionForRevocation(String organizationId, String connectionId, String actorId) {
        var connection = lockOrganizationConnection(organizationId, connectionId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (!connection.isCas() && !connection.isSaml() && !connection.isDingtalk()
                && !connection.isGateway() && connection.workplace() == null) {
            requireProtocolEnabled(connection);
        }
        return connection;
    }

    LoginConnection lockOrganizationConnection(
            String organizationId, String connectionId, String actorId, OrganizationAdministrativeAction action
    ) {
        requireMutationAuthority(organizationId, actorId, action);
        return connections.lockByOrganizationIdAndId(organizationId, connectionId)
                .filter(EnterpriseConnectionAppService::supported).orElseThrow(EnterpriseConnectionAppService::notFound);
    }

    LoginConnection requireOrganizationConnection(String organizationId, String connectionId) {
        return connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(EnterpriseConnectionAppService::supported)
                .orElseThrow(EnterpriseConnectionAppService::notFound);
    }

    private static boolean supported(LoginConnection connection) {
        return connection.isLdap() || connection.isCas() || connection.isSaml() || connection.isFeishu()
                || connection.isGateway() || connection.workplace() != null || connection.isDingtalk()
                || LoginConnection.OIDC_ADAPTER_KEY.equals(connection.getAdapterKey());
    }

    private void requireProtocolEnabled(LoginConnection connection) {
        if (connection.isLdap()) {
            requireLdapEnabled(connection.getOrganizationId());
        } else if (connection.isCas()) {
            requireCasEnabled(connection.getOrganizationId());
        } else if (connection.isSaml()) {
            requireSamlEnabled(connection.getOrganizationId());
        } else if (connection.workplace() != null) {
            workplace.requireEnabled(connection.workplace(), connection.getOrganizationId());
        } else if (connection.isGateway()) {
            if (!gateway.allowsOrganization(connection.getOrganizationId())) {
                throw new DomainNotFoundException("error.loginConnection.management.disabled");
            }
        } else if (connection.isFeishu() || connection.isDingtalk()) {
            requireEnabled();
        } else {
            requireEnabled();
        }
    }

    void requireSamlEnabled(String organizationId) {
        if (!saml.allowsOrganization(organizationId)) {
            throw new DomainNotFoundException("error.loginConnection.management.disabled");
        }
    }

    private boolean allowsLdap(String organizationId) {
        return organizations.findById(organizationId).filter(organization -> organization.getStatus() == OrganizationStatus.ACTIVE
                && ldapSettings.allowsOrganization(organization.getSlug())).isPresent();
    }

    private void requireLdapEnabled(String organizationId) {
        if (!allowsLdap(organizationId)) {
            throw new DomainNotFoundException("error.loginConnection.management.disabled");
        }
    }

    private boolean allowsCas(String organizationId) {
        return organizations.findById(organizationId).filter(organization -> organization.getStatus() == OrganizationStatus.ACTIVE
                && casSettings.allowsOrganization(organization.getSlug())).isPresent();
    }

    private void requireCasEnabled(String organizationId) {
        if (!allowsCas(organizationId)) {
            throw new DomainNotFoundException("error.loginConnection.management.disabled");
        }
    }

    private static CasConnectionConfiguration casConfiguration(CasLoginConnectionRequest.Settings input) {
        try {
            return new CasConnectionConfiguration(input.authority(), input.serverUrl(), input.version(), input.subjectAttribute());
        } catch (CasProtocolException invalid) {
            throw new DomainBadRequestException("error.loginConnection.cas.invalidConfiguration");
        }
    }

    private String requireCasService(LoginConnection connection, CasConnectionConfiguration configuration) {
        try {
            casSettings.validateApproval(configuration);
            return casSettings.callbackUri(connection.getPublicHandle()).toString();
        } catch (CasProtocolException invalid) {
            throw new DomainBadRequestException("error.loginConnection.cas.invalidConfiguration");
        }
    }

    private String casCallbackUrl(LoginConnection connection) {
        try {
            return casSettings.callbackUri(connection.getPublicHandle()).toString();
        } catch (CasProtocolException unavailable) {
            return null;
        }
    }

    private LdapConnectionConfiguration ldapConfiguration(String organizationId, LdapLoginConnectionRequest.Settings input) {
        try {
            var configuration = ldapSettings.loginConfiguration(input.authority(), input.url(), input.directoryType(),
                    input.baseDn(), input.loginAttribute(), input.bindDn());
            requireLdapApproval(organizationId, configuration);
            return configuration;
        } catch (IllegalArgumentException | LdapDirectoryException invalid) {
            throw new DomainBadRequestException("error.loginConnection.ldap.invalidConfiguration");
        }
    }

    private void requireLdapApproval(String organizationId, LdapConnectionConfiguration configuration) {
        if (!isLdapApproved(organizationId, configuration)) {
            throw new DomainBadRequestException("error.loginConnection.ldap.invalidConfiguration");
        }
    }

    private boolean isLdapApproved(String organizationId, LdapConnectionConfiguration configuration) {
        try {
            return organizations.findById(organizationId).filter(organization -> {
                ldapSettings.validateApproval(configuration, organization.getSlug());
                return organization.getStatus() == OrganizationStatus.ACTIVE;
            }).isPresent();
        } catch (LdapDirectoryException invalid) {
            return false;
        }
    }

    private static boolean sameLdapIdentityDomain(LdapConnectionConfiguration first, LdapConnectionConfiguration second) {
        return first.authority().equals(second.authority()) && first.directoryType() == second.directoryType()
                && (first.directoryType() != LdapDirectoryType.CUSTOM
                    || first.stableAttribute().equalsIgnoreCase(second.stableAttribute())
                    && first.userClass().equalsIgnoreCase(second.userClass()));
    }

    private void requireSameLdapIdentityDomain(LoginConnection connection, LdapConnectionConfiguration candidate) {
        if (connection.getActiveRevisionId() != null) {
            var active = requireRevision(connection.getId(), connection.getActiveRevisionId()).getLdapConfiguration();
            if (!sameLdapIdentityDomain(active, candidate)) {
                throw new DomainConflictException("error.loginConnection.ldap.identityDomainChanged");
            }
        }
    }

    void requireMutationAuthority(String organizationId, String actorId, OrganizationAdministrativeAction action) {
        // Lock in the same order as organization membership/role writes before reading the caller's authority.
        organizations.findByIdForWrite(organizationId)
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
        memberships.findCurrentByOrganizationIdAndUserId(organizationId, actorId)
                .ifPresent(member -> {
                    if (!memberships.lockActiveAuthorityForRead(organizationId, member.getId(), actorId,
                            member.getAuthorityVersion())) {
                        throw new DomainForbiddenException("error.organization.permission.denied");
                    }
                });
        authorization.requireAllowed(organizationId, actorId, action);
    }

    private void requireEnabled() {
        if (!settings.isEnabled()) {
            throw new DomainNotFoundException("error.loginConnection.management.disabled");
        }
    }

    LoginConnectionRevision latestRevision(String connectionId) {
        return revisions.findFirstByConnectionIdOrderByRevisionDesc(connectionId)
                .orElseThrow(() -> new DomainNotFoundException("error.loginConnection.revision.notFound"));
    }

    LoginConnectionRevision requireRevision(String connectionId, String revisionId) {
        return revisions.findByConnectionIdAndId(connectionId, revisionId)
                .orElseThrow(() -> new DomainNotFoundException("error.loginConnection.revision.notFound"));
    }

    private LoginConnectionRevision requireTestableRevision(LoginConnection connection, String revisionId) {
        if (connection.isCas()) {
            return requireRevision(connection.getId(), revisionId);
        }
        if (!connection.isLdap()) {
            return requireLatestRevision(connection.getId(), revisionId);
        }
        var revision = requireRevision(connection.getId(), revisionId);
        requireSameLdapIdentityDomain(connection, revision.getLdapConfiguration());
        return revision;
    }

    LoginConnectionRevision requireLatestRevision(String connectionId, String revisionId) {
        LoginConnectionRevision revision = latestRevision(connectionId);
        if (!revision.getId().equals(revisionId)) {
            throw new DomainConflictException("error.loginConnection.revision.changed");
        }
        return revision;
    }

    static void requireEditable(LoginConnection connection) {
        if (connection.getStatus() == LoginConnectionStatus.DISABLED) {
            throw new DomainConflictException("error.loginConnection.status.invalid");
        }
    }

    private static void requireCredential(LoginConnectionRevision revision) {
        if (revision.getSecretBindingVersion() == null) {
            throw new DomainConflictException("error.loginConnection.secret.required");
        }
    }

    private String requireProbeConfiguration(LoginConnection connection, LoginConnectionRevision revision) {
        if (connection.isCas()) {
            return requireCasService(connection, revision.getCasConfiguration());
        }
        requireCredential(revision);
        if (connection.workplace() != null) workplace.requireCurrentConfiguration(connection, revision);
        return null;
    }

    private record ProbeTarget(LoginConnectionRevision revision, String casService, Long ldapVersion,
                               String previousStatus, boolean rejected) {
    }

    private static DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.loginConnection.notFound");
    }

    LoginConnectionResponse response(LoginConnection connection, LoginConnectionRevision revision) {
        var health = probes.find(connection.getOrganizationId(), connection.getId(), revision.getId())
                .map(result -> new LoginConnectionHealthResponse(
                        result.status(), result.failureReason(), result.checkedAt(), result.maskedSubject(), result.requestId()))
                .orElseGet(() -> new LoginConnectionHealthResponse("UNTESTED", null, null, null, null));
        var revoked = connection.isSaml() ? samlTrust.revoked(connection.getOrganizationId(), connection.getId()) : Set.<String>of();
        String activeId = connection.getActiveRevisionId();
        var ids = activeId == null || activeId.equals(revision.getId()) ? Set.of(revision.getId()) : Set.of(revision.getId(), activeId);
        var checks = connection.isLdap() ? probes.ldapChecks(connection.getOrganizationId(), connection.getId(), ids)
                : Map.<String, LdapChecks>of();
        var latest = revisionResponse(revision, revoked, checks);
        LoginConnectionRevisionResponse active = null;
        if (activeId != null) {
            active = activeId.equals(revision.getId()) ? latest
                    : revisions.findByConnectionIdAndId(connection.getId(), activeId)
                            .map(value -> revisionResponse(value, revoked, checks))
                            .orElseThrow(() -> new DomainNotFoundException("error.loginConnection.revision.notFound"));
        }
        String entityId = null;
        String acs = null;
        if (connection.isSaml()) {
            try {
                entityId = samlSettings.spEntityId(connection.getPublicHandle());
                acs = samlSettings.acsUrl(connection.getPublicHandle());
            } catch (DomainBadRequestException unconfigured) {
                // Keep management and emergency suspension available after deployment settings are removed.
            }
        }
        Workplace provider = connection.workplace();
        String callback = provider == null ? null : workplace.callbackForDisplay(connection);
        boolean oidc = !connection.isLdap() && !connection.isCas() && !connection.isSaml()
                && !connection.isGateway() && !connection.isFeishu() && !connection.isDingtalk() && provider == null;
        String oidcCallback = null;
        if (oidc) {
            try {
                oidcCallback = rollout.callbackUri(connection.getPublicHandle()).toString();
            } catch (RuntimeException unconfigured) {
                // Keep management available when the OIDC callback base URI is not configured.
            }
        }
        return new LoginConnectionResponse(connection.getId(), connection.getDisplayName(),
                connection.getStatus().name(), activeId, connection.getLastTestedRevisionId(),
                active, latest, health, connection.getCreatedAt(), connection.getUpdatedAt(),
                provider != null ? provider.name() :
                connection.isSaml() ? "SAML" : connection.isCas() ? "CAS" : connection.isFeishu() ? "FEISHU"
                        : connection.isDingtalk() ? "DINGTALK"
                        : connection.isGateway() ? "GATEWAY"
                        : connection.isLdap() ? "LDAP" : "OIDC",
                connection.isCas() ? casCallbackUrl(connection) : null,
                connection.isDingtalk() ? dingtalkCallbackUrl(connection) : null,
                entityId, acs,
                provider == Workplace.WECOM ? callback : null,
                connection.isGateway() ? gateway.callback(connection) : null,
                oidcCallback);
    }

    private static LoginConnectionTestResponse checkResponse(String revisionId, ProbeOutcome check) {
        return check == null ? null : new LoginConnectionTestResponse(check.succeeded(), revisionId,
                check.failureReason(), check.checkedAt());
    }

    private LoginConnectionRevisionResponse revisionResponse(LoginConnectionRevision revision, Set<String> revoked,
                                                               Map<String, LdapChecks> results) {
        var checks = results.getOrDefault(revision.getId(), LdapChecks.EMPTY);
        var configuration = revision.getConfiguration();
        var ldapConfiguration = revision.getLdapConfiguration();
        var ldapSettings = ldapConfiguration == null ? null : new LdapLoginConnectionRequest.Settings(
                ldapConfiguration.authority(), ldapConfiguration.url(), ldapConfiguration.directoryType(),
                ldapConfiguration.baseDn(), ldapConfiguration.loginAttribute(), ldapConfiguration.bindDn());
        var casConfiguration = revision.getCasConfiguration();
        var casSettings = casConfiguration == null ? null : new CasLoginConnectionRequest.Settings(
                casConfiguration.authority(), casConfiguration.serverUrl(), casConfiguration.version(),
                casConfiguration.subjectAttribute());
        var feishuConfiguration = revision.getFeishuConfiguration();
        var feishuSettings = feishuConfiguration == null ? null : new FeishuLoginConnectionRequest.Settings(
                feishuConfiguration.appId(), feishuConfiguration.tenantKeys(), feishuConfiguration.authorizeUri(),
                feishuConfiguration.tokenUri(), feishuConfiguration.userInfoUri());
        WorkplaceConfiguration internal = revision.getWorkplaceConfiguration();
        var internalSettings = internal == null ? null : new WorkplaceLoginConnectionRequest.Settings(internal.corpId(), internal.appId());
        var dingtalkConfiguration = revision.getDingtalkConfiguration();
        var dingtalkSettings = dingtalkConfiguration == null ? null : new DingTalkLoginConnectionRequest.Settings(
                dingtalkConfiguration.appKey(), dingtalkConfiguration.authorizeUri(), dingtalkConfiguration.tokenUri(),
                dingtalkConfiguration.userInfoUri(), dingtalkConfiguration.corpTokenUri(),
                dingtalkConfiguration.corpMemberUri());
        return new LoginConnectionRevisionResponse(revision.getId(), revision.getRevision(),
                configuration == null ? null : configuration.issuer(),
                configuration == null ? null : configuration.clientId(), revision.getSecretBindingVersion() != null,
                revision.getCreatedAt(), ldapSettings, casSettings, samlTrust.describe(revision.getSamlConfiguration(), revoked),
                feishuSettings, dingtalkSettings,
                internal != null && internal.provider() == Workplace.WECOM ? internalSettings : null,
                revision.getGatewayConfiguration(),
                checkResponse(revision.getId(), checks.connection()),
                checkResponse(revision.getId(), checks.employee()), checks.lastLogin());
    }

    private String dingtalkCallbackUrl(LoginConnection connection) {
        if (!connection.isDingtalk()) {
            return null;
        }
        try {
            return rollout.callbackUri(connection.getPublicHandle()).toString();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    void recordAudit(
            LoginConnection connection, String actorId, String action, String revisionId,
            String from, String to, boolean success
    ) {
        var detail = mapper.createObjectNode().put("revisionId", revisionId).put("from", from).put("to", to);
        audit.recordOrganizationLoginConnection(actorId, action, connection.getOrganizationId(),
                connection.getId(), requestIds.current(), success, detail.toString());
    }
}
