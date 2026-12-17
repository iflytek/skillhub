package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubjectRepository;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LdapRegistrationQueryRepository;
import java.time.Clock;
import org.springframework.stereotype.Service;

@Service
public class GatewayRegistrationService extends StableSubjectRegistrationService {
    private final EnterpriseGatewayConnectionService gatewayConnections;

    public GatewayRegistrationService(OrganizationRepository organizations, OrganizationAuthorizationService authorization,
            OrganizationMembershipRepository memberships, LoginConnectionRepository connections,
            EnterpriseGatewayConnectionService gatewayConnections, ExternalIdentityRepository identities,
            PreProvisionedLoginSubjectRepository claims, LdapRegistrationQueryRepository queries,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock) {
        super(organizations, authorization, memberships, connections, SubjectType.GATEWAY,
                "error.gatewayRegistration.", "GATEWAY", identities, claims, queries, audit, requestIds, clock);
        this.gatewayConnections = gatewayConnections;
    }

    @Override
    protected ActiveRegistrationConnection active(String organizationId, String connectionId) {
        var active = gatewayConnections.requireActive(organizationId, connectionId);
        return new ActiveRegistrationConnection(active.revisionId(), subject -> {
            try {
                return gatewayConnections.coordinate(active, subject);
            } catch (IllegalArgumentException invalid) {
                throw new DomainBadRequestException("error.gatewayRegistration.invalidSubject");
            }
        });
    }
}
