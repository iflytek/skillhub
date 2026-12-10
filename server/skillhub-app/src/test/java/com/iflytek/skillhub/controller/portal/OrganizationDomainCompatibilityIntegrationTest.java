package com.iflytek.skillhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationFailure;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationPolicySettings;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationStage;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.federation.core.VerifiedEmail;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.OrganizationDomain;
import com.iflytek.skillhub.domain.organization.OrganizationDomainLookupService;
import com.iflytek.skillhub.domain.organization.OrganizationDomainProofResolver;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false",
        "skillhub.identity.core.mode=ACTIVE", "skillhub.enterprise.organization-allowlist=owner,other",
        "skillhub.enterprise.oidc.enabled=true", "skillhub.enterprise.oidc-login-enabled=true",
        "skillhub.enterprise.oidc-callback-base-uri=https://registry.example.test", "skillhub.ratelimit.enabled=false",
        "spring.flyway.locations=classpath:db/migration,classpath:fixtures/organization-domain-compatibility"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class OrganizationDomainCompatibilityIntegrationTest {
    private static final String CLAIMS = "/api/v1/organizations/owner/domains";
    private static final String SEARCH = "/api/v1/auth/enterprise/discovery";
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private EnterpriseIdentityAssociationService associations;
    @Autowired private OrganizationDomainLookupService ownership;
    @MockitoBean private OrganizationDomainProofResolver dns;
    @MockitoBean private ObjectStorageService storage;
    @MockitoBean private SearchRebuildService search;

    @Test
    void historicalVerifiedEmailCorrelatesOnlyWithinItsOwningTenant() {
        var result = associations.associate(assertion("owner", "employee@CORP"), IdentityCorrelationPolicySettings.verifiedEmailOnly());
        assertThat(result.stage()).isEqualTo(IdentityCorrelationStage.VERIFIED_EMAIL);
        assertThat(result.membershipId()).isEqualTo("employee");
        assertThat(jdbc.queryForObject("SELECT user_id FROM organization_membership WHERE id='employee'", String.class))
                .isEqualTo(result.userId());
        assertThat(ownership.findActiveVerifiedOwnership(" CORP ").map(OrganizationDomain::getId)).contains("corp");
        assertThat(ownership.findActiveVerifiedOwnership("xn--ab-0ea.example").map(OrganizationDomain::getId)).contains("contexto");
        assertThat(ownership.findActiveVerifiedOwnership("child.corp")).isEmpty();

        var before = associationCounts();
        for (var denied : List.of(assertion("owner", "employee@child.corp"), assertion("other", "employee@corp"))) {
            assertThatThrownBy(() -> associations.associate(denied, IdentityCorrelationPolicySettings.verifiedEmailWithJit()))
                    .isInstanceOfSatisfying(EnterpriseIdentityAssociationException.class,
                            failure -> assertThat(failure.getFailure()).isEqualTo(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH));
        }
        assertThat(associationCounts()).isEqualTo(before);
        assertThat(domainRow("corp")).containsEntry("discovery_enabled", false);
    }

    @ParameterizedTest
    @CsvSource({"corp,corp", "numeric,dept.123", "contexto,xn--ab-0ea.example", "root-dot,different-key.example."})
    void migratedUnreachableNamesCannotBePublished(String id, String name) throws Exception {
        var before = domainRow(id);
        var rows = admin(get(CLAIMS), 200).required("data");
        var claim = rows.findParents("domain").stream().filter(row -> id.equals(row.required("id").asText())).findFirst().orElseThrow();
        assertThat(claim.required("domain").asText()).isEqualTo(name);
        assertThat(claim.required("status").asText()).isEqualTo("VERIFIED");
        assertThat(claim.required("emailDiscoveryEligible").booleanValue()).isFalse();
        assertThat(claim.required("discoveryEnabled").booleanValue()).isFalse();
        String path = CLAIMS + "/" + id + "/discovery";
        assertThat(admin(put(path).content("{\"enabled\":true}"), 400).required("msg").asText())
                .isEqualTo("This domain cannot be used for public email discovery. Its verified ownership is preserved.");
        assertThat(admin(put(path).content("{\"enabled\":false}"), 200).required("data")).isEqualTo(claim);
        assertThat(domainRow(id)).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE target_ref=?", String.class, id)).isEmpty();
        verifyNoInteractions(dns);
    }

    @ParameterizedTest
    @ValueSource(strings = {"corp", "dept.123", "xn--ab-0ea.example"})
    void strictCreationAndPublicSearchRejectLegacyOnlyNames(String name) throws Exception {
        assertThat(admin(post(CLAIMS).content(body("domain", name)), 400).required("msg").asText())
                .isEqualTo("Enter a valid domain such as example.com.");
        assertThat(request(post(SEARCH).content(body("emailDomain", name)), 400).required("msg").asText())
                .isEqualTo("Enter a valid domain such as example.com.");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organization_domain WHERE domain=? AND status='VERIFIED' AND NOT discovery_enabled",
                Integer.class, name)).isOne();
        verifyNoInteractions(dns);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pending", "disabled", "released"})
    void migratedIneligibleNamesCannotReceiveFreshProof(String id) throws Exception {
        String path = CLAIMS + "/" + id;
        String name = domainRow(id).get("domain").toString();
        if (id.equals("released")) {
            assertThat(ownership.findActiveVerifiedOwnership(name)).isPresent();
            assertThat(admin(post(path + "/disable"), 200).at("/data/status").asText()).isEqualTo("DISABLED");
            assertThat(ownership.findActiveVerifiedOwnership(name)).isEmpty();
        }
        var before = domainRow(id);
        var expectedAudit = id.equals("released") ? List.of("ORGANIZATION_DOMAIN_DISABLED") : List.<String>of();
        for (var operation : List.of(post(path + "/reissue").content(mapper.writeValueAsString(Map.of("version", before.get("version")))),
                post(CLAIMS).content(body("domain", name)))) {
            assertThat(admin(operation, 400).required("msg").asText()).isEqualTo("Enter a valid domain such as example.com.");
            assertThat(domainRow(id)).isEqualTo(before);
            assertThat(jdbc.queryForList("SELECT id FROM organization_domain WHERE domain=?", String.class, name)).containsExactly(id);
            assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE target_ref=? ORDER BY id", String.class, id)).isEqualTo(expectedAudit);
        }
        verifyNoInteractions(dns);
    }

    @Test
    void canonicalIdnCanBeClaimedVerifiedAndPublished() throws Exception {
        var created = admin(post(CLAIMS).content(body("domain", "Bücher.example.")), 200).required("data");
        var claim = created.required("claim");
        assertThat(claim.required("domain").asText()).isEqualTo("xn--bcher-kva.example");
        assertThat(claim.required("emailDiscoveryEligible").booleanValue()).isTrue();
        String path = CLAIMS + "/" + claim.required("id").asText();
        when(dns.resolveTxt("_skillhub-verification.xn--bcher-kva.example")).thenReturn(List.of(created.required("recordValue").asText()));
        var verified = admin(post(path + "/verify"), 200).required("data");
        assertThat(verified.required("status").asText()).isEqualTo("VERIFIED");
        assertThat(verified.required("discoveryEnabled").booleanValue()).isFalse();
        var enabled = admin(put(path + "/discovery").content("{\"enabled\":true}"), 200).required("data");
        assertThat(enabled.required("discoveryEnabled").booleanValue()).isTrue();
        for (String spelling : List.of("bücher.example", "xn--bcher-kva.example")) {
            var response = request(post(SEARCH).content(body("emailDomain", spelling)), 200);
            assertThat(response.at("/data/organizations/0/slug").asText()).isEqualTo("owner");
        }
    }

    private Map<String, Object> domainRow(String id) {
        return jdbc.queryForMap("SELECT * FROM organization_domain WHERE id=?", id);
    }

    private Map<String, Object> associationCounts() {
        return jdbc.queryForMap("""
                SELECT (SELECT count(*) FROM external_identity) AS bindings,
                       (SELECT count(*) FROM organization_membership) AS memberships,
                       (SELECT count(*) FROM user_account) AS users
                """);
    }

    private static IdentityAssertion assertion(String org, String email) {
        return new IdentityAssertion(Optional.of(org), org + "-oidc", URI.create("https://idp.example.test"),
                new SubjectRef(SubjectType.OIDC, email), Optional.of(new VerifiedEmail(email)), Optional.empty(),
                Optional.of("Employee"), Optional.empty(), Set.of(new Assurance("email_verified")), Instant.now(), Map.of());
    }

    private String body(String key, String value) throws Exception {
        return mapper.writeValueAsString(Map.of(key, value));
    }

    private JsonNode admin(MockHttpServletRequestBuilder builder, int expectedStatus) throws Exception {
        var principal = new PlatformPrincipal("admin", "Admin", "admin@example.test", "", "github", Set.of());
        return request(builder.with(authentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()))), expectedStatus);
    }

    private JsonNode request(MockHttpServletRequestBuilder builder, int expectedStatus) throws Exception {
        var response = mvc.perform(builder.with(csrf()).contentType(MediaType.APPLICATION_JSON).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(expectedStatus);
        return mapper.readTree(response.getContentAsByteArray());
    }
}
