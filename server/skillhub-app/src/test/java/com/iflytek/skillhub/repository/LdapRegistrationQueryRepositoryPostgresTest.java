package com.iflytek.skillhub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationListItem;
import com.iflytek.skillhub.dto.LdapRegistrationResponse.Status;
import com.iflytek.skillhub.support.PostgresTestImage;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class LdapRegistrationQueryRepositoryPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void listsOnlyScopedLdapClaimsAndOnlyAccountlessUnclaimedProvisionedCandidates() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('employee-user', 'Employee')");
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('ldap-org', 'ldap-org', 'LDAP organization', 'employee-user'),
                       ('other-org', 'other-org', 'Other organization', 'employee-user')
                """);
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, organization_id, scope_type, display_name, adapter_key)
                VALUES ('ldap-selected', 'handle-selected', 'ldap-org', 'ORGANIZATION', 'Selected LDAP', 'ldap'),
                       ('ldap-other', 'handle-other', 'ldap-org', 'ORGANIZATION', 'Other LDAP', 'ldap'),
                       ('oidc', 'handle-oidc', 'ldap-org', 'ORGANIZATION', 'OIDC', 'oidc'),
                       ('other-organization', 'handle-other-org', 'other-org', 'ORGANIZATION', 'Other org', 'ldap')
                """);
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, status, source_type, display_name, user_id)
                VALUES ('manual', 'ldap-org', 'PROVISIONED', 'MANUAL', 'Alice', null),
                       ('directory', 'ldap-org', 'PROVISIONED', 'DIRECTORY', 'Bob', null),
                       ('pending', 'ldap-org', 'PROVISIONED', 'MANUAL', 'Pending', null),
                       ('authentik', 'ldap-org', 'PROVISIONED', 'MANUAL', 'Authentik', null),
                       ('unsupported', 'ldap-org', 'PROVISIONED', 'MANUAL', 'Unsupported', null),
                       ('other-ldap', 'ldap-org', 'PROVISIONED', 'MANUAL', 'Other LDAP', null),
                       ('oidc-claimed', 'ldap-org', 'PROVISIONED', 'DIRECTORY', 'OIDC', null),
                       ('consumed', 'ldap-org', 'ACTIVE', 'MANUAL', 'Active', 'employee-user'),
                       ('revoked', 'ldap-org', 'SUSPENDED', 'MANUAL', 'Suspended', null),
                       ('other-member', 'other-org', 'PROVISIONED', 'MANUAL', 'Other organization', null)
                """);
        jdbc.update("""
                INSERT INTO preprovisioned_login_subject
                    (id, organization_id, membership_id, login_connection_id, issuer, subject_type, subject_value,
                     first_login_only, status, revoked_at)
                VALUES ('selected-pending', 'ldap-org', 'pending', 'ldap-selected', 'urn:skillhub:ldap:test',
                        'ldap_entry_uuid', '00000000-0000-0000-0000-000000000001', true, 'ACTIVE', null),
                       ('authentik-pending', 'ldap-org', 'authentik', 'ldap-selected', 'urn:skillhub:ldap:test',
                        'ldap_authentik_uid', 'Employee-ABC', true, 'ACTIVE', null),
                       ('unsupported-pending', 'ldap-org', 'unsupported', 'ldap-selected', 'urn:skillhub:ldap:test',
                        'ldap_unknown', 'Employee-ABC', true, 'ACTIVE', null),
                       ('selected-consumed', 'ldap-org', 'consumed', 'ldap-selected', 'urn:skillhub:ldap:test',
                        'ldap_entry_uuid', '00000000-0000-0000-0000-000000000002', true, 'CONSUMED', null),
                       ('selected-revoked', 'ldap-org', 'revoked', 'ldap-selected', 'urn:skillhub:ldap:test',
                        'ldap_entry_uuid', '00000000-0000-0000-0000-000000000003', true, 'REVOKED', CURRENT_TIMESTAMP),
                       ('other-connection', 'ldap-org', 'other-ldap', 'ldap-other', 'urn:skillhub:ldap:other',
                        'ad_object_guid', '00000000-0000-0000-0000-000000000001', true, 'ACTIVE', null),
                       ('legacy-oidc', 'ldap-org', 'oidc-claimed', 'oidc', 'https://idp.example.test',
                        'oidc', 'existing-claim', false, 'ACTIVE', null),
                       ('other-org-claim', 'other-org', 'other-member', 'other-organization', 'urn:skillhub:ldap:test',
                        'ldap_entry_uuid', '00000000-0000-0000-0000-000000000001', true, 'ACTIVE', null)
                """);
        var repository = new LdapRegistrationQueryRepository(jdbc);
        var registrations = repository.list("ldap-org", "ldap-selected", 0, 20);
        assertThat(registrations.total()).isEqualTo(4);
        assertThat(registrations.items()).containsExactlyInAnyOrder(
                new LdapRegistrationListItem("selected-pending", "pending", "Pending", Status.PENDING),
                new LdapRegistrationListItem("authentik-pending", "authentik", "Authentik", Status.PENDING),
                new LdapRegistrationListItem("selected-consumed", "consumed", "Active", Status.CONSUMED),
                new LdapRegistrationListItem("selected-revoked", "revoked", "Suspended", Status.REVOKED));
        assertThat(repository.list("ldap-org", "ldap-other", 0, 1).items()).containsExactly(
                new LdapRegistrationListItem("other-connection", "other-ldap", "Other LDAP", Status.PENDING));
        assertThat(repository.list("ldap-org", "ldap-selected", 0, 1).total()).isEqualTo(4);
        assertThat(repository.list("other-org", "ldap-selected", 0, 20).items()).isEmpty();
        assertThat(repository.list("ldap-org", "oidc", 0, 20).items()).isEmpty();

        var candidates = repository.candidates("ldap-org", 1, 1);
        assertThat(candidates.total()).isEqualTo(2);
        assertThat(candidates.items()).containsExactly(new LdapRegistrationCandidateResponse("directory", "Bob"));
        assertThat(repository.candidates("ldap-org", 0, 1).items())
                .containsExactly(new LdapRegistrationCandidateResponse("manual", "Alice"));

        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transactions.executeWithoutResult(status -> {
            assertThat(repository.lockPendingMembership("ldap-org", "manual", 0)).isTrue();
            assertThat(repository.lockPendingMembership("other-org", "manual", 0)).isFalse();
            assertThat(repository.lockPendingMembership("ldap-org", "consumed", 0)).isFalse();
            jdbc.update("UPDATE organization_membership SET version = 1 WHERE id = 'manual'");
        });
        transactions.executeWithoutResult(status ->
                assertThat(repository.lockPendingMembership("ldap-org", "manual", 0)).isFalse());
    }
}
