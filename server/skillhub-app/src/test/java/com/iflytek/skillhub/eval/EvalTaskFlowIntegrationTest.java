package com.iflytek.skillhub.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.audit.AuditLogRepository;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalReportRepository;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskRepository;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillFileRepository;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.service.eval.EvalDatasetAppService;
import com.iflytek.skillhub.service.eval.EvalTaskAppService;
import com.iflytek.skillhub.service.eval.EvalTaskAppService.CreatedTaskPlan;
import com.iflytek.skillhub.service.eval.EvalTaskOrchestrator;
import com.iflytek.skillhub.service.eval.RecordedEvalModelClient;
import com.iflytek.skillhub.service.eval.RecordedEvalRunner;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "skillhub.discovery.enabled=true",
        "skillhub.eval.enabled=true",
        "skillhub.eval.allow-recorded-runner=true",
        "skillhub.eval.default-runtime=recorded",
        "skillhub.eval.runner-poll-interval-ms=20",
        "skillhub.eval.llm.mode=recorded"
})
@Import({TestRedisConfig.class, EvalTaskFlowIntegrationTest.EvalTaskTestStorageConfig.class})
@Testcontainers
class EvalTaskFlowIntegrationTest {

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

    private static final String OWNER = "task-eval-owner";
    private static final String NS_MEMBER = "task-eval-member";
    private static final String ADMIN = "task-eval-admin";
    private static final String NS_SLUG = "eval-task-flow-ns";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserAccountRepository userAccountRepository;
    @Autowired private NamespaceRepository namespaceRepository;
    @Autowired private NamespaceMemberRepository namespaceMemberRepository;
    @Autowired private SkillRepository skillRepository;
    @Autowired private SkillVersionRepository skillVersionRepository;
    @Autowired private SkillFileRepository skillFileRepository;
    @Autowired private EvalTaskRepository evalTaskRepository;
    @Autowired private EvalReportRepository evalReportRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ObjectStorageService objectStorageService;
    @Autowired private EvalTaskAppService evalTaskAppService;
    @Autowired private EvalDatasetAppService evalDatasetAppService;
    @Autowired private EvalProperties evalProperties;
    @Autowired private MessageSource messageSource;
    @Autowired private EvalModelClient evalModelClient;
    @Autowired private List<EvalRunner> runners;

    private Long primarySkillId;
    private Long secondarySkillId;

    @TestConfiguration
    static class EvalTaskTestStorageConfig {

        @Bean
        @Primary
        ObjectStorageService inMemoryObjectStorage() {
            return new EvalDatasetFlowIntegrationTest.InMemoryObjectStorage();
        }
    }

