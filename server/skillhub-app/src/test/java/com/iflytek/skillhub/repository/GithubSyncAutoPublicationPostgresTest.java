package com.iflytek.skillhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.event.ReviewApprovedEvent;
import com.iflytek.skillhub.domain.event.ReviewSubmittedEvent;
import com.iflytek.skillhub.domain.event.SkillPublishedEvent;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessPolicy;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceService;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.review.ReviewDecisionMethod;
import com.iflytek.skillhub.domain.review.ReviewPermissionChecker;
import com.iflytek.skillhub.domain.review.ReviewService;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.security.ScannerType;
import com.iflytek.skillhub.domain.security.SecurityScanResponse;
import com.iflytek.skillhub.domain.security.SecurityScanService;
import com.iflytek.skillhub.domain.security.SecurityVerdict;
import com.iflytek.skillhub.domain.skill.service.SkillGovernanceService;
import com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.githubsync.GithubSourceBinding;
import com.iflytek.skillhub.githubsync.GithubSourceRepository;
import com.iflytek.skillhub.infra.jpa.AuditLogJpaRepository;
import com.iflytek.skillhub.infra.jpa.JdbcNamespaceEntitlementRepository;
import com.iflytek.skillhub.infra.jpa.JpaSkillRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.SkillVersionJpaRepository;
import com.iflytek.skillhub.listener.GithubSyncReviewResolutionListener;
import com.iflytek.skillhub.service.AuditRequestContext;
import com.iflytek.skillhub.service.GithubSyncAutoPublicationService;
import com.iflytek.skillhub.service.GithubSyncTrustAppService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * GitHub-sync automatic publication on real PostgreSQL: Flyway V156 schema, row locks, committed
 * state and the exact events produced by a {@code SAFE} scan, fallback, revocation and replay.
 *
 * <p>The scan result is injected through {@link SecurityScanService#processScanResult}, i.e. a
 * controlled scan callback; no scanner process is involved.
 */
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import({SkillOwnerAccessPolicy.class, JpaSkillRepositoryAdapter.class,
        ReviewService.class, ReviewPermissionChecker.class, ReviewAutoPublicationHandoff.class,
        NamespaceService.class, NamespaceAccessService.class, NamespaceAccessPolicy.class,
        JdbcNamespaceEntitlementRepository.class,
        AuditLogService.class, GithubSyncAutoPublicationService.class,
        GithubSyncTrustAppService.class, GithubSyncReviewResolutionListener.class,
        com.iflytek.skillhub.domain.security.SecurityScanService.class,
        GithubSyncAutoPublicationPostgresTest.Configuration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GithubSyncAutoPublicationPostgresTest {

    private static final String LICENSE = """
            {"formatVersion":1,"status":"PRESENT_UNCLASSIFIED","documents":[{"scope":"REPOSITORY_ROOT","path":"LICENSE","gitSha":"1111111111111111111111111111111111111111","size":12,"bundled":true,"sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","text":"MIT License"}]}
            """.replace("\n", "");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("skillhub.security.scanner.enabled", () -> true);
    }

    @TestConfiguration
    static class Configuration {
        @Bean Clock clock() {
            return Clock.systemUTC();
        }

        @Bean ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean EventRecorder eventRecorder() {
            return new EventRecorder();
        }
    }

    static class EventRecorder {
        final List<Object> events = new CopyOnWriteArrayList<>();
        @EventListener public void on(ReviewSubmittedEvent event) { events.add(event); }
        @EventListener public void on(ReviewApprovedEvent event) { events.add(event); }
        @EventListener public void on(SkillPublishedEvent event) { events.add(event); }
        long count(Class<?> type) { return events.stream().filter(type::isInstance).count(); }
    }

    @MockitoBean private com.iflytek.skillhub.domain.governance.GovernanceNotificationService notifications;
    @MockitoBean private com.iflytek.skillhub.domain.review.ReviewAvatarParticipant avatars;
    @MockitoBean private com.iflytek.skillhub.domain.skill.service.SkillVisibilityService visibilityService;
    @MockitoBean private com.iflytek.skillhub.domain.skill.service.SkillGovernanceService governanceService;
    @MockitoBean private com.iflytek.skillhub.observability.RequestIdAccessor requestIds;
    @MockitoBean private com.iflytek.skillhub.repository.GithubSyncManagementQueryRepository management;
    @MockitoBean private com.iflytek.skillhub.domain.security.ScanTaskProducer scanTaskProducer;
    @MockitoBean private com.iflytek.skillhub.domain.security.ScanTaskOutboxRepository scanTaskOutboxRepository;
    @MockitoBean private com.iflytek.skillhub.domain.skill.service.SkillDownloadService downloads;
    @MockitoBean private com.iflytek.skillhub.domain.review.TeamAutoPublicationService teamAutoPublication;

    @Autowired private com.iflytek.skillhub.domain.security.SecurityScanService scanning;
    @Autowired private GithubSyncTrustAppService trust;
    @Autowired private ReviewTaskRepository reviews;
    @Autowired private SkillVersionRepository versions;
    @Autowired private SkillVersionJpaRepository versionRows;
    @Autowired private SkillRepository skills;
    @Autowired private GithubSourceRepository sources;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EventRecorder recorder;
    @Autowired private AuditLogService auditLogs;
    @Autowired private ApplicationEventPublisher events;

    private Fixture fixture;

    @BeforeEach
    void setUp() {
        recorder.events.clear();
        when(management.platformNamespaceId()).thenAnswer(invocation -> jdbc.queryForObject(
                "SELECT id FROM namespace WHERE slug='github' AND type='CATALOG'", Long.class));
        fixture = new TransactionTemplate(transactions).execute(status -> createFixture());
    }

    @Test
    void safeCurrentRoundPublishesOnceAsSystemAndReplayChangesNothing() {
        complete(SecurityVerdict.SAFE);

        ReviewTask approved = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(approved.getStatus()).isEqualTo(ReviewTaskStatus.APPROVED);
        assertThat(approved.getDecisionMethod()).isEqualTo(ReviewDecisionMethod.SYSTEM_AUTOMATIC);
        assertThat(approved.getDecisionScanTaskId()).isEqualTo(fixture.scanTaskId());
        assertThat(approved.getReviewedBy()).isNull();
        assertThat(status("skill_version", fixture.versionId())).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT latest_version_id FROM skill WHERE id=?",
                Long.class, fixture.skillId())).isEqualTo(fixture.versionId());
        assertThat(recorder.count(SkillPublishedEvent.class)).isEqualTo(1);
        assertThat(recorder.count(ReviewApprovedEvent.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM github_sync_package_ingestion WHERE id=?",
                String.class, fixture.ingestionId())).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action='GITHUB_SYNC_AUTO_PUBLICATION_APPROVE' AND target_id=?",
                Integer.class, fixture.reviewId())).isEqualTo(1);

        complete(SecurityVerdict.SAFE);
        assertThat(recorder.count(SkillPublishedEvent.class)).isEqualTo(1);
        assertThat(recorder.count(ReviewApprovedEvent.class)).isEqualTo(1);
    }

    @Test
    void unsafeScanFallsBackToManualReviewOnce() {
        complete(SecurityVerdict.DANGEROUS);

        ReviewTask manual = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(manual.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(manual.isAutoPublicationCancelled()).isTrue();
        assertThat(manual.isManualReviewNotified()).isTrue();
        assertThat(status("skill_version", fixture.versionId())).isEqualTo("PENDING_REVIEW");
        assertThat(recorder.count(ReviewSubmittedEvent.class)).isEqualTo(1);
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action='GITHUB_SYNC_AUTO_PUBLICATION_FALLBACK' AND target_id=?",
                Integer.class, fixture.reviewId())).isEqualTo(1);
    }

    @Test
    void revocationHandsOffInFlightWorkAndRegrantDoesNotReviveIt() {
        UUID original = reviews.findById(fixture.reviewId()).orElseThrow().getAutoPublicationGrantId();
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                trust.update(fixture.sourceId(), false, null, "admin", new AuditRequestContext(null, null)));
        assertThat(recorder.count(ReviewSubmittedEvent.class)).isEqualTo(1);

        new TransactionTemplate(transactions).executeWithoutResult(status ->
                trust.update(fixture.sourceId(), true, "trust again", "admin", new AuditRequestContext(null, null)));
        UUID regrant = sources.findById(fixture.sourceId()).orElseThrow().getAutoPublishTrustGrantId();
        assertThat(regrant).isNotNull().isNotEqualTo(original);

        complete(SecurityVerdict.SAFE);

        ReviewTask task = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(task.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(task.getAutoPublicationGrantId()).isEqualTo(original);
        assertThat(status("skill_version", fixture.versionId())).isEqualTo("PENDING_REVIEW");
        assertThat(recorder.count(ReviewSubmittedEvent.class)).isEqualTo(1);
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
    }

    @Test
    void licenseMissingFallsBackToManualReview() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.update(
                "UPDATE github_sync_package_ingestion SET license_evidence_json = '{\"formatVersion\":1,\"status\":\"MISSING\",\"documents\":[]}'::jsonb WHERE id=?",
                fixture.ingestionId()));
        complete(SecurityVerdict.SAFE);

        ReviewTask manual = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(manual.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(manual.isAutoPublicationCancelled()).isTrue();
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
    }

    @Test
    void emptyLicenseObjectFallsBackToManualReview() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.update(
                "UPDATE github_sync_package_ingestion SET license_evidence_json = '{}'::jsonb WHERE id=?",
                fixture.ingestionId()));
        complete(SecurityVerdict.SAFE);

        ReviewTask manual = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(manual.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(manual.isAutoPublicationCancelled()).isTrue();
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
    }

    @Test
    void changedLicenseFingerprintFallsBackToManualReview() {
        String changed = LICENSE.replace("\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"",
                "\"sha256\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"");
        new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.update(
                "UPDATE github_sync_package_ingestion SET license_evidence_json = ?::jsonb WHERE id=?",
                changed, fixture.ingestionId()));
        complete(SecurityVerdict.SAFE);

        ReviewTask manual = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(manual.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(manual.isAutoPublicationCancelled()).isTrue();
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
    }

    @Test
    void trustedMachineActorDoesNotGetInAppNotifications() {
        complete(SecurityVerdict.SAFE);
        // The system decision still emits the publication and approval events used by subscribers;
        // the machine actor's in-app notification skip is asserted in NotificationEventListenerTest.
        assertThat(recorder.count(SkillPublishedEvent.class)).isEqualTo(1);
        assertThat(recorder.count(ReviewApprovedEvent.class)).isEqualTo(1);
        verifyNoInteractions(notifications);
    }

    @Test
    void scanFailureFallsBackToManualReviewOnce() {
        completeFailure();

        ReviewTask manual = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(manual.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(manual.isAutoPublicationCancelled()).isTrue();
        assertThat(manual.isManualReviewNotified()).isTrue();
        assertThat(status("skill_version", fixture.versionId())).isEqualTo("SCAN_FAILED");
        assertThat(recorder.count(ReviewSubmittedEvent.class)).isEqualTo(1);
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
    }

    @Test
    void supersededIngestionFallsBackToManualReview() {
        UUID fresh = new TransactionTemplate(transactions).execute(status -> {
            UUID id = jdbc.queryForObject(
                    "SELECT id FROM github_sync_package_ingestion WHERE id <> ? ORDER BY id LIMIT 1",
                    UUID.class, fixture.ingestionId());
            jdbc.update("UPDATE github_source_skill_binding SET latest_ingestion_id = ? WHERE skill_id=?",
                    id, fixture.skillId());
            return id;
        });
        assertThat(fresh).isNotEqualTo(fixture.ingestionId());
        complete(SecurityVerdict.SAFE);

        ReviewTask manual = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(manual.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(manual.isAutoPublicationCancelled()).isTrue();
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
    }

    @Test
    void grantAfterSubmissionDoesNotAffectEarlierTask() {
        // Clear the grant captured at submission so this task becomes a historical PENDING task.
        new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.update(
                "UPDATE review_task SET auto_publication_grant_id = NULL WHERE id=?",
                fixture.reviewId()));
        // Trust the source after submission; historical PENDING must not become auto-eligible.
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                trust.update(fixture.sourceId(), false, null, "admin", new AuditRequestContext(null, null)));
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                trust.update(fixture.sourceId(), true, "trust after", "admin", new AuditRequestContext(null, null)));

        complete(SecurityVerdict.SAFE);

        ReviewTask task = reviews.findById(fixture.reviewId()).orElseThrow();
        assertThat(task.getStatus()).isEqualTo(ReviewTaskStatus.PENDING);
        assertThat(task.getAutoPublicationGrantId()).isNull();
        assertThat(status("skill_version", fixture.versionId())).isEqualTo("PENDING_REVIEW");
        assertThat(recorder.count(SkillPublishedEvent.class)).isZero();
    }

    @Test
    void revocationRacingSafeCompletionEitherPublishesFirstOrFallsBack() throws Exception {
        UUID original = reviews.findById(fixture.reviewId()).orElseThrow().getAutoPublicationGrantId();
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var revoke = pool.submit(() -> {
                start.await();
                new TransactionTemplate(transactions).executeWithoutResult(status ->
                        trust.update(fixture.sourceId(), false, null, "admin", new AuditRequestContext(null, null)));
                return true;
            });
            var complete = pool.submit(() -> {
                start.await();
                complete(SecurityVerdict.SAFE);
                return true;
            });
            start.countDown();
            revoke.get(30, java.util.concurrent.TimeUnit.SECONDS);
            complete.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }

        ReviewTask task = reviews.findById(fixture.reviewId()).orElseThrow();
        if (task.getStatus() == ReviewTaskStatus.APPROVED) {
            assertThat(status("skill_version", fixture.versionId())).isEqualTo("PUBLISHED");
            assertThat(task.getDecisionMethod()).isEqualTo(ReviewDecisionMethod.SYSTEM_AUTOMATIC);
            assertThat(recorder.count(ReviewSubmittedEvent.class)).isZero();
        } else {
            assertThat(status("skill_version", fixture.versionId())).isEqualTo("PENDING_REVIEW");
            assertThat(task.isAutoPublicationCancelled()).isTrue();
            assertThat(task.getAutoPublicationGrantId()).isEqualTo(original);
            assertThat(recorder.count(ReviewSubmittedEvent.class)).isEqualTo(1);
        }
        assertThat(recorder.count(SkillPublishedEvent.class)).isLessThanOrEqualTo(1);
    }

    @Test
    void scanCompletionDoesNotDeadlockWithDiscoveryNamespaceLock() throws Exception {
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            // Simulates recordDiscoveryBatch(CURATED_REPOSITORY): takes the same namespace row lock
            // the production discovery path now uses (FOR NO KEY UPDATE, compatible with the FK
            // FOR KEY SHARE the scan transaction takes), then upserts the existing source binding.
            var discovery = pool.submit(() -> {
                start.await();
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    jdbc.queryForObject("SELECT id FROM namespace WHERE id = ? FOR NO KEY UPDATE",
                            Long.class, fixture.namespaceId());
                    jdbc.update("""
                            INSERT INTO github_source_binding
                                (namespace_id, repository_id, owner_login, repository_name,
                                 default_branch, visibility, status)
                            VALUES (?, ?, 'octocat', 'hello-world', 'main', 'PUBLIC', 'ACTIVE')
                            ON CONFLICT (namespace_id, repository_id) DO UPDATE
                            SET owner_login = EXCLUDED.owner_login,
                                updated_at = CURRENT_TIMESTAMP
                            """, fixture.namespaceId(),
                            jdbc.queryForObject("SELECT repository_id FROM github_source_binding WHERE id=?",
                                    Long.class, fixture.sourceId()));
                });
                return true;
            });
            // The scan-completion path now locks github_source_binding -> skill -> skill_version
            // (no namespace lock), so it cannot form an AB-BA deadlock with the discovery path.
            var complete = pool.submit(() -> {
                start.await();
                complete(SecurityVerdict.SAFE);
                return true;
            });
            start.countDown();
            discovery.get(30, java.util.concurrent.TimeUnit.SECONDS);
            complete.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }
        // Whichever order they ran, no deadlock was raised and the trusted round still settled.
        assertThat(recorder.count(SkillPublishedEvent.class)).isEqualTo(1);
    }

    @Test
    void migratedSchemaDefaultsSourcesToUntrusted() {
        Map<String, Object> defaults = jdbc.queryForMap("""
                SELECT is_nullable, column_default FROM information_schema.columns
                WHERE table_name = 'github_source_binding' AND column_name = 'auto_publish_trust_policy_json'
                """);
        assertThat(defaults.get("is_nullable")).isEqualTo("NO");
        assertThat((String) defaults.get("column_default")).contains("'{}'");
        long fresh = new TransactionTemplate(transactions).execute(status -> jdbc.queryForObject(
                "INSERT INTO github_source_binding(namespace_id,repository_id,owner_login,repository_name,visibility,status) VALUES (?,'4242','fresh','fresh-repo','PUBLIC','ACTIVE') RETURNING id",
                Long.class, fixture.namespaceId()));
        assertThat(jdbc.queryForObject(
                "SELECT auto_publish_trust_grant_id FROM github_source_binding WHERE id=?",
                UUID.class, fresh)).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT auto_publish_trust_policy_json FROM github_source_binding WHERE id=?",
                String.class, fresh)).isEqualTo("{}");
    }

    private void complete(SecurityVerdict verdict) {
        scanning.processScanResult(fixture.scanTaskId(), fixture.versionId(), ScannerType.SKILL_SCANNER,
                new SecurityScanResponse("controlled-" + fixture.scanTaskId(), verdict,
                        verdict == SecurityVerdict.SAFE ? 0 : 1, null, List.of(), 0.1));
    }

    private void completeFailure() {
        scanning.processScanFailure(fixture.scanTaskId(), fixture.versionId(), ScannerType.SKILL_SCANNER, "timeout");
    }

    private String status(String table, Object id) {
        return jdbc.queryForObject("SELECT status FROM " + table + " WHERE id=?", String.class, id);
    }

    private Fixture createFixture() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO user_account(id,display_name,status) VALUES (?,?, 'ACTIVE') ON CONFLICT (id) DO NOTHING",
                "github-sync-publisher", "GitHub Publisher");
        jdbc.update("INSERT INTO user_account(id,display_name,status) VALUES (?,?, 'ACTIVE') ON CONFLICT (id) DO NOTHING",
                "admin", "Admin");
        jdbc.update("INSERT INTO namespace(slug,display_name,type,created_by) VALUES (?,'GitHub','CATALOG','github-sync-publisher') ON CONFLICT (slug) DO NOTHING",
                "github");
        long namespace = jdbc.queryForObject(
                "SELECT id FROM namespace WHERE slug=? AND type='CATALOG'",
                Long.class, "github");
        long skill = jdbc.queryForObject(
                "INSERT INTO skill(namespace_id,slug,owner_id,visibility,status,github_sync_managed,ownership_revision) VALUES (?,'sample-"+suffix+"','github-sync-publisher','PUBLIC','ACTIVE',TRUE,0) RETURNING id",
                Long.class, namespace);
        long repository = Math.abs(UUID.randomUUID().getLeastSignificantBits() % 1000000000) + 1;
        long source = jdbc.queryForObject(
                "INSERT INTO github_source_binding(namespace_id,repository_id,owner_login,repository_name,visibility,status) VALUES (?,'"+repository+"','octocat','hello-world','PUBLIC','ACTIVE') RETURNING id",
                Long.class, namespace);
        sources.findById(source).orElseThrow().grantAutoPublication("admin", "trusted", Instant.now());
        sources.save(sources.findById(source).orElseThrow());

        UUID run = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        jdbc.update("INSERT INTO github_sync_run(id,namespace_id,kind) VALUES (?,?,'REPOSITORY_SYNC')", run, namespace);
        jdbc.update("INSERT INTO github_sync_task(id,run_id,namespace_id,source_id,kind,mode,status,fixed_commit_sha,dedupe_key,snapshot_json) VALUES (?,?,?,?,'REPOSITORY_SYNC','FULL','ACQUISITION_COMPLETE',?,?,'{}')",
                task, run, namespace, source, "a".repeat(40), suffix);

        UUID previousIngestion = ingestion(task, namespace, repository, "skill", "b".repeat(64), 1);
        long previousVersion = jdbc.queryForObject(
                "INSERT INTO skill_version(skill_id,version,status,github_sync_ingestion_id,published_at) VALUES (?,'1.0.0','PUBLISHED',?,now()) RETURNING id",
                Long.class, skill, previousIngestion);
        jdbc.update("UPDATE github_sync_package_ingestion SET status='APPROVED', published_skill_id=?, published_version_id=? WHERE id=?",
                skill, previousVersion, previousIngestion);
        jdbc.update("UPDATE skill SET latest_version_id=? WHERE id=?", previousVersion, skill);

        UUID ingestion = ingestion(task, namespace, repository, "skill", "c".repeat(64), 2);
        long version = jdbc.queryForObject(
                "INSERT INTO skill_version(skill_id,version,status,github_sync_ingestion_id,requested_visibility) VALUES (?,'1.1.0','SCANNING',?,'PUBLIC') RETURNING id",
                Long.class, skill, ingestion);
        jdbc.update("UPDATE github_sync_package_ingestion SET status='READY_FOR_REVIEW', published_skill_id=?, published_version_id=? WHERE id=?",
                skill, version, ingestion);
        long review = jdbc.queryForObject(
                "INSERT INTO review_task(skill_version_id,skill_id,skill_version,namespace_id,subject_type,subject_id,subject_version_id,subject_version,submitted_by,origin_type,github_sync_ingestion_id) VALUES (?,?,?,?,'SKILL_VERSION',?,?,?,'github-sync-publisher','GITHUB_SYNC',?) RETURNING id",
                Long.class, version, skill, "1.1.0", namespace, skill, version, "1.1.0", ingestion);
        UUID grant = sources.findById(source).orElseThrow().getAutoPublishTrustGrantId();
        jdbc.update("UPDATE review_task SET auto_publication_grant_id=?, submission_may_submit=TRUE WHERE id=?",
                grant, review);
        jdbc.update("INSERT INTO github_source_skill_binding(source_id,namespace_id,repository_id,skill_path,skill_id,latest_content_sha256,latest_ingestion_id,latest_revision) VALUES (?,?,?,'skill',?,?,?,2)",
                source, namespace, repository, skill, "c".repeat(64), ingestion);

        String scanTaskId = "scan-" + UUID.randomUUID();
        jdbc.update("INSERT INTO security_audit(skill_version_id,task_id,scanner_type,verdict,is_safe,findings_count,findings) VALUES (?,'"+scanTaskId+"','SKILL_SCANNER','SUSPICIOUS',FALSE,0,'[]')",
                version);
        return new Fixture(namespace, skill, source, version, review, ingestion, scanTaskId);
    }

    private UUID ingestion(UUID task, long namespace, long repository, String path, String digest, long leaseGeneration) {
        UUID admission = UUID.randomUUID();
        UUID upload = UUID.randomUUID();
        UUID ingestion = UUID.randomUUID();
        String commit = String.format("%040d", leaseGeneration);
        jdbc.update("INSERT INTO github_sync_package_admission(id,task_id,namespace_id,repository_id,commit_sha,skill_path,lease_generation) VALUES (?,?,?,?,?,?,?)",
                admission, task, namespace, repository, commit, path, leaseGeneration);
        jdbc.update("INSERT INTO github_sync_staged_upload(id,admission_id,object_key,mode,ticket_hash,size_bytes,sha256,status,expires_at) VALUES (?,?,?,'LOCAL_STREAM',?,1,?,'ACCEPTED',now()+interval '1 day')",
                upload, admission, upload.toString(), digest, digest);
        jdbc.update("INSERT INTO github_sync_package_ingestion(id,task_id,admission_id,upload_id,namespace_id,repository_id,commit_sha,skill_path,object_key,size_bytes,sha256,status,content_sha256,validated_at,license_evidence_json) VALUES (?,?,?,?,?,?,?,?,?,1,?,'VALIDATED',?,now(),?::jsonb)",
                ingestion, task, admission, upload, namespace, repository, commit, path,
                upload.toString(), digest, digest, LICENSE);
        return ingestion;
    }

    private record Fixture(long namespaceId, long skillId, long sourceId, long versionId,
                           long reviewId, UUID ingestionId, String scanTaskId) {}
}
