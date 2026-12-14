package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.LdapBindingResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LdapBindingQueryRepository;
import java.time.Clock;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LdapBindingManagementService {
    private final OrganizationAuthorizationService authorization;
    private final OrganizationRepository organizations;
    private final LoginConnectionRepository connections;
    private final ExternalIdentityRepository identities;
    private final LdapBindingQueryRepository query;
    private final AuditLogService audit;
    private final ObjectMapper mapper;
    private final RequestIdAccessor requestIds;
    private final Clock clock;

    public LdapBindingManagementService(OrganizationAuthorizationService authorization,
            OrganizationRepository organizations, LoginConnectionRepository connections,
            ExternalIdentityRepository identities, LdapBindingQueryRepository query, AuditLogService audit,
            ObjectMapper mapper, RequestIdAccessor requestIds, Clock clock) {
        this.authorization = authorization;
        this.organizations = organizations;
        this.connections = connections;
        this.identities = identities;
        this.query = query;
        this.audit = audit;
        this.mapper = mapper;
        this.requestIds = requestIds;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<LdapBindingResponse> list(String organizationId, String connectionId, String actorId,
                                                  int page, int size) {
        return list(organizationId, connectionId, actorId, page, size, LoginConnection.LDAP_ADAPTER_KEY);
    }

    @Transactional(readOnly = true)
    public PageResponse<LdapBindingResponse> listCas(String organizationId, String connectionId, String actorId,
                                                     int page, int size) {
        return list(organizationId, connectionId, actorId, page, size, LoginConnection.CAS_ADAPTER_KEY);
    }

    private PageResponse<LdapBindingResponse> list(String organizationId, String connectionId, String actorId,
                                                   int page, int size, String adapterKey) {
        authorization.requireAllowed(organizationId, actorId, VIEW_LOGIN_CONNECTIONS);
        connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(connection -> adapterKey.equals(connection.getAdapterKey()))
                .orElseThrow(LdapBindingManagementService::connectionNotFound);
        return PageResponse.from(query.list(organizationId, connectionId, subjectTypes(adapterKey),
                PageRequest.of(Math.max(0, page), Math.clamp(size, 1, 100))));
    }

    @Transactional
    public void revoke(String organizationId, String connectionId, String bindingId, String actorId) {
        revoke(organizationId, connectionId, bindingId, actorId, LoginConnection.LDAP_ADAPTER_KEY);
    }

    @Transactional
    public void revokeCas(String organizationId, String connectionId, String bindingId, String actorId) {
        revoke(organizationId, connectionId, bindingId, actorId, LoginConnection.CAS_ADAPTER_KEY);
    }

    private void revoke(String organizationId, String connectionId, String bindingId, String actorId, String adapterKey) {
        organizations.findByIdForWrite(organizationId)
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        connections.lockByOrganizationIdAndId(organizationId, connectionId)
                .filter(connection -> adapterKey.equals(connection.getAdapterKey()))
                .orElseThrow(LdapBindingManagementService::connectionNotFound);
        var identity = identities.findByOrganizationIdAndId(organizationId, bindingId)
                .filter(value -> connectionId.equals(value.getConnectionId()))
                .filter(value -> subjectTypes(adapterKey).contains(value.getSubjectType()))
                .orElseThrow(() -> new DomainNotFoundException(LoginConnection.CAS_ADAPTER_KEY.equals(adapterKey)
                        ? "error.casBinding.notFound" : "error.ldapBinding.notFound"));
        if (identity.revoke(clock.instant())) {
            identities.saveAndFlush(identity);
            var detail = mapper.createObjectNode().put("bindingId", bindingId).put("userId", identity.getUserId());
            String action = LoginConnection.CAS_ADAPTER_KEY.equals(adapterKey) ? "CAS_BINDING_REVOKED" : "LDAP_BINDING_REVOKED";
            audit.recordOrganizationLoginConnection(actorId, action, organizationId, connectionId,
                    requestIds.current(), true, detail.toString());
        }
    }

    private static Set<String> subjectTypes(String adapterKey) {
        return switch (adapterKey) {
            case LoginConnection.LDAP_ADAPTER_KEY -> LdapDirectoryType.SUBJECT_TYPES;
            case LoginConnection.CAS_ADAPTER_KEY -> Set.of(SubjectType.CAS.value());
            default -> throw connectionNotFound();
        };
    }

    private static DomainNotFoundException connectionNotFound() {
        return new DomainNotFoundException("error.loginConnection.notFound");
    }
}
