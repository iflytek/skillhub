package com.iflytek.skillhub.eval;

import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.support.PostgresTestImage;
import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.DatasetSource;
import com.iflytek.skillhub.domain.eval.EvalCaseResult;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalDatasetRepository;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalReportRepository;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskRepository;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.service.eval.EvalTaskAppService;
import com.iflytek.skillhub.service.eval.EvalTaskLifecycleManager;
import com.iflytek.skillhub.service.eval.EvalTaskLifecycleManager.ReconciliationSummary;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "skillhub.eval.enabled=true",
        "skillhub.eval.allow-recorded-runner=true",
        "skillhub.eval.default-runtime=recorded",
        "skillhub.eval.llm.mode=recorded",
        "skillhub.eval.recovery.startup-enabled=false",
        "skillhub.eval.recovery.scheduled-enabled=false",
        "skillhub.eval.recovery.grace-seconds=60",
        "skillhub.eval.recovery.orphan-stage-min-age-seconds=120"
})
@Import(TestRedisConfig.class)
@Testcontainers
class EvalLifecycleRecoveryIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(PostgresTestImage.name());

    private static final Path TEST_STAGE_ROOT = Paths.get(
            System.getProperty("java.io.tmpdir"),
            "skillhub-eval-recovery-test-" + UUID.randomUUID().toString().substring(0, 8)
    );

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("skillhub.eval.docker.stage-root-dir", TEST_STAGE_ROOT::toString);
    }

    @Autowired
    private EvalTaskLifecycleManager lifecycleManager;

    @Autowired
    private EvalTaskAppService evalTaskAppService;

    @Autowired
    private EvalProperties evalProperties;

    @Autowired
    private EvalTaskRepository evalTaskRepository;

    @Autowired
    private EvalDatasetRepository evalDatasetRepository;

    @Autowired
    private EvalReportRepository evalReportRepository;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private NamespaceRepository namespaceRepository;

    @Autowired
    private SkillRepository skillRepository;

    @Autowired
    private SkillVersionRepository skillVersionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long namespaceId;
    private Long skillId;
    private Long skillVersionId;
    private Long datasetId;

    @AfterAll
    static void cleanUpTempStageRoot() throws IOException {
        if (Files.exists(TEST_STAGE_ROOT)) {
            try (var walk = Files.walk(TEST_STAGE_ROOT)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
    }

    @BeforeEach
    void setUpFixtures() {
        jdbcTemplate.execute("DELETE FROM eval_report");
        jdbcTemplate.execute("DELETE FROM eval_task");
        jdbcTemplate.execute("DELETE FROM eval_dataset");

        String owner = "recovery-owner";
        if (userAccountRepository.findById(owner).isEmpty()) {
            userAccountRepository.save(new UserAccount(owner, owner, owner + "@example.com", null));
        }
        Namespace ns = namespaceRepository.findBySlug("eval-recovery-ns")
                .orElseGet(() -> namespaceRepository.save(
                        new Namespace("eval-recovery-ns", "Eval Recovery NS", owner)));
        namespaceId = ns.getId();

        Skill skill = skillRepository.findByNamespaceIdAndSlug(namespaceId, "recovery-skill")
                .stream()
                .findFirst()
                .orElseGet(() -> skillRepository.save(
                        new Skill(namespaceId, "recovery-skill", owner, SkillVisibility.PUBLIC)));
        skillId = skill.getId();

        SkillVersion version = skillVersionRepository.findBySkillIdAndVersion(skillId, "1.0.0")
                .orElseGet(() -> {
                    SkillVersion v = new SkillVersion(skillId, "1.0.0", owner);
                    v.setStatus(SkillVersionStatus.PUBLISHED);
                    v.setPublishedAt(Instant.now());
                    return skillVersionRepository.save(v);
                });
        skillVersionId = version.getId();

        Instant now = Instant.now();
        EvalDataset ds = EvalDataset.createDraft(
                namespaceId, skillId, "recovery-ds", DatasetSource.USER_PROVIDED, "v1", owner, now);
        ds.markValidated(1, now);
        ds.freeze("eval/datasets/recovery/snapshot.json", now);
        datasetId = evalDatasetRepository.save(ds).getId();

        assertThat(new EvalProperties().getRecovery().isStartupReconcileAllUnowned()).isFalse();
        evalProperties.getRecovery().setStartupReconcileAllUnowned(true);
        // Exercise multi-page keyset pagination across 4 tasks with batchSize=2
        evalProperties.getRecovery().setBatchSize(2);
        evalProperties.getDocker().setEnabled(false);
    }

    @Test
    void startupReconciliationConvergesInterruptedTasksRecoversPersistedReportsWithoutDuplicatesAndCleansContainers() {
        Instant now = Instant.now().minusSeconds(10);

        // 1. Interrupted PENDING task -> FAILED
        EvalTask pendingTask = evalTaskRepository.save(EvalTask.create(
                namespaceId, skillId, skillVersionId, "1.0.0", datasetId, "recorded", 120, "recovery-owner", now));

        // 2. Interrupted PREPARING task with prior cancelRequested=true -> CANCELLED
        EvalTask cancellingTask = EvalTask.create(
                namespaceId, skillId, skillVersionId, "1.0.0", datasetId, "recorded", 120, "recovery-owner", now);
        cancellingTask.markPreparing(now.plusSeconds(1));
        cancellingTask.requestCancel(now.plusSeconds(2));
        cancellingTask = evalTaskRepository.save(cancellingTask);

        // 3. Interrupted RUNNING task (optionally backed by a real dangling Docker container when available)
        String danglingContainerId = createOptionalPausedManagedContainer(777_001L);
        EvalTask runningTask = EvalTask.create(
                namespaceId, skillId, skillVersionId, "1.0.0", datasetId, "opencode", 120, "recovery-owner", now);
        runningTask.markPreparing(now.plusSeconds(1));
        runningTask.markQueued(now.plusSeconds(2));
        runningTask.markRunning(danglingContainerId != null ? danglingContainerId : "recorded-exec-crash",
                now.plusSeconds(3));
        runningTask = evalTaskRepository.save(runningTask);

        // 4. Crash during SCORING AFTER EvalReport row was already persisted -> recovers to SUCCEEDED (zero duplicate)
        EvalTask scoringWithReport = EvalTask.create(
                namespaceId, skillId, skillVersionId, "1.0.0", datasetId, "recorded", 120, "recovery-owner", now);
        scoringWithReport.markPreparing(now.plusSeconds(1));
        scoringWithReport.markQueued(now.plusSeconds(2));
        scoringWithReport.markRunning("recorded-exec-score", now.plusSeconds(3));
        scoringWithReport.markScoring(now.plusSeconds(4));
        scoringWithReport = evalTaskRepository.save(scoringWithReport);

        EvalReport preCrashReport = evalReportRepository.save(EvalReport.create(
                scoringWithReport.getId(),
                List.of(new EvalCaseResult("c-1", "in", "out", "out", true, 1.0, "matched")),
                1.0,
                "eval/tasks/" + scoringWithReport.getId() + "/run.log",
                null,
                now.plusSeconds(4)
        ));

        ReconciliationSummary firstPass = lifecycleManager.reconcileOnStartup();
        assertThat(firstPass.tasksRecoveredToSucceeded()).isEqualTo(1);
        assertThat(firstPass.tasksSettledAbnormal()).isEqualTo(3);

        assertThat(evalTaskRepository.findById(pendingTask.getId()).orElseThrow().getStatus())
                .isEqualTo(EvalTaskStatus.FAILED);
        assertThat(evalTaskRepository.findById(cancellingTask.getId()).orElseThrow().getStatus())
                .isEqualTo(EvalTaskStatus.CANCELLED);
        assertThat(evalTaskRepository.findById(runningTask.getId()).orElseThrow().getStatus())
                .isEqualTo(EvalTaskStatus.FAILED);

        EvalTask recoveredScoring = evalTaskRepository.findById(scoringWithReport.getId()).orElseThrow();
        assertThat(recoveredScoring.getStatus()).isEqualTo(EvalTaskStatus.SUCCEEDED);
        assertThat(recoveredScoring.getReportId()).isEqualTo(preCrashReport.getId());

        if (danglingContainerId != null) {
            assertThat(isContainerPresent(danglingContainerId)).isFalse();
        }

        // Second reconciliation pass + late zombie worker settlement attempt must be strict no-ops
        ReconciliationSummary secondPass = lifecycleManager.reconcileOnStartup();
        assertThat(secondPass.totalSettledTasks()).isZero();

        EvalReport competingDuplicate = EvalReport.create(
                scoringWithReport.getId(), List.of(), 0.0, null, null, Instant.now());
        evalTaskAppService.settleSucceededWithIdempotentReport(scoringWithReport.getId(), competingDuplicate);
        assertThat(evalReportRepository.findByTaskId(scoringWithReport.getId()).orElseThrow().getId())
                .isEqualTo(preCrashReport.getId());
        Integer totalReports = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM eval_report", Integer.class);
        assertThat(totalReports).isEqualTo(1);
    }

    @Test
    void multiReplicaModePreservesFreshPeerTasksWhilePeriodicSweeperExpiresStaleTasksAndOrphans()
            throws IOException {
        evalProperties.getRecovery().setStartupReconcileAllUnowned(false);
        Instant now = Instant.now();

        // Fresh peer task (created 5s ago, 300s timeout) must NOT be killed by multi-replica startup or sweep
        EvalTask freshPeerTask = EvalTask.create(
                namespaceId, skillId, skillVersionId, "1.0.0", datasetId, "recorded", 300, "recovery-owner",
                now.minusSeconds(5));
        freshPeerTask.markPreparing(now.minusSeconds(4));
        freshPeerTask.markQueued(now.minusSeconds(3));
        freshPeerTask.markRunning("recorded-exec-peer", now.minusSeconds(2));
        freshPeerTask = evalTaskRepository.save(freshPeerTask);

        // Expired stale task (created 10 minutes ago, 30s timeout + 60s grace = 90s deadline) -> TIMEOUT
        Instant tenMinAgo = now.minus(Duration.ofMinutes(10));
        EvalTask expiredTask = EvalTask.create(
                namespaceId, skillId, skillVersionId, "1.0.0", datasetId, "recorded", 30, "recovery-owner",
                tenMinAgo);
        expiredTask.markPreparing(tenMinAgo.plusSeconds(1));
        expiredTask.markQueued(tenMinAgo.plusSeconds(2));
        expiredTask.markRunning("recorded-exec-expired", tenMinAgo.plusSeconds(3));
        expiredTask = evalTaskRepository.save(expiredTask);
        // Backdate created_at in DB (since @PrePersist sets createdAt when null, here createdAt was passed explicitly)
        jdbcTemplate.update("UPDATE eval_task SET created_at = ? WHERE id = ?",
                java.sql.Timestamp.from(tenMinAgo), expiredTask.getId());

        // Plant an aged orphan staging directory for nonexistent task 999999 + active staging dir for freshPeerTask
        Files.createDirectories(TEST_STAGE_ROOT);
        Path orphanStageDir = Files.createDirectories(TEST_STAGE_ROOT.resolve("task-999999-a1b2c3d4"));
        Files.writeString(orphanStageDir.resolve("stale.txt"), "orphan");
        Files.setLastModifiedTime(orphanStageDir, FileTime.from(tenMinAgo));

        Path peerStageDir = Files.createDirectories(
                TEST_STAGE_ROOT.resolve("task-" + freshPeerTask.getId() + "-deadbeef"));
        Files.setLastModifiedTime(peerStageDir, FileTime.from(tenMinAgo));

        // Optional dangling labeled Docker container for nonexistent task 999999
        String orphanLabeledContainer = createOptionalPausedManagedContainer(999_999L);
        try {
            if (orphanLabeledContainer != null) {
                evalProperties.getDocker().setEnabled(true);
            }

            ReconciliationSummary sweepSummary = lifecycleManager.sweepStaleTasksAndOrphanResources();
            assertThat(sweepSummary.tasksSettledAbnormal()).isEqualTo(1);
            assertThat(sweepSummary.orphanStageDirsRemoved()).isEqualTo(1);

            assertThat(evalTaskRepository.findById(freshPeerTask.getId()).orElseThrow().getStatus())
                    .isEqualTo(EvalTaskStatus.RUNNING);
            assertThat(evalTaskRepository.findById(expiredTask.getId()).orElseThrow().getStatus())
                    .isEqualTo(EvalTaskStatus.TIMEOUT);

            assertThat(orphanStageDir).doesNotExist();
            assertThat(peerStageDir).exists();

            if (orphanLabeledContainer != null) {
                assertThat(sweepSummary.orphanContainersRemoved()).isGreaterThanOrEqualTo(1);
                assertThat(isContainerPresent(orphanLabeledContainer)).isFalse();
            }
        } finally {
            if (orphanLabeledContainer != null) {
                com.iflytek.skillhub.service.eval.DockerOpenCodeEvalRunner
                        .forceRemoveContainer("docker", orphanLabeledContainer);
            }
        }
    }

    private static String createOptionalPausedManagedContainer(long labeledTaskId) {
        try {
            Process check = new ProcessBuilder("docker", "image", "inspect", "postgres:16-alpine")
                    .redirectErrorStream(true).start();
            check.getInputStream().transferTo(OutputStream.nullOutputStream());
            if (!check.waitFor(5, TimeUnit.SECONDS) || check.exitValue() != 0) {
                return null;
            }
            String name = "skillhub-eval-" + labeledTaskId + "-" + UUID.randomUUID().toString().substring(0, 8);
            Process create = new ProcessBuilder(
                    "docker", "create",
                    "--name", name,
                    "--label", "skillhub.eval.managed=true",
                    "--label", "skillhub.eval.taskId=" + labeledTaskId,
                    "--network", "none",
                    "postgres:16-alpine",
                    "true"
            ).redirectErrorStream(true).start();
            byte[] out;
            try (InputStream in = create.getInputStream()) {
                out = in.readNBytes(4096);
            }
            if (!create.waitFor(10, TimeUnit.SECONDS) || create.exitValue() != 0) {
                return null;
            }
            String[] lines = new String(out, StandardCharsets.UTF_8).trim().split("\\R");
            return lines[lines.length - 1].trim();
        } catch (IOException | InterruptedException exception) {
            return null;
        }
    }

    private static boolean isContainerPresent(String containerId) {
        try {
            Process proc = new ProcessBuilder("docker", "inspect", containerId)
                    .redirectErrorStream(true).start();
            proc.getInputStream().transferTo(OutputStream.nullOutputStream());
            return proc.waitFor(10, TimeUnit.SECONDS) && proc.exitValue() == 0;
        } catch (IOException | InterruptedException exception) {
            return false;
        }
    }
}
