package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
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
        authorization.requireAllowed(organizationId, actorId, VIEW_LOGIN_CONNECTIONS);
        connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(LoginConnection::isLdap).orElseThrow(LdapBindingManagementService::connectionNotFound);
        return PageResponse.from(query.list(organizationId, connectionId,
                PageRequest.of(Math.max(0, page), Math.clamp(size, 1, 100))));
    }

    @Transactional
    public void revoke(String organizationId, String connectionId, String bindingId, String actorId) {
        organizations.findByIdForWrite(organizationId)
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        connections.lockByOrganizationIdAndId(organizationId, connectionId)
                .filter(LoginConnection::isLdap).orElseThrow(LdapBindingManagementService::connectionNotFound);
        var identity = identities.findByOrganizationIdAndId(organizationId, bindingId)
                .filter(value -> connectionId.equals(value.getConnectionId()))
                .orElseThrow(() -> new DomainNotFoundException("error.ldapBinding.notFound"));
        if (identity.revoke(clock.instant())) {
            identities.saveAndFlush(identity);
            var detail = mapper.createObjectNode().put("bindingId", bindingId).put("userId", identity.getUserId());
            audit.recordOrganizationLoginConnection(actorId, "LDAP_BINDING_REVOKED", organizationId, connectionId,
                    requestIds.current(), true, detail.toString());
        }
    }

    private static DomainNotFoundException connectionNotFound() {
        return new DomainNotFoundException("error.loginConnection.notFound");
    }
}
