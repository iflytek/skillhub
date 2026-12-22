package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_ORGANIZATION;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicy;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyRepository;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyState;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyResponse;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyResponse.PolicyConnection;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.ActiveProbeStatus;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.OrganizationLoginPolicyQueryRepository;
import com.iflytek.skillhub.repository.OrganizationOnboardingOverviewQueryRepository;
import com.iflytek.skillhub.repository.OrganizationOnboardingOverviewQueryRepository.LoginConnectionEvidence;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Manages organization-level enforced enterprise login policy and its audit trail. */
@Service
public class OrganizationLoginPolicyAppService {

    private static final String ENTERPRISE_ORGANIZATION_ATTRIBUTE = "enterprise.organizationId";

    private final OrganizationAuthorizationService authorization;
    private final OrganizationAuthorizationPolicy authorizationPolicy;
    private final OrganizationRepository organizations;
    private final OrganizationLoginPolicyRepository policies;
    private final OrganizationOnboardingOverviewQueryRepository overview;
    private final OrganizationLoginPolicyQueryRepository queries;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OrganizationLoginPolicyAppService(
            OrganizationAuthorizationService authorization,
            OrganizationAuthorizationPolicy authorizationPolicy,
            OrganizationRepository organizations,
            OrganizationLoginPolicyRepository policies,
            OrganizationOnboardingOverviewQueryRepository overview,
            OrganizationLoginPolicyQueryRepository queries,
            AuditLogService audit,
            RequestIdAccessor requestIds,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.authorization = authorization;
        this.authorizationPolicy = authorizationPolicy;
        this.organizations = organizations;
        this.policies = policies;
        this.overview = overview;
        this.queries = queries;
        this.audit = audit;
        this.requestIds = requestIds;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public OrganizationLoginPolicyResponse get(String organizationId, String actorId,
                                               String sessionOrganizationId, String provider) {
        Set<OrganizationRole> roles = authorization.requireAllowed(organizationId, actorId, VIEW_ORGANIZATION);
        OrganizationLoginPolicy policy = policies.findById(organizationId).orElse(null);
        boolean enterpriseSession = organizationId.equals(sessionOrganizationId)
                && provider != null && provider.startsWith("enterprise-");
        return buildResponse(organizationId, roles, policy, enterpriseSession);
    }

    @Transactional
    public OrganizationLoginPolicyResponse enable(String organizationId, String actorId, Long expectedVersion,
                                                  String sessionOrganizationId, String provider) {
        Set<OrganizationRole> roles = requireManager(organizationId, actorId);
        requireEnterpriseSession(organizationId, sessionOrganizationId, provider);
        requireActiveOrganization(organizationId);
        OrganizationLoginPolicy policy = policies.lockByOrganizationId(organizationId).orElse(null);
        long currentVersion = policy == null ? 0L : policy.getVersion();
        if (expectedVersion == null || expectedVersion != currentVersion) {
            throw new DomainConflictException("error.organization.loginPolicy.versionConflict");
        }
        OrganizationLoginPolicyResponse current = buildResponse(organizationId, roles, policy, true);
        if (!current.eligible()) {
            throw new DomainConflictException("error.organization.loginPolicy.notEligible", current.blockedReason());
        }
        Instant now = clock.instant();
        OrganizationLoginPolicy previous = policy;
        OrganizationLoginPolicy saved;
        if (policy == null) {
            saved = policies.saveAndFlush(OrganizationLoginPolicy.required(organizationId, actorId, now));
        } else {
            policy.enable(actorId, now);
            saved = policies.saveAndFlush(policy);
        }
        recordAudit(organizationId, actorId, "ORGANIZATION_LOGIN_POLICY_ENABLED",
                detail(previous, saved, null, null, null));
        return buildResponse(organizationId, roles, saved, true);
    }

    @Transactional
    public OrganizationLoginPolicyResponse disable(String organizationId, String actorId, Long expectedVersion,
                                                   String sessionOrganizationId, String provider) {
        Set<OrganizationRole> roles = requireManager(organizationId, actorId);
        requireEnterpriseSession(organizationId, sessionOrganizationId, provider);
        requireActiveOrganization(organizationId);
        OrganizationLoginPolicy policy = policies.lockByOrganizationId(organizationId).orElse(null);
        long currentVersion = policy == null ? 0L : policy.getVersion();
        if (expectedVersion == null || expectedVersion != currentVersion) {
            throw new DomainConflictException("error.organization.loginPolicy.versionConflict");
        }
        if (policy == null || policy.getState() == OrganizationLoginPolicyState.OPTIONAL) {
            return buildResponse(organizationId, roles, policy, true);
        }
        Instant now = clock.instant();
        OrganizationLoginPolicy previous = policy;
        policy.disable(actorId, now);
        OrganizationLoginPolicy saved = policies.saveAndFlush(policy);
        recordAudit(organizationId, actorId, "ORGANIZATION_LOGIN_POLICY_DISABLED",
                detail(previous, saved, null, null, null));
        return buildResponse(organizationId, roles, saved, true);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void autoSuspendIfRequired(String organizationId, String connectionId, String revisionId,
                                      String trigger, String actorId) {
        if (organizationId == null) {
            return;
        }
        OrganizationLoginPolicy policy = policies.lockByOrganizationId(organizationId).orElse(null);
        if (policy == null) {
            return;
        }
        String previousState = policy.getState().name();
        if (!policy.suspendAutomatically(trigger, actorId == null ? "system" : actorId, clock.instant())) {
            return;
        }
        OrganizationLoginPolicy saved = policies.saveAndFlush(policy);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("previousState", previousState);
        detail.put("state", saved.getState().name());
        detail.put("reason", trigger);
        detail.put("connectionId", connectionId);
        detail.put("revisionId", revisionId);
        detail.put("version", saved.getVersion());
        recordAudit(organizationId, actorId == null ? "system" : actorId,
                "ORGANIZATION_LOGIN_POLICY_AUTO_SUSPENDED", json(detail));
    }

    @Transactional
    public OrganizationLoginPolicyResponse breakGlassSuspend(String organizationId, String actorId, String reason) {
        requireActiveOrganization(organizationId);
        OrganizationLoginPolicy policy = policies.lockByOrganizationId(organizationId).orElse(null);
        OrganizationLoginPolicy previous = policy;
        Instant now = clock.instant();
        OrganizationLoginPolicy saved;
        if (policy == null) {
            saved = policies.saveAndFlush(
                    OrganizationLoginPolicy.emergencySuspended(organizationId, reason.trim(), actorId, now));
        } else {
            policy.suspendEmergency(reason.trim(), actorId, now);
            saved = policies.saveAndFlush(policy);
        }
        recordAudit(organizationId, actorId, "ORGANIZATION_LOGIN_POLICY_EMERGENCY_SUSPENDED",
                detail(previous, saved, null, null, reason.trim()));
        return buildResponse(organizationId, Set.of(), saved, false);
    }

    @Transactional
    public OrganizationLoginPolicyResponse breakGlassRestore(String organizationId, String actorId, String reason) {
        requireActiveOrganization(organizationId);
        OrganizationLoginPolicy policy = policies.lockByOrganizationId(organizationId).orElse(null);
        OrganizationLoginPolicy previous = policy;
        Instant now = clock.instant();
        OrganizationLoginPolicy saved;
        if (policy == null) {
            saved = policies.saveAndFlush(OrganizationLoginPolicy.optional(organizationId, actorId, now));
        } else {
            policy.restoreEmergency(actorId, now);
            saved = policies.saveAndFlush(policy);
        }
        recordAudit(organizationId, actorId, "ORGANIZATION_LOGIN_POLICY_EMERGENCY_RESTORED",
                detail(previous, saved, null, null, reason.trim()));
        return buildResponse(organizationId, Set.of(), saved, false);
    }

    private Set<OrganizationRole> requireManager(String organizationId, String actorId) {
        return authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
    }

    private void requireEnterpriseSession(String organizationId, String sessionOrganizationId, String provider) {
        if (!organizationId.equals(sessionOrganizationId)
                || provider == null || !provider.startsWith("enterprise-")) {
            throw new DomainForbiddenException("error.organization.loginPolicy.enterpriseSessionRequired");
        }
    }

    private Organization requireActiveOrganization(String organizationId) {
        Organization organization = organizations.findById(organizationId)
                .orElseThrow(() -> new DomainNotFoundException("error.organization.loginPolicy.organizationUnavailable"));
        if (organization.getStatus() != OrganizationStatus.ACTIVE) {
            throw new DomainConflictException("error.organization.loginPolicy.organizationUnavailable");
        }
        return organization;
    }

    private OrganizationLoginPolicyResponse buildResponse(String organizationId, Set<OrganizationRole> roles,
                                                          OrganizationLoginPolicy policy,
                                                          boolean enterpriseSessionVerified) {
        List<LoginConnectionEvidence> evidence = overview.loginConnections(organizationId);
        boolean eligible = evidence.stream().anyMatch(OrganizationLoginPolicyAppService::connectionEligible);
        String blockedReason = eligible ? null : blockedReason(evidence);
        List<PolicyConnection> connections = evidence.stream()
                .map(row -> new PolicyConnection(row.id(), row.displayName(), row.protocol().name(), row.status().name(),
                        row.activeRevisionId(), row.activeRevisionNumber(), row.activeProbeStatus().name(),
                        row.activeRevisionLastSuccessfulLoginAt(), row.lastSuccessfulLoginAt()))
                .toList();
        OrganizationLoginPolicyState state = policy == null
                ? OrganizationLoginPolicyState.OPTIONAL : policy.getState();
        return new OrganizationLoginPolicyResponse(
                organizationId,
                state.name(),
                state == OrganizationLoginPolicyState.REQUIRED,
                eligible,
                blockedReason,
                authorizationPolicy.isAllowed(roles, MANAGE_LOGIN_CONNECTIONS),
                enterpriseSessionVerified,
                policy == null ? null : policy.getSuspendedReason(),
                policy == null ? null : policy.getSuspendedAt(),
                policy == null ? null : policy.getUpdatedBy(),
                policy == null ? null : policy.getUpdatedAt(),
                policy == null ? 0L : policy.getVersion(),
                queries.activeMemberCount(organizationId),
                queries.unboundMemberCount(organizationId),
                connections
        );
    }

    private static boolean connectionEligible(LoginConnectionEvidence row) {
        return row.status() == LoginConnectionStatus.ACTIVE
                && row.activeRevisionId() != null
                && row.activeProbeStatus() == ActiveProbeStatus.SUCCEEDED
                && row.activeRevisionLastSuccessfulLoginAt() != null;
    }

    private static String blockedReason(List<LoginConnectionEvidence> rows) {
        boolean activeConnection = rows.stream().anyMatch(row -> row.status() == LoginConnectionStatus.ACTIVE
                && row.activeRevisionId() != null);
        if (!activeConnection) {
            return "NO_ACTIVE_CONNECTION";
        }
        boolean probed = rows.stream().anyMatch(row -> row.status() == LoginConnectionStatus.ACTIVE
                && row.activeRevisionId() != null
                && row.activeProbeStatus() == ActiveProbeStatus.SUCCEEDED);
        return probed ? "TRIAL_REQUIRED" : "PROBE_REQUIRED";
    }

    private void recordAudit(String organizationId, String actorId, String action, String detailJson) {
        audit.recordOrganizationAdministration(actorId, action, organizationId, "LOGIN_POLICY",
                requestIds.current(), detailJson);
    }

    private String detail(OrganizationLoginPolicy previous, OrganizationLoginPolicy current,
                          String connectionId, String revisionId, String reason) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("previousState", previous == null ? OrganizationLoginPolicyState.OPTIONAL.name()
                : previous.getState().name());
        detail.put("state", current.getState().name());
        detail.put("version", current.getVersion());
        if (current.getSuspendedReason() != null) {
            detail.put("reason", current.getSuspendedReason());
        }
        if (reason != null) {
            detail.put("reason", reason);
        }
        if (connectionId != null) {
            detail.put("connectionId", connectionId);
        }
        if (revisionId != null) {
            detail.put("revisionId", revisionId);
        }
        return json(detail);
    }

    private String json(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Unable to serialize organization login policy audit detail", failure);
        }
    }
}
