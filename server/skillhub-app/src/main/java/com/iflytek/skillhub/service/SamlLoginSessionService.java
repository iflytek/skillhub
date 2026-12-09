package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.rbac.PlatformRoleDefaults;
import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginService;
import com.iflytek.skillhub.auth.session.PlatformSessionService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.service.EnterpriseSamlConnectionService.ActiveConnection;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Service;

@Service
public class SamlLoginSessionService {
    private final UserAccountRepository accounts;
    private final UserRoleBindingRepository roles;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final IdentitySessionOriginService origins;
    private final PlatformSessionService sessions;

    public SamlLoginSessionService(UserAccountRepository accounts, UserRoleBindingRepository roles,
            OrganizationRepository organizations, OrganizationMembershipRepository memberships,
            IdentitySessionOriginService origins, PlatformSessionService sessions) {
        this.accounts = accounts;
        this.roles = roles;
        this.organizations = organizations;
        this.memberships = memberships;
        this.origins = origins;
        this.sessions = sessions;
    }

    void login(EnterpriseIdentityAssociationService associations, ActiveConnection connection, IdentityAssertion assertion,
               String email, Runnable checkAuthority, HttpServletRequest request) {
        var principal = new AtomicReference<PlatformPrincipal>();
        String originKey = UUID.randomUUID().toString();
        var association = associations.associateSamlWithAuthorityCheck(assertion, email, checkAuthority,
                bound -> principal.set(recordOrigin(connection, bound, originKey)));
        // Only a committed association and durable origin can replace the original session's principal.
        sessions.establishSession(principal.get(), request);
        var session = request.getSession();
        session.setAttribute(IdentitySessionOriginService.SAML_ORIGIN_KEY_ATTRIBUTE, originKey);
        session.setAttribute("enterprise.organizationId", connection.organizationId());
        session.setAttribute("enterprise.membershipId", association.membershipId());
        session.setAttribute("enterprise.connectionId", connection.connectionId());
    }

    private PlatformPrincipal recordOrigin(ActiveConnection connection, EnterpriseIdentityAssociation association, String originKey) {
        var account = accounts.findLockedFreshById(association.userId()).filter(UserAccount::isActive)
                .filter(user -> !user.isSystemAccount() && user.getMergedToUserId() == null)
                .orElseThrow(SamlBrowserTransactionStore::unavailable);
        var org = organizations.findById(connection.organizationId()).orElseThrow(SamlBrowserTransactionStore::unavailable);
        var member = memberships.findByOrganizationIdAndId(org.getId(), association.membershipId())
                .orElseThrow(SamlBrowserTransactionStore::unavailable);
        if (!memberships.lockActiveAuthorityForRead(org.getId(), member.getId(), account.getId(), member.getAuthorityVersion())) {
            throw SamlBrowserTransactionStore.unavailable();
        }
        origins.recordSaml(originKey, account.getId(), org, member, connection.connectionId(), connection.revisionId(),
                association, connection.revokedAt());
        Set<String> platformRoles = new HashSet<>();
        roles.findByUserId(account.getId()).forEach(role -> platformRoles.add(role.getRole().getCode()));
        return new PlatformPrincipal(account.getId(), account.getDisplayName(), account.getEmail(), account.getAvatarUrl(),
                IdentitySessionOriginService.SAML_PROVIDER_PREFIX + connection.connectionId(),
                PlatformRoleDefaults.withDefaultUserRole(platformRoles));
    }
}
