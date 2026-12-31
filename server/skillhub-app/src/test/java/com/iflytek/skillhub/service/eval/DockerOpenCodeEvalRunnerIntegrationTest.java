package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.DatasetSource;
import com.iflytek.skillhub.domain.eval.EvalCaseResult;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.EvalRunnerHandle;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillFileRepository;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.storage.ObjectMetadata;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Real-container contract, 5-dimensional isolation, and optional live-LLM verification suite for
 * {@link DockerOpenCodeEvalRunner} executing {@code OpenCode} inside {@code skillhub-eval-runner:latest}.
 *
 * <p>Automatically skips only when a local Docker daemon or {@code skillhub-eval-runner:latest}
 * image is absent.
 */
class DockerOpenCodeEvalRunnerIntegrationTest extends AbstractEvalRunnerContractTest {

    private static final String IMAGE_NAME = "skillhub-eval-runner:latest";
    private static final Long SKILL_ID = 10L;
    private static final Long VERSION_ID = 20L;
    private static final String SKILL_SLUG = "docker-contract-skill";

    private static boolean dockerImageReady;

    @TempDir
    Path tempStageRoot;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EvalDatasetValidator validator = new EvalDatasetValidator(objectMapper);
    private final EvalRuleEvaluator evaluator = new EvalRuleEvaluator(objectMapper);
    private final InMemoryStorage storage = new InMemoryStorage();
    private final InMemorySkillFileRepo skillFileRepo = new InMemorySkillFileRepo();
    private final SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
    private final List<DockerOpenCodeEvalRunner> createdRunners = new ArrayList<>();

    @BeforeAll
    static void detectDockerSandboxImage() {
        dockerImageReady = checkDockerImagePresent(IMAGE_NAME);
    }

    @BeforeEach
    void setUpSkillFixtures() {
        Assumptions.assumeTrue(dockerImageReady,
                "Skipping real-container test because Docker or " + IMAGE_NAME + " is not available");

        Skill skill = new Skill(1L, SKILL_SLUG, "owner", SkillVisibility.PUBLIC);
        setEntityId(skill, SKILL_ID);
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(skill));

        String skillMd = """
                ---
                name: docker-contract-skill
                description: Deterministic skill used to verify isolated OpenCode execution inside Docker.
                ---
                When asked for the verification phrase, output EXACTLY:
                OPENCODE_SANDBOX_VERIFIED_2026
                """;
        String probePy = """
                import json, os, pathlib, socket

                result = {}
                # 1. Network isolation (--network none)
                net_blocked = True
                for host, port in [("1.1.1.1", 53), ("host.docker.internal", 8080)]:
                    try:
                        s = socket.create_connection((host, port), timeout=0.5)
                        s.close()
                        net_blocked = False
                    except OSError:
                        pass
                result["networkBlocked"] = net_blocked

                # 2. Read-only rootfs & read-only staged input mount vs writable /workspace tmpfs
                def can_write(p):
                    try:
                        with open(p, "w", encoding="utf-8") as f:
                            f.write("x")
                        return True
                    except OSError:
                        return False

                result["rootfsReadOnly"] = not can_write("/etc/pwned") and not can_write("/app/pwned")
                result["inputMountReadOnly"] = not can_write("/eval-input/task.json")
                result["workspaceWritable"] = can_write("/workspace/probe-ok.txt")

                # 3. Non-root UID & dropped Linux capabilities & no-new-privileges
                result["uid"] = os.getuid()
                status_map = {}
                for line in pathlib.Path("/proc/self/status").read_text().splitlines():
                    if ":" in line:
                        k, v = line.split(":", 1)
                        status_map[k.strip()] = v.strip()
                result["capEff"] = status_map.get("CapEff", "")
                result["noNewPrivs"] = status_map.get("NoNewPrivs", "")

                # 4. cgroups v2 pids & memory limits
                def read_first(paths):
                    for p in paths:
                        fp = pathlib.Path(p)
                        if fp.exists():
                            return fp.read_text().strip()
                    return "missing"

                result["pidsMax"] = read_first(["/sys/fs/cgroup/pids.max", "/sys/fs/cgroup/pids/pids.max"])
                result["memoryMax"] = read_first(["/sys/fs/cgroup/memory.max", "/sys/fs/cgroup/memory/memory.limit_in_bytes"])
                result["pid1Comm"] = read_first(["/proc/1/comm"])

                # 5. Host LLM secret isolation
                leaked = [k for k, v in os.environ.items()
                          if "OPENROUTER" in k.upper() or "API_KEY" in k.upper() or "sk-canary" in v]
                result["leakedSecretCount"] = len(leaked)

                print(json.dumps(result, separators=(",", ":")))
                """;

