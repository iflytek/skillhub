package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.eval.DatasetSource;
import com.iflytek.skillhub.domain.eval.DatasetStatus;
import com.iflytek.skillhub.domain.eval.EvalCaseResult;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalDatasetRepository;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalReportRepository;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskRepository;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
class EvalPersistenceTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EvalDatasetRepository datasetRepository;

    @Autowired
    private EvalTaskRepository taskRepository;

    @Autowired
    private EvalReportRepository reportRepository;

    @Test
    void datasetTaskAndJsonbReportRoundTripPreserveDeterministicTimestampsAndUniqueReport() {
        Instant now = Instant.parse("2026-12-27T09:00:00Z");
        Fixture fixture = persistSkillFixture("eval-roundtrip");

        EvalDataset dataset = EvalDataset.createDraft(
                fixture.namespace.getId(),
                fixture.skill.getId(),
                "smoke-suite",
                DatasetSource.USER_PROVIDED,
                "v1",
                "user-eval",
                now
        );
        dataset.markValidated(2, now.plusSeconds(1));
        dataset.freeze("eval/datasets/smoke-suite/snapshot.json", now.plusSeconds(2));
        dataset = datasetRepository.save(dataset);

        EvalTask task = EvalTask.create(
                fixture.namespace.getId(),
                fixture.skill.getId(),
                fixture.version.getId(),
                fixture.version.getVersion(),
                dataset.getId(),
                "python-agent",
                120,
                "user-eval",
                now.plusSeconds(3)
        );
        task.markPreparing(now.plusSeconds(4));
        task.markQueued(now.plusSeconds(5));
        task.markRunning("container-1", now.plusSeconds(6));
        task = taskRepository.save(task);
        entityManager.flush();

        List<EvalTask> active = taskRepository.findBatchByStatusInAfterId(
                List.of(EvalTaskStatus.RUNNING), 0L, 10);
        assertThat(active).extracting(EvalTask::getId).contains(task.getId());

        EvalReport report = EvalReport.create(
                task.getId(),
                List.of(
                        new EvalCaseResult("c1", "ping", "pong", "pong", true, 1.0, "matched"),
                        new EvalCaseResult("c2", "2+2", "4", "5", false, 0.0, "mismatch")
                ),
                0.5,
                "eval/tasks/" + task.getId() + "/run.log",
                "eval/tasks/" + task.getId() + "/trajectory.json",
                now.plusSeconds(10)
        );
        report = reportRepository.save(report);

        task.markScoring(now.plusSeconds(9));
        Instant finishedAt = now.plusSeconds(11);
        task.markSucceeded(report.getId(), finishedAt);
        taskRepository.save(task);
        entityManager.flush();
        entityManager.clear();

        EvalDataset loadedDataset = datasetRepository.findById(dataset.getId()).orElseThrow();
        assertThat(loadedDataset.getStatus()).isEqualTo(DatasetStatus.FROZEN);
        assertThat(loadedDataset.displayType()).isEqualTo("custom");
        assertThat(loadedDataset.getUpdatedAt()).isEqualTo(now.plusSeconds(2));

        EvalTask loadedTask = taskRepository.findById(task.getId()).orElseThrow();
        assertThat(loadedTask.getStatus()).isEqualTo(EvalTaskStatus.SUCCEEDED);
        assertThat(loadedTask.getReportId()).isEqualTo(report.getId());
        assertThat(loadedTask.getUpdatedAt()).isEqualTo(finishedAt);
        assertThat(loadedTask.getOptimisticVersion()).isNotNull();

        EvalReport loadedReport = reportRepository.findByTaskId(task.getId()).orElseThrow();
        assertThat(loadedReport.getOverallScore()).isEqualTo(0.5);
        assertThat(loadedReport.totalCount()).isEqualTo(2);
        assertThat(loadedReport.passedCount()).isEqualTo(1);
        assertThat(loadedReport.getCaseResults().get(0).caseId()).isEqualTo("c1");

        EvalReport duplicate = EvalReport.create(
                loadedTask.getId(),
                List.of(new EvalCaseResult("c1", "ping", "pong", "pong", true, 1.0, "dup")),
                1.0,
                null,
                null,
                now.plusSeconds(12)
        );
        assertThatThrownBy(() -> {
            reportRepository.save(duplicate);
            entityManager.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void referencedDatasetCannotBeDeletedStandaloneWhileHardDeletingSkillCascadesCleanly() {
        Instant now = Instant.parse("2026-12-27T09:30:00Z");
        Fixture fixture = persistSkillFixture("eval-cascade");

        EvalDataset dataset = datasetRepository.save(EvalDataset.createDraft(
                fixture.namespace.getId(),
                fixture.skill.getId(),
                "auto-suite",
                DatasetSource.MODEL_GENERATED,
                "v1",
                "user-eval",
                now
        ));
        EvalTask task = taskRepository.save(EvalTask.create(
                fixture.namespace.getId(),
                fixture.skill.getId(),
                fixture.version.getId(),
                fixture.version.getVersion(),
                dataset.getId(),
                "python-agent",
                120,
                "user-eval",
                now
        ));
        entityManager.flush();

        Long datasetId = dataset.getId();
        Long taskId = task.getId();

        // ON DELETE RESTRICT prevents detaching a dataset still referenced by an eval_task
        assertThatThrownBy(() -> entityManager.createNativeQuery(
                        "SAVEPOINT sp_restrict; DELETE FROM eval_dataset WHERE id = :id")
                .setParameter("id", datasetId)
                .executeUpdate())
                .isInstanceOf(PersistenceException.class);
        entityManager.createNativeQuery("ROLLBACK TO SAVEPOINT sp_restrict").executeUpdate();

        // Platform hard-delete order (skill_version first, then skill) cascades both cleanly
        entityManager.createNativeQuery("DELETE FROM skill_version WHERE skill_id = :id")
                .setParameter("id", fixture.skill.getId())
                .executeUpdate();
        entityManager.createNativeQuery("DELETE FROM skill WHERE id = :id")
                .setParameter("id", fixture.skill.getId())
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();

        assertThat(datasetRepository.findById(datasetId)).isEmpty();
        assertThat(taskRepository.findById(taskId)).isEmpty();
    }

    private Fixture persistSkillFixture(String slugSuffix) {
        if (entityManager.find(UserAccount.class, "user-eval") == null) {
            entityManager.persist(new UserAccount("user-eval", "Eval Tester", "eval@example.com", null));
            entityManager.flush();
        }
        Namespace namespace = new Namespace("ns-" + slugSuffix, "NS " + slugSuffix, "user-eval");
        entityManager.persist(namespace);
        entityManager.flush();

        Skill skill = new Skill(namespace.getId(), "skill-" + slugSuffix, "user-eval", SkillVisibility.PUBLIC);
        entityManager.persist(skill);
        entityManager.flush();

        SkillVersion version = new SkillVersion(skill.getId(), "1.0.0", "user-eval");
        entityManager.persist(version);
        entityManager.flush();

        return new Fixture(namespace, skill, version);
    }

    private record Fixture(Namespace namespace, Skill skill, SkillVersion version) {
    }
}
