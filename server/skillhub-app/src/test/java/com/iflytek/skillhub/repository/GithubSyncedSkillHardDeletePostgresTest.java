package com.iflytek.skillhub.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.event.ReviewApprovedEvent;
import com.iflytek.skillhub.domain.security.SecurityScanService;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.service.SkillHardDeleteService;
import com.iflytek.skillhub.domain.skill.service.SkillStorageDeletionCompensationService;
import com.iflytek.skillhub.infra.jpa.JdbcGithubSyncCapacityGate;
import com.iflytek.skillhub.listener.GithubSyncReviewResolutionListener;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** Hard delete must work for Skills published by GitHub sync, against real foreign keys. */
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import({SkillHardDeleteService.class, AuditLogService.class, GithubSyncedSkillHardDeletePostgresTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GithubSyncedSkillHardDeletePostgresTest {
    private static final String COMMIT = "a".repeat(40);
    private static final String DIGEST = "b".repeat(64);

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @TestConfiguration
    static class Config {
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @Autowired private TransactionTemplate transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SkillRepository skills;
    @Autowired private SkillHardDeleteService deletion;
    @MockitoBean private ObjectStorageService storage;
    @MockitoBean private SkillStorageDeletionCompensationService compensation;
    @MockitoBean private SecurityScanService scanning;

    @Test
    void hardDeleteRemovesGithubSyncedSkillAndKeepsIngestionHistory() {
        Synced synced = publishedFromGithub("synced-delete");

        delete(synced);
        assertDeleted(synced, "APPROVED");
    }

    @Test
    void deletingPendingReviewReleasesGlobalAndNamespaceCapacity() {
        Synced synced = publishedFromGithub("pending-delete");
        pendingReview(synced);
        var gate = new JdbcGithubSyncCapacityGate(jdbc);
        Instant now = Instant.now();
        jdbc.update("""
                UPDATE github_sync_admission_policy SET global_high = 1, global_low = 0,
                    namespace_high = 1, namespace_low = 0, global_paused = TRUE
                """);
        jdbc.update("""
                INSERT INTO github_sync_namespace_admission_state (namespace_id, paused) VALUES (?, TRUE)
                ON CONFLICT (namespace_id) DO UPDATE SET paused = TRUE
                """, synced.namespaceId());
        assertThat(gate.activeCount(null, now)).isOne();
        assertThat(gate.activeCount(synced.namespaceId(), now)).isOne();
        assertThat(gate.allowsFullAcquisition(synced.namespaceId(), now)).isFalse();

        delete(synced);

        assertDeleted(synced, "SUPERSEDED");
        assertThat(gate.activeCount(null, now)).isZero();
        assertThat(gate.activeCount(synced.namespaceId(), now)).isZero();
        assertThat(gate.allowsFullAcquisition(synced.namespaceId(), now)).isTrue();
    }

    @Test
    void approvalWinsThenDeleteClearsBothPointers() throws Exception {
        Synced synced = publishedFromGithub("approve-first");
        ReviewApprovedEvent event = pendingReview(synced);
        race(() -> new GithubSyncReviewResolutionListener(jdbc).approved(event), () -> delete(synced))
                .get(10, TimeUnit.SECONDS);
        assertDeleted(synced, "APPROVED");
    }

    @Test
    void deleteWinsThenStaleApprovalCannotReviveIngestion() {
        Synced synced = publishedFromGithub("delete-first");
        ReviewApprovedEvent event = pendingReview(synced);
        var approval = race(() -> delete(synced), () -> new GithubSyncReviewResolutionListener(jdbc).approved(event));
        assertThatThrownBy(() -> approval.get(10, TimeUnit.SECONDS))
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("GitHub sync review is no longer the latest target");
        assertDeleted(synced, "SUPERSEDED");
    }

    private CompletableFuture<Void> race(Runnable first, Runnable second) {
        return transactions.execute(tx -> {
            first.run();
            skills.flush();
            int holder = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
            var waiter = CompletableFuture.runAsync(() -> transactions.executeWithoutResult(other -> second.run()));
            // Release the first transaction only once PostgreSQL confirms lock contention.
            await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                    SELECT EXISTS (SELECT FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))
                    """, Boolean.class, holder));
            return waiter;
        });
    }

    private ReviewApprovedEvent pendingReview(Synced synced) {
        jdbc.update("UPDATE skill SET latest_version_id = NULL WHERE id = ?", synced.skillId());
        jdbc.update("UPDATE skill_version SET status = 'PENDING_REVIEW', published_at = NULL WHERE id = ?",
                synced.versionId());
        jdbc.update("UPDATE github_sync_package_ingestion SET status = 'READY_FOR_REVIEW' WHERE id = ?",
                synced.ingestionId());
        long reviewId = jdbc.queryForObject("""
                INSERT INTO review_task (skill_id, skill_version_id, namespace_id, submitted_by,
                                         origin_type, github_sync_ingestion_id, review_comment, skill_version,
                                         subject_type, subject_id, subject_version_id, subject_version)
                VALUES (?, ?, ?, 'github-sync-publisher', 'GITHUB_SYNC', ?, 'License checked', '1.0.0',
                        'SKILL_VERSION', ?, ?, '1.0.0') RETURNING id
                """, Long.class, synced.skillId(), synced.versionId(), synced.namespaceId(), synced.ingestionId(),
                synced.skillId(), synced.versionId());
        return new ReviewApprovedEvent(reviewId, synced.skillId(), synced.versionId(), "reviewer", "github-sync-publisher");
    }

    private void delete(Synced synced) {
        deletion.hardDeleteSkill(skills.findById(synced.skillId()).orElseThrow(),
                "github", "github-sync-publisher", null, null);
    }

    private void assertDeleted(Synced synced, String status) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_task WHERE skill_id = ?",
                Integer.class, synced.skillId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM skill WHERE id = ?",
                Integer.class, synced.skillId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM skill_version WHERE id = ?",
                Integer.class, synced.versionId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_source_skill_binding WHERE skill_id = ?",
                Integer.class, synced.skillId())).isZero();
        assertThat(jdbc.queryForMap("""
                SELECT status, published_skill_id, published_version_id
                FROM github_sync_package_ingestion WHERE id = ?
                """, synced.ingestionId()))
                .containsEntry("status", status)
                .containsEntry("published_skill_id", null)
                .containsEntry("published_version_id", null);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action = 'DELETE_SKILL_HARD' AND target_id = ?",
                Integer.class, synced.skillId())).isEqualTo(1);
    }

    private Synced publishedFromGithub(String slug) {
        long namespaceId = jdbc.queryForObject(
                "SELECT id FROM namespace WHERE slug = 'github' AND type = 'CATALOG'", Long.class);
        long repositoryId = jdbc.queryForObject("SELECT nextval('github_source_binding_id_seq')", Long.class);
        long sourceId = jdbc.queryForObject("""
                INSERT INTO github_source_binding
                    (namespace_id, repository_id, owner_login, repository_name, visibility)
                VALUES (?, ?, 'upstream', 'skills', 'PUBLIC') RETURNING id
                """, Long.class, namespaceId, repositoryId);
        UUID runId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        jdbc.update("INSERT INTO github_sync_run (id, namespace_id, kind) VALUES (?, ?, 'REPOSITORY_SYNC')",
                runId, namespaceId);
        jdbc.update("""
                INSERT INTO github_sync_task
                    (id, run_id, namespace_id, source_id, kind, mode, status, dedupe_key,
                     snapshot_json, fixed_commit_sha)
                VALUES (?, ?, ?, ?, 'REPOSITORY_SYNC', 'FULL', 'ACQUISITION_COMPLETE', ?, '{}'::jsonb, ?)
                """, taskId, runId, namespaceId, sourceId, "repository:" + repositoryId, COMMIT);
        UUID admissionId = UUID.randomUUID();
        UUID uploadId = UUID.randomUUID();
        UUID ingestionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO github_sync_package_admission
                    (id, task_id, namespace_id, repository_id, commit_sha, skill_path, lease_generation)
                VALUES (?, ?, ?, ?, ?, 'skills/demo', 1)
                """, admissionId, taskId, namespaceId, repositoryId, COMMIT);
        jdbc.update("""
                INSERT INTO github_sync_staged_upload
                    (id, admission_id, object_key, mode, ticket_hash, size_bytes, sha256, status, expires_at)
                VALUES (?, ?, ?, 'LOCAL_STREAM', ?, 1, ?, 'CLEANED', CURRENT_TIMESTAMP)
                """, uploadId, admissionId, "delete/" + uploadId, DIGEST, DIGEST);
        jdbc.update("""
                INSERT INTO github_sync_package_ingestion
                    (id, task_id, admission_id, upload_id, namespace_id, repository_id, commit_sha,
                     skill_path, object_key, size_bytes, sha256, status, content_sha256, object_cleaned_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'skills/demo', ?, 1, ?, 'APPROVED', ?, CURRENT_TIMESTAMP)
                """, ingestionId, taskId, admissionId, uploadId, namespaceId, repositoryId, COMMIT,
                "delete/" + uploadId, DIGEST, DIGEST);
        long skillId = jdbc.queryForObject("""
                INSERT INTO skill (namespace_id, slug, owner_id, visibility, status, github_sync_managed)
                VALUES (?, ?, 'github-sync-publisher', 'PUBLIC', 'ACTIVE', TRUE) RETURNING id
                """, Long.class, namespaceId, slug);
        long versionId = jdbc.queryForObject("""
                INSERT INTO skill_version (skill_id, version, status, published_at, github_sync_ingestion_id)
                VALUES (?, '1.0.0', 'PUBLISHED', CURRENT_TIMESTAMP, ?) RETURNING id
                """, Long.class, skillId, ingestionId);
        jdbc.update("UPDATE skill SET latest_version_id = ? WHERE id = ?", versionId, skillId);
        jdbc.update("""
                UPDATE github_sync_package_ingestion
                SET published_skill_id = ?, published_version_id = ? WHERE id = ?
                """, skillId, versionId, ingestionId);
        jdbc.update("""
                INSERT INTO github_source_skill_binding
                    (source_id, namespace_id, repository_id, skill_path, skill_id,
                     latest_content_sha256, latest_ingestion_id)
                VALUES (?, ?, ?, 'skills/demo', ?, ?, ?)
                """, sourceId, namespaceId, repositoryId, skillId, DIGEST, ingestionId);
        return new Synced(namespaceId, skillId, versionId, ingestionId);
    }

    private record Synced(long namespaceId, long skillId, long versionId, UUID ingestionId) { }
}
