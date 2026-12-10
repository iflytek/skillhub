package com.iflytek.skillhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationDomainProofLookupException;
import com.iflytek.skillhub.domain.organization.OrganizationDomainProofResolver;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationRoleBinding;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class OrganizationDomainManagementIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired EntityManager entities;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transaction;
    @Autowired Clock clock;
    @MockitoBean OrganizationDomainProofResolver dns;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService search;
    @MockitoSpyBean AuditLogService audit;

    @Test
    void onlyTenantIdentityAdministratorCanListAndChangeClaims() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        var claim = create(tenant, "one.example");
        String row = tenant.path() + "/" + claim.at("/claim/id").asText();
        assertThat(request(get(tenant.path()), null).status()).isEqualTo(401);
        assertThat(request(post(row + "/verify"), null).status()).isEqualTo(401);
        for (Actor denied : List.of(tenant.member(), other.admin(), new Actor(other.member().id(), Set.of("SUPER_ADMIN")))) {
            for (var operation : List.of(get(tenant.path()), post(row + "/verify"),
                    post(tenant.path()).content(body("domain", "two.example")),
                    post(row + "/reissue").content(body("version", 0)),
                    put(row + "/discovery").content(body("enabled", true)), post(row + "/disable"))) {
                var failure = request(operation, denied);
                assertThat(failure.status()).isEqualTo(403);
                assertThat(failure.json().path("data").isNull() || failure.json().path("data").isMissingNode()).isTrue();
            }
        }
        assertThat(request(post(other.path() + "/" + claim.at("/claim/id").asText() + "/verify"), other.admin()).status()).isEqualTo(404);
        verifyNoInteractions(dns);
        var rows = request(get(tenant.path()), tenant.admin()).success();
        assertThat(rows.size()).isOne();
        assertThat(rows.get(0).get("status").asText()).isEqualTo("PENDING");
        assertThat(rows.get(0).has("recordValue") || rows.get(0).has("verificationTokenHash")).isFalse();
    }

    @Test
    void rotationDnsFailuresAndIdempotentActionsLeavePreciseDurableAudit() throws Exception {
        Tenant tenant = tenant();
        assertThat(request(post(tenant.path()).content(body("domain", "localhost")), tenant.admin()).status()).isEqualTo(400);
        var first = create(tenant, "PrOoF.Example.");
        String id = first.at("/claim/id").asText();
        String row = tenant.path() + "/" + id;
        String name = first.path("recordName").asText();
        String old = first.path("recordValue").asText();
        assertThat(name).isEqualTo("_skillhub-verification.proof.example");
        assertThat(first.at("/claim/challengeExpiresAt").isTextual()).isTrue();
        var duplicate = create(tenant, "proof.example");
        assertThat(duplicate.at("/claim/id").asText()).isEqualTo(id);
        assertThat(duplicate.at("/claim/version")).isEqualTo(first.at("/claim/version"));
        assertThat(duplicate.has("recordValue")).isFalse();
        var rotated = request(post(row + "/reissue").content(body("version", first.at("/claim/version").asLong())), tenant.admin()).success();
        String current = rotated.path("recordValue").asText();
        assertThat(!current.isBlank() && !current.equals(old)).isTrue();
        String digest = jdbc.queryForObject("SELECT verification_token_hash FROM organization_domain WHERE id=?", String.class, id);
        assertThat(digest != null && !digest.equals(current)).isTrue();
        when(dns.resolveTxt(name)).thenReturn(List.of(old)).thenThrow(new OrganizationDomainProofLookupException())
                .thenReturn(List.of("unrelated", current));
        var mismatch = request(post(row + "/verify").content(body("observedProof", current)), tenant.admin());
        assertThat(mismatch.status()).isEqualTo(409);
        assertThat(mismatch.message()).contains("TXT");
        var unavailable = request(post(row + "/verify"), tenant.admin());
        assertThat(unavailable.status()).isEqualTo(503);
        assertThat(unavailable.message()).contains("DNS").isNotEqualTo(mismatch.message());
        assertThat(request(get(tenant.path()), tenant.admin()).success().at("/0/status").asText()).isEqualTo("PENDING");
        var verified = request(post(row + "/verify"), tenant.admin()).success();
        assertThat(verified.path("status").asText()).isEqualTo("VERIFIED");
        assertThat(verified.path("verifiedAt").isTextual()).isTrue();
        assertThat(verified.get("discoveryEnabled").asBoolean()).isFalse();
        var repeated = request(post(row + "/verify"), tenant.admin()).success();
        assertThat(repeated.get("status")).isEqualTo(verified.get("status"));
        assertThat(repeated.get("version")).isEqualTo(verified.get("version"));
        for (boolean enabled : List.of(true, true, false)) {
            var switched = request(put(row + "/discovery").content(body("enabled", enabled)), tenant.admin()).success();
            assertThat(switched.get("discoveryEnabled").asBoolean()).isEqualTo(enabled);
            var overview = request(get("/api/v1/organizations/" + tenant.id() + "/onboarding-overview"), tenant.admin()).success();
            assertThat(overview.at("/domains/enabledCount").intValue()).isEqualTo(enabled ? 1 : 0);
        }
        request(post(row + "/disable"), tenant.admin()).success();
        request(post(row + "/disable"), tenant.admin()).success();
        var reclaimed = create(tenant, "proof.example");
        assertThat(reclaimed.at("/claim/id").asText()).isEqualTo(id);
        assertThat(reclaimed.at("/claim/status").asText()).isEqualTo("PENDING");
        String newProof = reclaimed.path("recordValue").asText();
        assertThat(!newProof.isBlank() && !newProof.equals(current)).isTrue();
        assertThat(create(tenant, "proof.example").has("recordValue")).isFalse();
        assertThat(jdbc.queryForList("""
                SELECT action FROM audit_log WHERE organization_id=? AND actor_user_id=? AND target_ref=? AND result='SUCCESS' ORDER BY id
                """, String.class, tenant.id(), tenant.admin().id(), id)).containsExactly(
                "ORGANIZATION_DOMAIN_CHALLENGE_ISSUED", "ORGANIZATION_DOMAIN_CHALLENGE_REISSUED", "ORGANIZATION_DOMAIN_VERIFIED",
                "ORGANIZATION_DOMAIN_DISCOVERY_ENABLED", "ORGANIZATION_DOMAIN_DISCOVERY_DISABLED", "ORGANIZATION_DOMAIN_DISABLED",
                "ORGANIZATION_DOMAIN_CHALLENGE_ISSUED");
        var details = jdbc.queryForList("SELECT detail_json FROM audit_log WHERE target_ref=?", String.class, id);
        for (String detail : details) {
            assertThat(detail.contains(current) || detail.contains(old) || detail.contains(newProof) || detail.contains(digest)).isFalse();
            var state = mapper.readTree(detail);
            assertThat(state.size()).isEqualTo(2);
            assertThat(state.path("status").isTextual() && state.path("discoveryEnabled").isBoolean()).isTrue();
        }
    }

    @Test
    void revokedAuthorityDuringDnsRejectsTheWriteAndSuccessAudit() throws Exception {
        Tenant tenant = tenant();
        var challenge = create(tenant, "revoked.example");
        String id = challenge.at("/claim/id").asText();
        when(dns.resolveTxt(challenge.path("recordName").asText())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            transaction.executeWithoutResult(tx -> entities.find(OrganizationRoleBinding.class, tenant.roleId()).revoke(tenant.admin().id(), clock.instant()));
            return List.of(challenge.get("recordValue").asText());
        });
        assertThat(request(post(tenant.path() + "/" + id + "/verify"), tenant.admin()).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT status FROM organization_domain WHERE id=?", String.class, id)).isEqualTo("PENDING");
        assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE target_ref=?", String.class, id)).containsExactly("ORGANIZATION_DOMAIN_CHALLENGE_ISSUED");
    }

    @Test
    void racingOrganizationsReturnOneGenericConflictAndAuditOnlyTheWinner() throws Exception {
        Tenant first = tenant();
        Tenant second = tenant();
        String domain = "race.example";
        var a = create(first, domain);
        var b = create(second, domain);
        var barrier = new CyclicBarrier(2);
        when(dns.resolveTxt(a.get("recordName").asText())).thenAnswer(call -> {
            barrier.await(10, TimeUnit.SECONDS);
            return List.of(a.get("recordValue").asText(), b.get("recordValue").asText());
        });
        var pool = Executors.newFixedThreadPool(2);
        try {
            var one = pool.submit(() -> request(post(first.path() + "/" + a.at("/claim/id").asText() + "/verify"), first.admin()));
            var two = pool.submit(() -> request(post(second.path() + "/" + b.at("/claim/id").asText() + "/verify"), second.admin()));
            var left = one.get(15, TimeUnit.SECONDS);
            var right = two.get(15, TimeUnit.SECONDS);
            assertThat(List.of(left.status(), right.status())).containsExactlyInAnyOrder(200, 409);
            var conflict = left.status() == 409 ? left : right;
            assertThat(conflict.message()).isEqualTo("This domain is already claimed.");
            assertThat(conflict.json().toString()).doesNotContain(first.id(), second.id());
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForList("SELECT status FROM organization_domain WHERE domain=?", String.class, domain))
                .containsExactlyInAnyOrder("VERIFIED", "PENDING");
        assertThat(jdbc.queryForList("""
                SELECT d.status FROM audit_log a JOIN organization_domain d ON a.organization_id=d.organization_id AND a.target_ref=d.id
                WHERE d.domain=? AND a.action='ORGANIZATION_DOMAIN_VERIFIED' AND a.result='SUCCESS'
                """, String.class, domain)).containsExactly("VERIFIED");
    }

    @Test
    void failureAfterWritingAuditRollsBackBothClaimAndAuditRow() throws Exception {
        Tenant tenant = tenant();
        doAnswer(call -> {
            call.callRealMethod();
            throw new IllegalStateException("Audit fixture rollback");
        }).when(audit).recordOrganizationAdministration(eq(tenant.admin().id()), eq("ORGANIZATION_DOMAIN_CHALLENGE_ISSUED"),
                eq(tenant.id()), anyString(), nullable(String.class), anyString());
        assertThatThrownBy(() -> request(post(tenant.path()).content(body("domain", "rollback.example")), tenant.admin()))
                .isInstanceOf(jakarta.servlet.ServletException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("Audit fixture rollback");
        assertThat(jdbc.queryForList("SELECT id FROM organization_domain WHERE organization_id=?", String.class, tenant.id())).isEmpty();
        assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE organization_id=?", String.class, tenant.id())).isEmpty();
    }

    private JsonNode create(Tenant tenant, String domain) throws Exception {
        return request(post(tenant.path()).content(body("domain", domain)), tenant.admin()).success();
    }

    private String body(String field, Object value) throws Exception {
        return mapper.writeValueAsString(java.util.Map.of(field, value));
    }

    private Reply request(MockHttpServletRequestBuilder request, Actor actor) throws Exception {
        if (actor != null) {
            var principal = new PlatformPrincipal(actor.id(), actor.id(), actor.id() + "@example.test", "", "github", actor.roles());
            var authorities = actor.roles().stream().map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList();
            request.with(authentication(new UsernamePasswordAuthenticationToken(principal, null, authorities)));
        }
        var response = mvc.perform(request.with(csrf()).contentType(MediaType.APPLICATION_JSON).locale(Locale.ENGLISH)
                .header("Accept-Language", "en")).andReturn().getResponse();
        return new Reply(response.getStatus(), mapper.readTree(response.getContentAsByteArray()));
    }

    private Tenant tenant() {
        return transaction.execute(tx -> {
            Actor admin = user();
            Actor member = user();
            entities.flush();
            Instant now = clock.instant();
            var organization = Organization.create("domain-" + UUID.randomUUID(), "Domain fixture", admin.id(), now);
            entities.persist(organization);
            entities.flush();
            for (Actor actor : List.of(admin, member)) {
                var membership = OrganizationMembership.provisioned(organization.getId(), MembershipSourceType.MANUAL,
                        "manual-" + actor.id(), "Fixture member", null, now);
                membership.activate(actor.id(), now);
                entities.persist(membership);
            }
            entities.flush();
            var role = OrganizationRoleBinding.grant(organization.getId(), admin.id(), OrganizationRole.IDENTITY_ADMIN, admin.id(), now);
            entities.persist(role);
            return new Tenant(organization.getId(), admin, member, role.getId());
        });
    }

    private Actor user() {
        String id = UUID.randomUUID().toString();
        entities.persist(new UserAccount(id, id, id + "@example.test", ""));
        return new Actor(id, Set.of());
    }

    private record Actor(String id, Set<String> roles) {}
    private record Tenant(String id, Actor admin, Actor member, String roleId) {
        String path() { return "/api/v1/organizations/" + id + "/domains"; }
    }

    private record Reply(int status, JsonNode json) {
        JsonNode success() {
            assertThat(status).isEqualTo(200);
            return json.get("data");
        }
        String message() { return json.path("msg").asText(); }
    }
}
