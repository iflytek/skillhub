package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubjectRepository;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LdapRegistrationQueryRepository;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The registration URL selects a provider. The connection and the subject must have that same type. */
public class WorkplaceRegistrationService extends StableSubjectRegistrationService {
    private final Workplace provider;
    private final WorkplaceConnections workplace;

    @Configuration(proxyBeanMethods = false)
    record Registrations(OrganizationRepository organizations, OrganizationAuthorizationService authorization,
                         OrganizationMembershipRepository memberships, LoginConnectionRepository connections,
                         ExternalIdentityRepository identities, PreProvisionedLoginSubjectRepository claims,
                         LdapRegistrationQueryRepository queries, AuditLogService audit,
                         RequestIdAccessor requestIds, Clock clock, WorkplaceConnections workplace) {
        @Bean WorkplaceRegistrationService dingtalkRegistration() {
            return new WorkplaceRegistrationService(Workplace.DINGTALK, this);
        }
        @Bean WorkplaceRegistrationService wecomRegistration() {
            return new WorkplaceRegistrationService(Workplace.WECOM, this);
        }
    }

    WorkplaceRegistrationService(Workplace provider, Registrations services) {
        super(services.organizations(), services.authorization(), services.memberships(), services.connections(),
                provider.type(), "error.workplaceRegistration.", provider.name(), services.identities(), services.claims(),
                services.queries(), services.audit(), services.requestIds(), services.clock());
        this.provider = provider;
        this.workplace = services.workplace();
    }

    @Override
    protected ActiveRegistrationConnection active(String organizationId, String connectionId) {
        var revision = workplace.active(organizationId, connectionId, provider);
        return new ActiveRegistrationConnection(revision.getId(), subject -> {
            try {
                return revision.getWorkplaceConfiguration().coordinate(organizationId, connectionId, subject);
            } catch (IllegalArgumentException invalid) {
                throw new DomainBadRequestException("error.workplaceRegistration.invalidSubject");
            }
        });
    }
}