    @BeforeEach
    void setUpFixtures() {
        ensureUser(OWNER);
        ensureUser(NS_MEMBER);
        ensureUser(ADMIN);

        Namespace namespace = namespaceRepository.findBySlug(NS_SLUG).orElseGet(() -> {
            Namespace ns = new Namespace(NS_SLUG, "Eval Task Flow NS", OWNER);
            ns.setStatus(NamespaceStatus.ACTIVE);
            Namespace saved = namespaceRepository.save(ns);
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), OWNER, NamespaceRole.OWNER));
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), NS_MEMBER, NamespaceRole.MEMBER));
            return saved;
        });
        if (namespace.getStatus() != NamespaceStatus.ACTIVE) {
            namespace.setStatus(NamespaceStatus.ACTIVE);
            namespaceRepository.save(namespace);
        }

        if (primarySkillId == null) {
            primarySkillId = seedPublishedSkill(namespace.getId(), "task-primary-skill", SkillVisibility.PUBLIC);
            secondarySkillId = seedPublishedSkill(namespace.getId(), "task-secondary-skill", SkillVisibility.PRIVATE);
        }
        recordedRunner().resetFixtures();
        if (evalModelClient instanceof RecordedEvalModelClient recordedModel) {
            recordedModel.clearFixtures();
        }
    }

    @Test
    void customAndOnDemandAutoTasksPersistExecutionIdsReleaseRunnerMemoryAndProduceIdempotentReports()
            throws Exception {
        String datasetJson = """
                {
                  "schemaVersion": "v1",
                  "cases": [
                    {"caseId": "t-pass", "input": "say hello", "rule": {"type": "CONTAINS", "expected": "hello"}},
                    {"caseId": "t-fail", "input": "compute 2+2", "rule": {"type": "EXACT", "expected": "4"}}
                  ]
                }
                """;
        String dsResp = mockMvc.perform(post("/api/v1/eval/datasets/custom")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "name", "task-custom-suite",
                                "datasetJson", datasetJson
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long datasetId = objectMapper.readTree(dsResp).path("data").path("id").asLong();

        recordedRunner().registerCaseOutput("t-pass", "hello from recorded agent");
        recordedRunner().registerCaseOutput("t-fail", "5");

        String taskResp = mockMvc.perform(post("/api/v1/eval/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "datasetId", datasetId,
                                "runtimeType", "recorded"
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long taskId = objectMapper.readTree(taskResp).path("data").path("id").asLong();

        JsonNode finishedTask = awaitTerminalTask(taskId);
        assertThat(finishedTask.path("status").asText()).isEqualTo("SUCCEEDED");
        long reportId = finishedTask.path("reportId").asLong();
        assertThat(reportId).isPositive();

        // Verify real handle executionId was persisted to eval_task.container_id for restart reconciliation
        EvalTask persisted = evalTaskRepository.findById(taskId).orElseThrow();
        assertThat(persisted.getContainerId()).isEqualTo("recorded-exec-" + taskId);

        // Duplicate report settlement attempt must be a no-op
        EvalReport duplicateCandidate = EvalReport.create(
                taskId, List.of(), 1.0, null, null, Instant.now());
        evalTaskAppService.settleSucceededWithIdempotentReport(taskId, duplicateCandidate);
        assertThat(evalReportRepository.findByTaskId(taskId).orElseThrow().getId()).isEqualTo(reportId);

        // Logs remain readable from ObjectStorage even after runner in-memory state was released
        String beforePostCancelLogResp = mockMvc.perform(get("/api/v1/eval/tasks/" + taskId + "/logs")
                        .param("offset", "0").param("maxBytes", "4096")
                        .with(asUser(NS_MEMBER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eof").value(true))
                .andExpect(jsonPath("$.data.content").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String originalLogContent = objectMapper.readTree(beforePostCancelLogResp)
                .path("data").path("content").asText();
        assertThat(originalLogContent).contains("finished cases=2");

        // Cancelling an already-SUCCEEDED task must be a strict no-op and MUST NOT overwrite its stored run.log
        mockMvc.perform(post("/api/v1/eval/tasks/" + taskId + "/cancel")
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));

        String afterPostCancelLogResp = mockMvc.perform(get("/api/v1/eval/tasks/" + taskId + "/logs")
                        .param("offset", "0").param("maxBytes", "4096")
                        .with(asUser(NS_MEMBER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eof").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(afterPostCancelLogResp).path("data").path("content").asText())
                .isEqualTo(originalLogContent);

        mockMvc.perform(get("/api/web/eval/tasks/" + taskId + "/report").with(asUser(NS_MEMBER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(reportId))
                .andExpect(jsonPath("$.data.overallScore").value(0.5))
                .andExpect(jsonPath("$.data.logUri").doesNotExist())
                .andExpect(jsonPath("$.data.trajectoryUri").doesNotExist());

        mockMvc.perform(get("/api/v1/eval/tasks/" + taskId + "/trajectory").with(asUser(NS_MEMBER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskId").value(taskId))
                .andExpect(jsonPath("$.data.trajectory.events.length()").value(2));

        // On-demand autoGenerateDataset=true task
        String autoTaskResp = mockMvc.perform(post("/api/web/eval/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "autoGenerateDataset", true,
                                "autoCaseCount", 2
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long autoTaskId = objectMapper.readTree(autoTaskResp).path("data").path("id").asLong();

        JsonNode finishedAutoTask = awaitTerminalTask(autoTaskId);
        assertThat(finishedAutoTask.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(finishedAutoTask.path("datasetId").asLong()).isPositive();

        var createAudits = auditLogRepository.search(OWNER, "EVAL_TASK_CREATE", PageRequest.of(0, 10));
        assertThat(createAudits.getContent()).extracting(a -> a.getTargetId()).contains(taskId, autoTaskId);
    }

    @Test
    void supportsCancellationAfterNamespaceFreezeWatchdogTimeoutCleanStatusReasonAndQueueFullRejection()
            throws Exception {
        recordedRunner().setSimulatedStepDelayMs(800L);

        // 1. Start a running task, freeze the namespace, and verify new task creation is blocked (403)
        //    while cancelling the already-running task still succeeds (200 CANCELLED)
        String cancelTaskResp = mockMvc.perform(post("/api/v1/eval/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "autoGenerateDataset", true,
                                "autoCaseCount", 4,
                                "timeoutSeconds", 30
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long cancelTaskId = objectMapper.readTree(cancelTaskResp).path("data").path("id").asLong();

        Namespace ns = namespaceRepository.findBySlug(NS_SLUG).orElseThrow();
        ns.setStatus(NamespaceStatus.FROZEN);
        namespaceRepository.save(ns);
        try {
            mockMvc.perform(post("/api/v1/eval/tasks")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "skillId", primarySkillId,
                                    "autoGenerateDataset", true
                            )))
                            .with(asUser(OWNER)).with(csrf()))
                    .andExpect(status().isForbidden());

            mockMvc.perform(post("/api/v1/eval/tasks/" + cancelTaskId + "/cancel")
                            .with(asUser(OWNER)).with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.data.cancelRequested").value(true));
        } finally {
            ns.setStatus(NamespaceStatus.ACTIVE);
            namespaceRepository.save(ns);
        }

        // 2. Enqueue-armed watchdog timeout test (1s timeout vs 4 * 800ms execution)
        String timeoutTaskResp = mockMvc.perform(post("/api/v1/eval/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "autoGenerateDataset", true,
                                "autoCaseCount", 4,
                                "timeoutSeconds", 1
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long timeoutTaskId = objectMapper.readTree(timeoutTaskResp).path("data").path("id").asLong();

        JsonNode timedOut = awaitTerminalTask(timeoutTaskId);
        assertThat(timedOut.path("status").asText()).isEqualTo("TIMEOUT");

        // 3. Domain failure renders localized statusReason without leaking raw message keys or Java exception names
        recordedRunner().setSimulatedStepDelayMs(0L);
        ((RecordedEvalModelClient) evalModelClient).registerFixture(
                "task-primary-skill", "{\"schemaVersion\":\"broken\"}");

        String failedTaskResp = mockMvc.perform(post("/api/v1/eval/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "autoGenerateDataset", true,
                                "autoCaseCount", 1
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long failedTaskId = objectMapper.readTree(failedTaskResp).path("data").path("id").asLong();

        JsonNode failedNode = awaitTerminalTask(failedTaskId);
        assertThat(failedNode.path("status").asText()).isEqualTo("FAILED");
        String statusReason = failedNode.path("statusReason").asText();
        assertThat(statusReason).doesNotContain("error.eval.").doesNotContain("Exception");
        ((RecordedEvalModelClient) evalModelClient).clearFixtures();

        // 4. Queue-full RejectedExecutionException settles task cleanly as FAILED
        Executor rejectingExecutor = runnable -> {
            throw new RejectedExecutionException("saturated");
        };
        ScheduledExecutorService localTimer = Executors.newSingleThreadScheduledExecutor();
        try {
            EvalTaskOrchestrator saturatedOrchestrator = new EvalTaskOrchestrator(
                    evalTaskAppService, evalDatasetAppService, evalProperties,
                    messageSource, rejectingExecutor, localTimer);
            CreatedTaskPlan rejectedPlan = evalTaskAppService.createPendingTask(
                    new com.iflytek.skillhub.dto.CreateEvalTaskRequest(
                            primarySkillId, null, null, true, "rej-ds", 1, "recorded", 30),
                    OWNER,
                    Map.of(ns.getId(), NamespaceRole.OWNER),
                    Set.of(),
                    null
            );
            EvalTask rejectedTask = saturatedOrchestrator.enqueue(rejectedPlan);
            assertThat(rejectedTask.getStatus()).isEqualTo(EvalTaskStatus.FAILED);
            assertThat(rejectedTask.getStatusReason()).contains("queue is full");
        } finally {
            localTimer.shutdownNow();
        }
    }

    @Test
    void enforcesAuthBeforeRunnerChecksAndRejectsCrossSkillDatasetBinding() throws Exception {
        mockMvc.perform(post("/api/v1/eval/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "autoGenerateDataset", true,
                                "runtimeType", "nonexistent-runtime"
                        )))
                        .with(asUser(NS_MEMBER)).with(csrf()))
                .andExpect(status().isForbidden());

        String otherSkillDsResp = mockMvc.perform(post("/api/v1/eval/datasets/auto")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", secondarySkillId,
                                "name", "secondary-ds",
                                "caseCount", 1
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long secondaryDatasetId = objectMapper.readTree(otherSkillDsResp).path("data").path("id").asLong();

        mockMvc.perform(post("/api/v1/eval/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", primarySkillId,
                                "datasetId", secondaryDatasetId
                        )))
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void openApiExposesEvalTaskContractsAndExportsUpdatedSpec() throws Exception {
        String schema = mockMvc.perform(get("/v3/api-docs").with(asUser(ADMIN, "SUPER_ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode root = objectMapper.readTree(schema);
        JsonNode schemas = root.path("components").path("schemas");
        assertThat(schemas.has("CreateEvalTaskRequest")).isTrue();
        assertThat(schemas.has("EvalTaskResponse")).isTrue();
        assertThat(schemas.has("EvalReportResponse")).isTrue();
        assertThat(schemas.path("EvalReportResponse").path("properties").has("logUri")).isFalse();
        assertThat(schemas.path("EvalReportResponse").path("properties").has("trajectoryUri")).isFalse();
        assertThat(schemas.has("EvalLogChunkResponse")).isTrue();
        assertThat(schemas.has("EvalTrajectoryResponse")).isTrue();

        JsonNode paths = root.path("paths");
        for (String prefix : new String[]{"/api/v1/eval/tasks", "/api/web/eval/tasks"}) {
            assertThat(paths.path(prefix).path("post").path("operationId").asText()).startsWith("createEvalTask");
            assertThat(paths.path(prefix).path("get").path("operationId").asText()).startsWith("listEvalTasks");
            assertThat(paths.path(prefix + "/{taskId}").path("get").path("operationId").asText()).startsWith("getEvalTask");
            assertThat(paths.path(prefix + "/{taskId}/cancel").path("post").path("operationId").asText()).startsWith("cancelEvalTask");
            assertThat(paths.path(prefix + "/{taskId}/logs").path("get").path("operationId").asText()).startsWith("readEvalTaskLogs");
            assertThat(paths.path(prefix + "/{taskId}/report").path("get").path("operationId").asText()).startsWith("getEvalTaskReport");
            assertThat(paths.path(prefix + "/{taskId}/trajectory").path("get").path("operationId").asText()).startsWith("readEvalTaskTrajectory");
        }
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "eval-tasks-openapi.json"), schema, StandardCharsets.UTF_8);
    }

    private JsonNode awaitTerminalTask(long taskId) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            String resp = mockMvc.perform(get("/api/v1/eval/tasks/" + taskId).with(asUser(OWNER)))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            JsonNode data = objectMapper.readTree(resp).path("data");
            EvalTaskStatus st = EvalTaskStatus.valueOf(data.path("status").asText());
            if (st.isTerminal()) {
                return data;
            }
            Thread.sleep(40L);
        }
        throw new AssertionError("Task " + taskId + " did not reach a terminal status within 10s");
    }

    private RecordedEvalRunner recordedRunner() {
        return runners.stream()
                .filter(RecordedEvalRunner.class::isInstance)
                .map(RecordedEvalRunner.class::cast)
                .findFirst()
                .orElseThrow();
    }

    private Long seedPublishedSkill(Long namespaceId, String slug, SkillVisibility visibility) {
        List<Skill> existing = skillRepository.findByNamespaceIdAndSlug(namespaceId, slug);
        if (!existing.isEmpty()) {
            return existing.get(0).getId();
        }
        Skill skill = skillRepository.save(new Skill(namespaceId, slug, OWNER, visibility));
        SkillVersion version = new SkillVersion(skill.getId(), "1.0.0", OWNER);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version = skillVersionRepository.save(version);

        skill.setLatestVersionId(version.getId());
        skillRepository.save(skill);

        String skillMd = "---\nname: " + slug + "\ndescription: Demo skill\n---\n# " + slug + "\n";
        byte[] bytes = skillMd.getBytes(StandardCharsets.UTF_8);
        String storageKey = "skills/" + skill.getId() + "/" + version.getId() + "/SKILL.md";
        objectStorageService.putObject(storageKey, new ByteArrayInputStream(bytes), bytes.length, "text/markdown");
        skillFileRepository.save(new SkillFile(
                version.getId(), "SKILL.md", (long) bytes.length, "text/markdown", "sha256-demo", storageKey));
        return skill.getId();
    }

    private void ensureUser(String userId) {
        if (userAccountRepository.findById(userId).isEmpty()) {
            userAccountRepository.save(new UserAccount(userId, userId, userId + "@example.com", null));
        }
    }

    private static RequestPostProcessor asUser(String userId, String... platformRoles) {
        PlatformPrincipal principal = new PlatformPrincipal(
                userId, userId, userId + "@example.com", null, "local", Set.of(platformRoles));
        List<SimpleGrantedAuthority> authorities = platformRoles.length == 0
                ? List.of()
                : List.of(new SimpleGrantedAuthority("ROLE_" + String.join("_", platformRoles)));
        return authentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
    }
}
