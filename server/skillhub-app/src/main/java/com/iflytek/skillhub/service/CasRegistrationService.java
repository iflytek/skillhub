package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException;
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
public class CasRegistrationService extends StableSubjectRegistrationService {
    private final EnterpriseCasConnectionService casConnections;

    public CasRegistrationService(OrganizationRepository organizations, OrganizationAuthorizationService authorization,
            OrganizationMembershipRepository memberships, LoginConnectionRepository connections,
            EnterpriseCasConnectionService casConnections, ExternalIdentityRepository identities,
            PreProvisionedLoginSubjectRepository claims, LdapRegistrationQueryRepository queries,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock) {
        super(organizations, authorization, memberships, connections, SubjectType.CAS,
                "error.casRegistration.", "CAS", identities, claims, queries, audit, requestIds, clock);
        this.casConnections = casConnections;
    }

    @Override
    protected ActiveRegistrationConnection active(String organizationId, String connectionId) {
        var active = casConnections.requireActive(organizationId, connectionId);
        return new ActiveRegistrationConnection(active.revisionId(), subject -> {
            try {
                CasConnectionConfiguration.validateSubject(subject);
                return casConnections.coordinate(active, subject);
            } catch (IllegalArgumentException | CasProtocolException invalid) {
                throw new DomainBadRequestException("error.casRegistration.invalidSubject");
            }
        });
    }
}
