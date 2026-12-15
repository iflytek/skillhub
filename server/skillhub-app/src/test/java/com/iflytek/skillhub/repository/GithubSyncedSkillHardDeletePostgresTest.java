package com.iflytek.skillhub.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.security.SecurityScanService;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.service.SkillHardDeleteService;
import com.iflytek.skillhub.domain.skill.service.SkillStorageDeletionCompensationService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Clock;
import java.util.UUID;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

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

    @Autowired private JdbcTemplate jdbc;
    @Autowired private SkillRepository skills;
    @Autowired private SkillHardDeleteService deletion;
    @MockitoBean private ObjectStorageService storage;
    @MockitoBean private SkillStorageDeletionCompensationService compensation;
    @MockitoBean private SecurityScanService scanning;

    @Test
    void hardDeleteRemovesGithubSyncedSkillAndKeepsIngestionHistory() {
        Synced synced = publishedFromGithub("synced-delete");

        deletion.hardDeleteSkill(skills.findById(synced.skillId()).orElseThrow(),
                "github", "github-sync-publisher", null, null);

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
                .containsEntry("status", "APPROVED")
                .containsEntry("published_skill_id", null)
                .containsEntry("published_version_id", null);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action = 'DELETE_SKILL_HARD' AND target_id = ?",
                Integer.class, synced.skillId())).isEqualTo(1);
    }

    private Synced publishedFromGithub(String slug) {
        long namespaceId = jdbc.queryForObject(
                "SELECT id FROM namespace WHERE slug = 'github' AND type = 'CATALOG'", Long.class);
        long repositoryId = Math.abs(UUID.randomUUID().getLeastSignificantBits() % 1000000) + 1;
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
        return new Synced(skillId, versionId, ingestionId);
    }

    private record Synced(long skillId, long versionId, UUID ingestionId) { }
}
