package com.iflytek.skillhub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Executes the audit read model against real PostgreSQL: optional filters must stay
 * usable without bound null parameters, and rows must never cross organization scope.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(properties = "skillhub.builtin-skills.enabled=false")
class SamlConnectionAuditQueryRepositoryIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    private static final Instant BASE = Instant.parse("2026-12-09T10:00:00Z");

    @Autowired JdbcTemplate jdbc;
    @Autowired SamlConnectionAuditQueryRepository audits;

    @BeforeEach
    void fixtures() {
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('audit-actor', 'Audit Actor')");
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('org-audit', 'org-audit', 'Audit Org', 'audit-actor'),
                       ('org-other', 'org-other', 'Other Org', 'audit-actor')
                """);
        audit("SAML_TRIAL_COMPLETED", "SUCCESS", "rev-2", "req-2", BASE.plus(3, ChronoUnit.MINUTES), "org-audit");
        audit("SAML_AUTHENTICATION_DENIED", "DENIED", "rev-2", "req-1", BASE.plus(2, ChronoUnit.MINUTES), "org-audit");
        audit("LOGIN_CONNECTION_ACTIVATED", "SUCCESS", "rev-1", "req-0", BASE.plus(1, ChronoUnit.MINUTES), "org-audit");
        audit("SAML_AUTHENTICATION_DENIED", "DENIED", "rev-2", "req-x", BASE, "org-other");
        jdbc.update("""
                INSERT INTO audit_log (action, target_type, target_ref, result, detail_json)
                VALUES ('SAML_IDENTITY_LINKED', 'USER_ACCOUNT', 'saml-conn', 'SUCCESS',
                        '{"revisionId":"rev-2"}'::jsonb)
                """);
    }

    private void audit(String action, String result, String revision, String requestId, Instant at, String org) {
        jdbc.update("""
                INSERT INTO audit_log (action, target_type, target_ref, result, organization_id,
                                       request_id, detail_json, created_at)
                VALUES (?, 'LOGIN_CONNECTION', 'saml-conn', ?, ?, ?,
                        CAST(? AS jsonb), CAST(? AS timestamptz))
                """,
                action, result, org, requestId,
                "{\"revisionId\":\"" + revision + "\",\"secret\":\"must-not-leak\"}",
                java.time.OffsetDateTime.ofInstant(at, java.time.ZoneOffset.UTC));
    }

    @Test
    void withoutFilters_returnsOnlyOrganizationConnectionRowsNewestFirst() {
        var page = audits.list("org-audit", "saml-conn", 0, 20, null, null, null, null, null, null);

        assertThat(page.total()).isEqualTo(3);
        assertThat(page.items()).extracting(item -> item.action()).containsExactly(
                "SAML_TRIAL_COMPLETED", "SAML_AUTHENTICATION_DENIED", "LOGIN_CONNECTION_ACTIVATED");
        assertThat(page.items()).allSatisfy(item ->
                assertThat(item.toString()).doesNotContain("must-not-leak"));
    }

    @Test
    void eachFilter_narrowsWithoutAffectingTheOthers() {
        assertThat(audits.list("org-audit", "saml-conn", 0, 20, "rev-2", null, null, null, null, null)
                .items()).extracting(item -> item.action())
                .containsExactly("SAML_TRIAL_COMPLETED", "SAML_AUTHENTICATION_DENIED");
        assertThat(audits.list("org-audit", "saml-conn", 0, 20, null, "TRIAL", null, null, null, null)
                .items()).extracting(item -> item.action())
                .containsExactly("SAML_TRIAL_COMPLETED");
        assertThat(audits.list("org-audit", "saml-conn", 0, 20, null, null, "DENIED", null, null, null)
                .items()).extracting(item -> item.action())
                .containsExactly("SAML_AUTHENTICATION_DENIED");
        assertThat(audits.list("org-audit", "saml-conn", 0, 20, null, null, null, "req-0", null, null)
                .items()).extracting(item -> item.action())
                .containsExactly("LOGIN_CONNECTION_ACTIVATED");
        assertThat(audits.list("org-audit", "saml-conn", 0, 20, null, null, null, null,
                BASE.plus(90, ChronoUnit.SECONDS), BASE.plus(150, ChronoUnit.SECONDS))
                .items()).extracting(item -> item.action())
                .containsExactly("SAML_AUTHENTICATION_DENIED");
    }

    @Test
    void pagination_reportsTotalAndKeepsStableOrdering() {
        var first = audits.list("org-audit", "saml-conn", 0, 2, null, null, null, null, null, null);
        var second = audits.list("org-audit", "saml-conn", 1, 2, null, null, null, null, null, null);

        assertThat(first.total()).isEqualTo(3);
        assertThat(first.items()).extracting(item -> item.action())
                .containsExactly("SAML_TRIAL_COMPLETED", "SAML_AUTHENTICATION_DENIED");
        assertThat(second.items()).extracting(item -> item.action())
                .containsExactly("LOGIN_CONNECTION_ACTIVATED");
    }

    @Test
    void anotherOrganizationCannotReadTheConnectionHistory() {
        assertThat(audits.list("org-other", "saml-conn", 0, 20, null, null, null, null, null, null)
                .items()).extracting(item -> item.requestId())
                .containsExactly("req-x");
    }
}
