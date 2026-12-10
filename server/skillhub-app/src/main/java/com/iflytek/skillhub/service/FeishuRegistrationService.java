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

/** Pre-registers Feishu open_id subjects so the first login can only claim its intended member. */
@Service
public class FeishuRegistrationService extends StableSubjectRegistrationService {
    private final EnterpriseFeishuConnectionService feishuConnections;

    public FeishuRegistrationService(
            OrganizationRepository organizations,
            OrganizationAuthorizationService authorization,
            OrganizationMembershipRepository memberships,
            LoginConnectionRepository connections,
            EnterpriseFeishuConnectionService feishuConnections,
            ExternalIdentityRepository identities,
            PreProvisionedLoginSubjectRepository claims,
            LdapRegistrationQueryRepository queries,
            AuditLogService audit,
            RequestIdAccessor requestIds,
            Clock clock
    ) {
        super(organizations, authorization, memberships, connections, SubjectType.FEISHU,
                "error.feishuRegistration.", "FEISHU", identities, claims, queries, audit, requestIds, clock);
        this.feishuConnections = feishuConnections;
    }

    @Override
    protected ActiveRegistrationConnection active(String organizationId, String connectionId) {
        var active = feishuConnections.requireActive(organizationId, connectionId);
        return new ActiveRegistrationConnection(active.revisionId(), subject -> {
            try {
                return feishuConnections.coordinate(active, subject);
            } catch (IllegalArgumentException invalid) {
                throw new DomainBadRequestException("error.feishuRegistration.invalidSubject");
            }
        });
    }
}
