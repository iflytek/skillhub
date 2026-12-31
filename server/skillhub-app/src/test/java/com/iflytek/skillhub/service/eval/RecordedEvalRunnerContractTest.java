package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.DatasetSource;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalLogChunk;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator;
import com.iflytek.skillhub.storage.ObjectMetadata;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RecordedEvalRunnerContractTest extends AbstractEvalRunnerContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EvalDatasetValidator validator = new EvalDatasetValidator(objectMapper);
    private final EvalRuleEvaluator evaluator = new EvalRuleEvaluator(objectMapper);
    private final InMemoryStorage storage = new InMemoryStorage();
    private final List<RecordedEvalRunner> createdRunners = new ArrayList<>();

    @AfterEach
    void closeRunners() {
        createdRunners.forEach(RecordedEvalRunner::close);
        createdRunners.clear();
    }

    @Override
    protected EvalRunner createRunner() {
        RecordedEvalRunner runner = new RecordedEvalRunner(
                storage, validator, evaluator, objectMapper, Clock.systemUTC(), 1024 * 1024, 65_536);
        createdRunners.add(runner);
        return runner;
    }

    @Override
    protected EvalRunner createSlowRunnerForCancellation() {
        RecordedEvalRunner runner = new RecordedEvalRunner(
                storage, validator, evaluator, objectMapper, Clock.systemUTC(), 1024 * 1024, 65_536);
        runner.setSimulatedStepDelayMs(500L);
        createdRunners.add(runner);
        return runner;
    }

    @Test
    void evictsOldestTerminalStatesBeyondCapacityAndStreamsLogsLargerThan4MiBWithoutTruncation()
            throws InterruptedException {
        RecordedEvalRunner boundedRunner = new RecordedEvalRunner(
                storage, validator, evaluator, objectMapper, Clock.systemUTC(), 1024 * 1024, 65_536, 3);
        createdRunners.add(boundedRunner);

        EvalDataset dataset = prepareFrozenDataset(300L);
        for (long taskId = 301L; taskId <= 306L; taskId++) {
            EvalTask task = prepareRunningTask(taskId, dataset.getId());
            boundedRunner.submit(task, dataset);
            assertThat(awaitRunnerTerminalStatus(boundedRunner, taskId, 5_000L))
                    .isEqualTo(EvalTaskStatus.SUCCEEDED);
            if (taskId < 306L) {
                assertThat(boundedRunner.readReport(taskId)).isPresent();
            }
            Thread.sleep(10L);
        }
        assertThat(boundedRunner.retainedStateCount()).isLessThanOrEqualTo(3);
        // Unconsumed report on task 306 remains intact despite FIFO eviction of older consumed entries
        assertThat(boundedRunner.readReport(306L)).isPresent();

        // Verify streaming read of a 5 MiB stored log file (> 4 MiB dataset cap) without truncation or premature EOF
        int fiveMiB = 5 * 1024 * 1024;
        byte[] largeLog = "A".repeat(fiveMiB).getBytes(StandardCharsets.UTF_8);
        String bigLogKey = "eval/tasks/999/run.log";
        storage.putObject(bigLogKey, new ByteArrayInputStream(largeLog), largeLog.length, "text/plain");

        EvalLogChunk firstSlice = RecordedEvalRunner.readStoredLogSlice(
                storage, 999L, bigLogKey, 0L, 65_536, true);
        assertThat(firstSlice.nextOffset()).isEqualTo(65_536L);
        assertThat(firstSlice.eof()).isFalse();

        EvalLogChunk tailSlice = RecordedEvalRunner.readStoredLogSlice(
                storage, 999L, bigLogKey, fiveMiB - 100L, 65_536, true);
        assertThat(tailSlice.content()).hasSize(100);
        assertThat(tailSlice.nextOffset()).isEqualTo(fiveMiB);
        assertThat(tailSlice.eof()).isTrue();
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
                      "input": "检查输出包含问候",
                      "rule": {"type": "CONTAINS", "expected": "你好世界"}
                    },
                    {
                      "caseId": "case-2",
                      "input": "Check JSON field",
                      "rule": {"type": "JSON_FIELD", "field": "data.ok", "expected": "true"}
                    }
                  ]
                }
                """;
        String uri = "eval/datasets/" + datasetId + "/snapshot.json";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        storage.putObject(uri, new ByteArrayInputStream(bytes), bytes.length, "application/json");

        EvalDataset dataset = EvalDataset.createDraft(
                1L, 10L, "contract-suite", DatasetSource.USER_PROVIDED, "v1", "tester", now);
        setEntityId(dataset, datasetId);
        dataset.markValidated(2, now.plusSeconds(1));
        dataset.freeze(uri, now.plusSeconds(2));
        return dataset;
    }

    @Override
    protected EvalTask prepareRunningTask(Long taskId, Long datasetId) {
        Instant now = Instant.parse("2026-12-27T12:01:00Z");
        EvalTask task = EvalTask.create(
                1L, 10L, 20L, "1.0.0", datasetId, RecordedEvalRunner.RUNTIME_TYPE, 60, "tester", now);
        setEntityId(task, taskId);
        task.markPreparing(now.plusSeconds(1));
        task.markQueued(now.plusSeconds(2));
        task.markRunning("recorded-" + taskId, now.plusSeconds(3));
        return task;
    }

    private static void setEntityId(Object entity, Long id) {
        try {
            Field idField = entity.getClass().getDeclaredField("id");
            idField.setAccessible(true);
            idField.set(entity, id);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static final class InMemoryStorage implements ObjectStorageService {
        private final Map<String, byte[]> store = new ConcurrentHashMap<>();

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
            byte[] bytes = store.get(key);
            if (bytes == null) {
                throw new IllegalArgumentException("Missing: " + key);
            }
            return new ByteArrayInputStream(bytes);
        }

        @Override public void deleteObject(String key) { store.remove(key); }
        @Override public void deleteObjects(List<String> keys) { keys.forEach(store::remove); }
        @Override public boolean exists(String key) { return store.containsKey(key); }
        @Override public ObjectMetadata getMetadata(String key) {
            byte[] b = store.get(key);
            return new ObjectMetadata(b == null ? 0L : b.length, "application/octet-stream", Instant.now());
        }
        @Override public String generatePresignedUrl(String key, Duration expiry, String downloadFilename) {
            return "http://localhost/" + key;
        }
    }
}
