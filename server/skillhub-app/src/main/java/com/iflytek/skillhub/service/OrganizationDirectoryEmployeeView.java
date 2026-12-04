package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_MEMBERS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_ORGANIZATION;

import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository.Member;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
class OrganizationDirectoryEmployeeView {
    private final OrganizationAuthorizationService authorization;
    private final OrganizationAuthorizationPolicy policy;
    private final OrganizationDirectoryEmployeeQueryRepository employees;

    OrganizationDirectoryEmployeeView(OrganizationAuthorizationService authorization, OrganizationAuthorizationPolicy policy,
                                      OrganizationDirectoryEmployeeQueryRepository employees) {
        this.authorization = authorization;
        this.policy = policy;
        this.employees = employees;
    }

    Set<OrganizationRole> requireAllowed(String organizationId, String actorId) {
        var roles = authorization.requireAllowed(organizationId, actorId, VIEW_ORGANIZATION);
        if (!policy.isAllowed(roles, MANAGE_LOGIN_CONNECTIONS)) {
            policy.requireAllowed(roles, VIEW_MEMBERS);
        }
        return roles;
    }

    Member requireMember(String organizationId, String membershipId) {
        return employees.findMember(organizationId, membershipId).orElseThrow(OrganizationDirectoryEmployeeView::notFound);
    }

    static DomainNotFoundException notFound() {
        return new DomainNotFoundException("error.organization.membership.not-found");
    }
}
