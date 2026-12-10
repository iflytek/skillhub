package com.iflytek.skillhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationDomain;
import com.iflytek.skillhub.domain.organization.OrganizationDomainProofLookupException;
import com.iflytek.skillhub.domain.organization.OrganizationDomainProofResolver;
import com.iflytek.skillhub.domain.organization.OrganizationDomainStatus;
import com.iflytek.skillhub.domain.organization.OrganizationDomainVerificationMethod;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationRoleBinding;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.ratelimit.InMemorySlidingWindowRateLimiter;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {"skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
class OrganizationDomainVerificationRateLimitTest {
    @Autowired MockMvc mvc;
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transactions;
    @Autowired Clock clock;
    @MockitoBean OrganizationDomainProofResolver dns;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService search;
    @MockitoSpyBean InMemorySlidingWindowRateLimiter limiter;

    @Test
    void verificationLimitsEachSessionAdministratorAcrossTenantsBeforeDns() throws Exception {
        var claim = pendingClaim("quota.example", "first-admin", "second-admin");
        var other = pendingClaim("other.example", "other-admin", "first-admin");
        String record = claim.verificationRecordName();
        when(dns.resolveTxt(record)).thenThrow(new OrganizationDomainProofLookupException());

        mvc.perform(verification(claim, "other-admin")).andExpect(status().isForbidden());
        verifyNoInteractions(dns);

        for (int i = 0; i < 10; i++) {
            mvc.perform(verification(claim, "first-admin"))
                    .andExpect(request().attribute("userId", "first-admin"))
                    .andExpect(status().isServiceUnavailable());
        }
        long firstTenantAudits = auditCount(claim.getOrganizationId());
        long otherTenantAudits = auditCount(other.getOrganizationId());
        for (var denied : List.of(claim, other)) {
            mvc.perform(verification(denied, "first-admin"))
                    .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value(429));
            var stored = entities.find(OrganizationDomain.class, denied.getId());
            assertThat(stored.getStatus()).isEqualTo(OrganizationDomainStatus.PENDING);
            assertThat(stored.getVersion()).isEqualTo(denied.getVersion());
        }
        assertThat(auditCount(claim.getOrganizationId())).isEqualTo(firstTenantAudits);
        assertThat(auditCount(other.getOrganizationId())).isEqualTo(otherTenantAudits);
        verify(dns, times(10)).resolveTxt(record);
        verifyNoMoreInteractions(dns);
        verify(limiter, times(12)).tryAcquire("ratelimit:organization-domain-verify:user:first-admin", 10, 60);

        mvc.perform(verification(claim, "second-admin"))
                .andExpect(request().attribute("userId", "second-admin"))
                .andExpect(status().isServiceUnavailable());
        verify(dns, times(11)).resolveTxt(record);
        verify(limiter).tryAcquire("ratelimit:organization-domain-verify:user:second-admin", 10, 60);
    }

    private long auditCount(String organizationId) {
        return entities.createQuery("select count(a) from AuditLog a where a.organizationId = :org", Long.class)
                .setParameter("org", organizationId).getSingleResult();
    }

    private MockHttpServletRequestBuilder verification(OrganizationDomain claim, String actor) {
        var principal = new PlatformPrincipal(actor, actor, actor + "@example.test", "", "local", Set.of());
        var token = UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(token));
        return post("/api/v1/organizations/{org}/domains/{id}/verify", claim.getOrganizationId(), claim.getId())
                .session(session).with(csrf());
    }

    private OrganizationDomain pendingClaim(String domain, String... administrators) {
        return transactions.execute(tx -> {
            var now = clock.instant();
            String owner = administrators[0];
            for (String admin : administrators) {
                if (entities.find(UserAccount.class, admin) == null) {
                    entities.persist(new UserAccount(admin, admin, admin + "@example.test", ""));
                }
            }
            entities.flush();
            var org = Organization.create(owner, owner, owner, now);
            entities.persist(org);
            entities.flush();
            for (String admin : administrators) {
                var membership = OrganizationMembership.provisioned(org.getId(), MembershipSourceType.MANUAL,
                        admin, admin, null, now);
                membership.activate(admin, now);
                entities.persist(membership);
                entities.persist(OrganizationRoleBinding.grant(org.getId(), admin, OrganizationRole.IDENTITY_ADMIN, owner, now));
            }
            var claim = OrganizationDomain.claim(org.getId(), domain, OrganizationDomainVerificationMethod.DNS_TXT, "digest", now);
            entities.persist(claim);
            return claim;
        });
    }
}
