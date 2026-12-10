package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;

import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeResponse;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeSummary;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository.RegistrationVisibility;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrganizationDirectoryEmployeeAppService {
    private static final int MAX_PAGE_SIZE = 100;

    private final OrganizationDirectoryEmployeeView view;
    private final OrganizationAuthorizationPolicy policy;
    private final OrganizationDirectoryEmployeeQueryRepository employees;
    private final OidcPreauthorizationService preauthorizations;

    public OrganizationDirectoryEmployeeAppService(OrganizationDirectoryEmployeeView view, OrganizationAuthorizationPolicy policy,
            OrganizationDirectoryEmployeeQueryRepository employees, OidcPreauthorizationService preauthorizations) {
        this.view = view;
        this.policy = policy;
        this.employees = employees;
        this.preauthorizations = preauthorizations;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<OrganizationDirectoryEmployeeSummary> list(String organizationId, String actorId, int page, int size,
                                                                    String query) {
        var roles = view.requireAllowed(organizationId, actorId);
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new DomainBadRequestException("error.pagination.invalid", MAX_PAGE_SIZE);
        }
        return employees.list(organizationId, query == null ? "" : query.strip(), page, size,
                registrationVisibility(organizationId, policy.isAllowed(roles, MANAGE_LOGIN_CONNECTIONS)));
    }

    @Transactional(readOnly = true)
    public OrganizationDirectoryEmployeeResponse get(String organizationId, String membershipId, String actorId) {
        var roles = view.requireAllowed(organizationId, actorId);
        return employees.find(organizationId, membershipId,
                        registrationVisibility(organizationId, policy.isAllowed(roles, MANAGE_LOGIN_CONNECTIONS)),
                        policy.isAllowed(roles, VIEW_DIRECTORY_CONNECTIONS))
                .orElseThrow(OrganizationDirectoryEmployeeView::notFound);
    }

    private RegistrationVisibility registrationVisibility(String organizationId, boolean canManage) {
        if (!canManage) {
            return RegistrationVisibility.HIDDEN;
        }
        return preauthorizations.registrationEnabled(organizationId)
                ? RegistrationVisibility.REGISTRATION_ENABLED : RegistrationVisibility.WITHDRAW_ONLY;
    }
}
