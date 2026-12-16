package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository.Run;
import com.iflytek.skillhub.infra.jpa.JdbcDirectoryReconciliationRepository;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Instant;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class FeishuDirectoryMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void preservesScimAndScopesFeishuSourcesAndRunHistory() {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource, "136");
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('directory-admin', 'Directory admin')");
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('org-a', 'org-a', 'A', 'directory-admin'),
                       ('org-b', 'org-b', 'B', 'directory-admin')
                """);
        jdbc.update("""
                INSERT INTO directory_connection (id, organization_id, status, secret_hash, token_hint, created_by)
                VALUES ('scim-a', 'org-a', 'ACTIVE', repeat('a', 64), 'fixture', 'directory-admin')
                """);
        jdbc.update("""
                INSERT INTO directory_group
                    (id, organization_id, directory_connection_id, external_id, display_name, created_at, updated_at)
                VALUES ('scim-group', 'org-a', 'scim-a', 'legacy-group', 'Legacy group', now(), now())
                """);

        migrate(dataSource, "137");

        assertThat(jdbc.queryForMap("""
                SELECT protocol, status, secret_hash, token_hint, secret_version
                FROM directory_connection WHERE id = 'scim-a'
                """)).containsEntry("protocol", "SCIM_2_0")
                .containsEntry("status", "ACTIVE")
                .containsEntry("secret_hash", "a".repeat(64))
                .containsEntry("token_hint", "fixture")
                .containsEntry("secret_version", 1L);
        assertThat(jdbc.queryForObject("SELECT display_name FROM directory_group WHERE id = 'scim-group'", String.class))
                .isEqualTo("Legacy group");
        assertThatThrownBy(() -> jdbc.update("UPDATE directory_connection SET secret_hash = NULL WHERE id = 'scim-a'"))
                .isInstanceOf(DataIntegrityViolationException.class);

        insertFeishu(jdbc, "feishu-a", "org-a");
        insertFeishu(jdbc, "extra-a", "org-a");
        insertFeishu(jdbc, "feishu-b", "org-b");
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE directory_connection SET secret_hash = repeat('a', 64), token_hint = 'fixture', secret_version = 1
                WHERE id = 'feishu-a'
                """)).isInstanceOf(DataIntegrityViolationException.class);

        migrate(dataSource, "154");
        var repository = new JdbcDirectoryReconciliationRepository(new NamedParameterJdbcTemplate(dataSource));
        var sourceA = new Scope("org-a", "feishu-a");
        var sourceB = new Scope("org-b", "feishu-b");
        var wrongTenant = new Scope("org-b", "feishu-a");
        assertThatThrownBy(() -> repository.insert(wrongTenant, "test-app", "test-group", "feishu", "scope-a", 2))
                .isInstanceOf(DataIntegrityViolationException.class);
        repository.insert(sourceA, "test-app", "test-group", "feishu", "scope-a", 2);
        repository.insert(sourceB, "test-app", "test-group", "feishu", "scope-b", 1);
        assertThatThrownBy(() -> repository.insert(new Scope("org-a", "extra-a"), "another-app", "another-group",
                "feishu", "other-scope", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(repository.find(wrongTenant)).isEmpty();
        assertThat(repository.list("org-a")).containsExactly(repository.find(sourceA).orElseThrow());
        repository.advance(sourceA, Instant.parse("2026-11-26T00:00:00Z"));
        assertThat(repository.find(sourceA).orElseThrow().revision()).isEqualTo(1);
        assertThat(repository.find(sourceB).orElseThrow().revision()).isZero();

        Instant now = Instant.parse("2026-11-27T00:00:00Z");
        Run ready = new Run("preview", "READY", 2, 1, now, "{}");
        repository.insertRun(sourceA, ready);
        assertThat(repository.findRun(sourceA, ready.id())).contains(ready);
        assertThat(repository.findRun(sourceB, ready.id())).isEmpty();
        assertThat(repository.listRuns(wrongTenant)).isEmpty();
        assertThatThrownBy(() -> repository.insertRun(wrongTenant, ready))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> repository.markApplied(sourceB, ready.id()))
                .isInstanceOf(IllegalStateException.class);
        repository.markApplied(sourceA, ready.id());
        assertThat(repository.findRun(sourceA, ready.id()).orElseThrow().status()).isEqualTo("APPLIED");
        assertThatThrownBy(() -> repository.markApplied(sourceA, ready.id()))
                .isInstanceOf(IllegalStateException.class);

        for (int index = 1; index <= 21; index++) {
            repository.insertRun(sourceA, new Run("run-" + index, "FAILED", 2, 1, now.plusSeconds(index), "{}"));
        }
        assertThat(repository.listRuns(sourceA)).hasSize(20);
        assertThat(repository.listRuns(sourceA).getFirst().id()).isEqualTo("run-21");
        assertThat(repository.listRuns(sourceA).getLast().id()).isEqualTo("run-2");

        var secondNode = new JdbcDirectoryReconciliationRepository(new NamedParameterJdbcTemplate(dataSource));
        repository.schedule(sourceA, 30, Instant.EPOCH);
        long abandoned = repository.claim(sourceA);
        assertThat(secondNode.claim(sourceA)).isZero();
        assertThat(secondNode.due()).isEmpty();
        jdbc.update("UPDATE directory_reconciliation_source SET lease_until=now()-interval '1 second' WHERE organization_id='org-a'");
        assertThat(secondNode.due()).containsExactly(sourceA);
        long successor = secondNode.claim(sourceA);
        assertThat(successor).isGreaterThan(abandoned);
        repository.release(sourceA, abandoned);
        assertThat(secondNode.ownsLease(sourceA, successor)).isTrue();
        assertThat(repository.ownsLease(sourceA, abandoned)).isFalse();
        repository.schedule(sourceA, null, null);
        assertThat(secondNode.ownsLease(sourceA, successor)).isFalse();
        assertThat(secondNode.due()).isEmpty();
        var scim = new Scope("org-a", "scim-a");
        repository.receive(scim, now, 204);
        secondNode.receive(scim, now.minusSeconds(1), 400);
        repository.receive(sourceA, now, 500);
        assertThat(secondNode.receipts("org-a")).singleElement().satisfies(receipt -> {
            assertThat(receipt.connectionId()).isEqualTo("scim-a");
            assertThat(receipt.httpStatus()).isEqualTo(204);
        });
    }

    private void insertFeishu(JdbcTemplate jdbc, String connectionId, String organizationId) {
        jdbc.update("""
                INSERT INTO directory_connection (id, organization_id, protocol, secret_version, created_by, status)
                VALUES (?, ?, 'FEISHU', 0, 'directory-admin', 'ACTIVE')
                """, connectionId, organizationId);
    }

    private void migrate(DriverManagerDataSource dataSource, String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target)).load().migrate();
    }
}