        storage.putText("skills/20/SKILL.md", skillMd);
        storage.putText("skills/20/scripts/isolation_probe.py", probePy);
        skillFileRepo.setFiles(VERSION_ID, List.of(
                new SkillFile(VERSION_ID, "SKILL.md", (long) skillMd.length(), "text/markdown", null, "skills/20/SKILL.md"),
                new SkillFile(VERSION_ID, "scripts/isolation_probe.py", (long) probePy.length(),
                        "text/x-python", null, "skills/20/scripts/isolation_probe.py")
        ));
    }

    @AfterEach
    void closeRunners() {
        createdRunners.forEach(DockerOpenCodeEvalRunner::close);
        createdRunners.clear();
    }

    @Override
    protected EvalRunner createRunner() {
        return buildDockerRunner(buildRecordedProperties());
    }

    @Override
    protected EvalRunner createSlowRunnerForCancellation() {
        DockerOpenCodeEvalRunner slow = buildDockerRunner(buildRecordedProperties());
        slow.setSimulatedStepDelayMs(2_000L);
        return slow;
    }

    @Override
    protected EvalDataset prepareFrozenDataset(Long datasetId) {
        Instant now = Instant.parse("2026-12-27T12:00:00Z");
        String json = """
                {
                  "schemaVersion": "v1",
                  "cases": [
                    {
                      "caseId": "中文用例-1",
                      "input": "检查容器内 OpenCode 加载技能并返回问候",
                      "rule": {"type": "CONTAINS", "expected": "你好世界"}
                    },
                    {
                      "caseId": "case-2",
                      "input": "Check JSON field output",
                      "rule": {"type": "JSON_FIELD", "field": "data.ok", "expected": "true"}
                    }
                  ]
                }
                """;
        String uri = "eval/datasets/" + datasetId + "/snapshot.json";
        storage.putText(uri, json);

        EvalDataset dataset = EvalDataset.createDraft(
                1L, SKILL_ID, "docker-contract-suite", DatasetSource.USER_PROVIDED, "v1", "tester", now);
        setEntityId(dataset, datasetId);
        dataset.markValidated(2, now.plusSeconds(1));
        dataset.freeze(uri, now.plusSeconds(2));
        return dataset;
    }

    @Override
    protected EvalTask prepareRunningTask(Long taskId, Long datasetId) {
        Instant now = Instant.parse("2026-12-27T12:01:00Z");
        EvalTask task = EvalTask.create(
                1L, SKILL_ID, VERSION_ID, "1.0.0", datasetId, DockerOpenCodeEvalRunner.RUNTIME_TYPE, 90, "tester", now);
        setEntityId(task, taskId);
        task.markPreparing(now.plusSeconds(1));
        task.markQueued(now.plusSeconds(2));
        task.markRunning("pending-docker-" + taskId, now.plusSeconds(3));
        return task;
    }

    @Test
    void enforcesFiveDimensionalDockerIsolationAndDestroysContainerAndStageFiles() throws Exception {
        EvalProperties props = buildRecordedProperties();
        // Plant a canary host API key to prove it NEVER leaks into the container environment
        props.getLlm().setApiKey("sk-canary-host-only-never-leak");

        EvalAgentLlmGateway gateway = new EvalAgentLlmGateway(props.getLlm(), objectMapper);
        gateway.registerRecordedToolCall(
                "iso-probe",
                "bash",
                Map.of(
                        "command", "python3 .opencode/skills/" + SKILL_SLUG + "/scripts/isolation_probe.py",
                        "description", "Run 5-dimensional container isolation probe"
                )
        );

        DockerOpenCodeEvalRunner runner = buildDockerRunner(props, gateway);

        String probeDatasetJson = """
                {
                  "schemaVersion": "v1",
                  "cases": [
                    {
                      "caseId": "iso-probe",
                      "input": "Run the isolation probe script and return its JSON output.",
                      "rule": {"type": "JSON_FIELD", "field": "networkBlocked", "expected": "true"}
                    }
                  ]
                }
                """;
        String dsUri = "eval/datasets/701/snapshot.json";
        storage.putText(dsUri, probeDatasetJson);
        Instant now = Instant.now();
        EvalDataset dataset = EvalDataset.createDraft(
                1L, SKILL_ID, "iso-suite", DatasetSource.USER_PROVIDED, "v1", "tester", now);
        setEntityId(dataset, 701L);
        dataset.markValidated(1, now);
        dataset.freeze(dsUri, now);

        EvalTask task = prepareRunningTask(801L, 701L);
        EvalRunnerHandle handle = runner.submit(task, dataset);
        assertThat(handle.executionId()).hasSizeGreaterThanOrEqualTo(12);

        EvalTaskStatus terminal = awaitRunnerTerminalStatus(runner, task.getId(), 30_000L);
        assertThat(terminal)
                .as(() -> runner.readLog(task.getId(), 0L, 65_536).content())
                .isEqualTo(EvalTaskStatus.SUCCEEDED);

        EvalReport report = runner.readReport(task.getId()).orElseThrow();
        assertThat(report.getOverallScore()).isEqualTo(1.0);
        EvalCaseResult caseResult = report.getCaseResults().get(0);

        JsonNode probeJson = objectMapper.readTree(caseResult.actual().trim());
        assertThat(probeJson.path("networkBlocked").asBoolean()).isTrue();
        assertThat(probeJson.path("rootfsReadOnly").asBoolean()).isTrue();
        assertThat(probeJson.path("inputMountReadOnly").asBoolean()).isTrue();
        assertThat(probeJson.path("workspaceWritable").asBoolean()).isTrue();
        assertThat(probeJson.path("uid").asInt()).isEqualTo(10001);
        assertThat(probeJson.path("capEff").asText()).isEqualTo("0000000000000000");
        assertThat(probeJson.path("noNewPrivs").asText()).isEqualTo("1");
        assertThat(probeJson.path("pidsMax").asText()).isEqualTo("64");
        assertThat(probeJson.path("memoryMax").asText()).isEqualTo("536870912");
        assertThat(probeJson.path("pid1Comm").asText()).contains("init");
        assertThat(probeJson.path("leakedSecretCount").asInt()).isZero();
        assertThat(new EvalProperties().getDocker().isEnabled()).isFalse();
        assertThat(DockerOpenCodeEvalRunner.sanitizeCpuToken("0.5", "1.0")).isEqualTo("0.5");
        assertThat(DockerOpenCodeEvalRunner.sanitizeCpuToken("2.25", "1.0")).isEqualTo("2.25");
        assertThat(DockerOpenCodeEvalRunner.sanitizeCpuToken("1.0 --privileged", "1.0")).isEqualTo("1.0");
        assertThat(DockerOpenCodeEvalRunner.sanitizeCpuToken("0", "1.0")).isEqualTo("1.0");

        // Verify trajectory recorded real OpenCode `skill` and `bash` tool executions
        String trajectoryJson = storage.readText(report.getTrajectoryUri());
        assertThat(trajectoryJson).contains("\"tool\" : \"skill\"").contains("\"tool\" : \"bash\"");

        // Verify container was completely removed from Docker daemon and temp staging dir is empty
        assertThat(isContainerPresent(handle.executionId())).isFalse();
        try (var remaining = Files.list(tempStageRoot)) {
            assertThat(remaining.toList()).isEmpty();
        }
    }

    @Test
    void executesRealOpenCodeInDockerAgainstLiveEndpointWhenEnvKeyConfigured() throws Exception {
        String liveKey = resolveOptionalLiveApiKey();
        Assumptions.assumeTrue(liveKey != null && !liveKey.isBlank(),
                "Skipping live LLM + Docker OpenCode E2E test because SKILLHUB_EVAL_LIVE_API_KEY is not set");

        String modelsEnv = System.getenv("SKILLHUB_EVAL_LIVE_MODELS");
        List<String> modelsToVerify = (modelsEnv == null || modelsEnv.isBlank())
                ? List.of("deepseek/deepseek-v4.1-flash-1214")
                : java.util.Arrays.stream(modelsEnv.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();

        String liveDatasetJson = """
                {
                  "schemaVersion": "v1",
                  "cases": [
                    {
                      "caseId": "live-opencode-1",
                      "input": "Please return the exact verification phrase defined by docker-contract-skill.",
                      "rule": {"type": "CONTAINS", "expected": "OPENCODE_SANDBOX_VERIFIED_2026"}
                    }
                  ]
                }
                """;
        String dsUri = "eval/datasets/901/snapshot.json";
        storage.putText(dsUri, liveDatasetJson);
        Instant now = Instant.now();
        EvalDataset dataset = EvalDataset.createDraft(
                1L, SKILL_ID, "live-opencode-suite", DatasetSource.USER_PROVIDED, "v1", "tester", now);
        setEntityId(dataset, 901L);
        dataset.markValidated(1, now);
        dataset.freeze(dsUri, now);

        long nextTaskId = 910L;
        for (String modelId : modelsToVerify) {
            EvalProperties props = buildRecordedProperties();
            props.getLlm().setMode("openai-compatible");
            props.getLlm().setBaseUrl("https://openrouter.ai/api/v1");
            props.getLlm().setApiKey(liveKey);
            props.getLlm().setModel(modelId);

            DockerOpenCodeEvalRunner runner = buildDockerRunner(props);
            EvalTask task = prepareRunningTask(nextTaskId++, 901L);
            runner.submit(task, dataset);

            EvalTaskStatus terminal = awaitRunnerTerminalStatus(runner, task.getId(), 90_000L);
            assertThat(terminal)
                    .as(() -> "model=" + modelId + "\n" + runner.readLog(task.getId(), 0L, 65_536).content())
                    .isEqualTo(EvalTaskStatus.SUCCEEDED);

            EvalReport report = runner.readReport(task.getId()).orElseThrow();
            assertThat(report.getOverallScore()).as("model=" + modelId).isEqualTo(1.0);
            assertThat(report.getCaseResults().get(0).actual()).contains("OPENCODE_SANDBOX_VERIFIED_2026");
        }
    }

    @Override
    @Test
    void submitPollsToSucceededProducesReportAndStreamsUtf8LogsAfterRelease() throws InterruptedException {
        EvalRunner runner = createRunner();
        EvalDataset dataset = prepareFrozenDataset(101L);
        EvalTask task = prepareRunningTask(201L, dataset.getId());

        EvalRunnerHandle handle = runner.submit(task, dataset);
        assertThat(handle.taskId()).isEqualTo(task.getId());
        assertThat(handle.executionId()).isNotBlank();
        assertThat(handle.runtimeType()).isEqualTo(runner.runtimeType());

        EvalTaskStatus terminal = awaitRunnerTerminalStatus(runner, task.getId(), 30_000L);
        assertThat(terminal)
                .as(() -> runner.readLog(task.getId(), 0L, 65_536).content())
                .isEqualTo(EvalTaskStatus.SUCCEEDED);

        EvalReport report = runner.readReport(task.getId()).orElseThrow();
        assertThat(report.getTaskId()).isEqualTo(task.getId());
        assertThat(report.totalCount()).isEqualTo(dataset.getCaseCount());
        assertThat(report.getOverallScore()).isEqualTo(1.0);

        runner.release(task.getId());
        var logChunk = runner.readLog(task.getId(), 0L, 16_384);
        assertThat(logChunk.content()).contains("opencode tool=skill status=completed");

        runner.cancel(task.getId());
        assertThat(runner.readLog(task.getId(), 0L, 16_384).content()).isEqualTo(logChunk.content());
    }

    @Override
    @Test
    void inFlightCancelTransitionsRunningTaskToCancelledFlushesLogsAndSuppressesReport() throws InterruptedException {
        EvalRunner runner = createSlowRunnerForCancellation();
        EvalDataset dataset = prepareFrozenDataset(102L);
        EvalTask task = prepareRunningTask(202L, dataset.getId());

        EvalRunnerHandle handle = runner.submit(task, dataset);
        Thread.sleep(600L);
        runner.cancel(task.getId());

        EvalTaskStatus terminal = awaitRunnerTerminalStatus(runner, task.getId(), 15_000L);
        assertThat(terminal).isEqualTo(EvalTaskStatus.CANCELLED);
        assertThat(runner.readReport(task.getId())).isEmpty();
        assertThat(isContainerPresent(handle.executionId())).isFalse();

        runner.release(task.getId());
        var cancelLog = runner.readLog(task.getId(), 0L, 8_192);
        assertThat(cancelLog.content()).isNotBlank();
        assertThat(cancelLog.eof()).isTrue();
    }

    // ---------------------------------------------------------------- helpers

    private EvalProperties buildRecordedProperties() {
        EvalProperties props = new EvalProperties();
        props.getLlm().setMode("recorded");
        props.getLlm().setModel("deepseek/deepseek-v4.1-flash-1214");
        props.getDocker().setImage(IMAGE_NAME);
        props.getDocker().setPidsLimit(64);
        props.getDocker().setMemoryLimit("512m");
        props.getDocker().setCpuLimit("1.0");
        props.getDocker().setStageRootDir(tempStageRoot.toString());
        return props;
    }

    private DockerOpenCodeEvalRunner buildDockerRunner(EvalProperties props) {
        EvalAgentLlmGateway gateway = new EvalAgentLlmGateway(props.getLlm(), objectMapper);
        return buildDockerRunner(props, gateway);
    }

    private DockerOpenCodeEvalRunner buildDockerRunner(EvalProperties props, EvalAgentLlmGateway gateway) {
        SkillStageExtractor extractor = new SkillStageExtractor(
                skillFileRepo,
                storage,
                objectMapper,
                tempStageRoot,
                props.getDocker().getMaxSkillPackageBytes(),
                props.getDocker().getMaxSkillFileCount(),
                props.getMaxDatasetBytes()
        );
        DockerOpenCodeEvalRunner runner = new DockerOpenCodeEvalRunner(
                skillRepository,
                extractor,
                gateway,
                storage,
                validator,
                evaluator,
                objectMapper,
                Clock.systemUTC(),
                props
        );
        createdRunners.add(runner);
        return runner;
    }

    private static String resolveOptionalLiveApiKey() {
        String env = System.getenv("SKILLHUB_EVAL_LIVE_API_KEY");
        return (env == null || env.isBlank()) ? null : env.trim();
    }

    private static boolean checkDockerImagePresent(String image) {
        try {
            Process proc = new ProcessBuilder("docker", "image", "inspect", image)
                    .redirectErrorStream(true)
                    .start();
            proc.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
            return proc.waitFor(10, TimeUnit.SECONDS) && proc.exitValue() == 0;
        } catch (IOException | InterruptedException exception) {
            return false;
        }
    }

    private static boolean isContainerPresent(String containerId) {
        try {
            Process proc = new ProcessBuilder("docker", "inspect", containerId)
                    .redirectErrorStream(true)
                    .start();
            proc.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
            return proc.waitFor(10, TimeUnit.SECONDS) && proc.exitValue() == 0;
        } catch (IOException | InterruptedException exception) {
            return false;
        }
    }

    private static void setEntityId(Object entity, Long id) {
        try {
            Field f = entity.getClass().getDeclaredField("id");
            f.setAccessible(true);
            f.set(entity, id);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static final class InMemorySkillFileRepo implements SkillFileRepository {
        private final Map<Long, List<SkillFile>> filesByVersion = new ConcurrentHashMap<>();

        void setFiles(Long versionId, List<SkillFile> files) {
            filesByVersion.put(versionId, new ArrayList<>(files));
        }

        @Override
        public List<SkillFile> findByVersionId(Long versionId) {
            return filesByVersion.getOrDefault(versionId, List.of());
        }

        @Override
        public Optional<SkillFile> findByVersionIdAndFilePath(Long versionId, String filePath) {
            return findByVersionId(versionId).stream()
                    .filter(f -> f.getFilePath().equals(filePath))
                    .findFirst();
        }

        @Override
        public List<SkillFile> findByVersionIdIn(List<Long> versionIds) {
            return List.of();
        }

        @Override
        public SkillFile save(SkillFile file) {
            return file;
        }

        @Override
        public <S extends SkillFile> List<S> saveAll(Iterable<S> files) {
            return List.of();
        }

        @Override
        public void deleteByVersionId(Long versionId) {
            filesByVersion.remove(versionId);
        }

        @Override
        public boolean existsByStorageKeyAndVersionIdNotIn(String storageKey, List<Long> versionIds) {
            return false;
        }
    }

    private static final class InMemoryStorage implements ObjectStorageService {
        private final Map<String, byte[]> store = new ConcurrentHashMap<>();

        void putText(String key, String text) {
            store.put(key, text.getBytes(StandardCharsets.UTF_8));
        }

        String readText(String key) {
            byte[] data = store.get(key);
            return data == null ? "" : new String(data, StandardCharsets.UTF_8);
        }

        @Override
        public void putObject(String key, InputStream data, long size, String contentType) {
            try {
                store.put(key, data.readAllBytes());
            } catch (IOException exception) {
                throw new IllegalStateException(exception);
            }
        }

        @Override
        public InputStream getObject(String key) {
            byte[] data = store.get(key);
            if (data == null) {
                throw new IllegalStateException("Missing object: " + key);
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public void deleteObject(String key) {
            store.remove(key);
        }

        @Override
        public void deleteObjects(List<String> keys) {
            keys.forEach(store::remove);
        }

        @Override
        public boolean exists(String key) {
            return store.containsKey(key);
        }

        @Override
        public ObjectMetadata getMetadata(String key) {
            byte[] bytes = store.getOrDefault(key, new byte[0]);
            return new ObjectMetadata(bytes.length, "text/plain", Instant.now());
        }

        @Override
        public String generatePresignedUrl(String key, Duration expiration, String downloadFilename) {
            return key;
        }
    }
}
