package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.DatasetSource;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillFileRepository;
import com.iflytek.skillhub.service.eval.SkillStageExtractor.StagedTaskInput;
import com.iflytek.skillhub.storage.ObjectMetadata;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SkillStageExtractorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rejectsPathTraversalInvalidSlugsMissingSkillMdAndOversizedPackages(@TempDir Path tempDir) {
        assertThatThrownBy(() -> SkillStageExtractor.validateSafeSlug("../escape"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> SkillStageExtractor.validateSafeSlug("a/b"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> SkillStageExtractor.sanitizeRelativeFilePath("../etc/passwd"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> SkillStageExtractor.sanitizeRelativeFilePath("scripts/../../secret"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> SkillStageExtractor.sanitizeRelativeFilePath("/abs/file.py"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> SkillStageExtractor.sanitizeRelativeFilePath("C:evil.txt"))
                .isInstanceOf(DomainBadRequestException.class);

        InMemoryFileRepo fileRepo = new InMemoryFileRepo();
        InMemoryStorage storage = new InMemoryStorage();
        storage.putText("ds/1/snapshot.json", "{\"schemaVersion\":\"v1\",\"cases\":[]}");

        EvalDataset dataset = frozenDataset(1L, "ds/1/snapshot.json");
        EvalTask task = sampleTask(10L, 20L, dataset.getId());

        SkillStageExtractor extractor = new SkillStageExtractor(
                fileRepo, storage, objectMapper, tempDir.resolve("stage"), 128, 10, 4096);

        // Missing SKILL.md
        storage.putText("k/readme", "hello");
        fileRepo.setFiles(20L, List.of(new SkillFile(20L, "README.md", 5L, "text/markdown", null, "k/readme")));
        assertThatThrownBy(() -> extractor.stageTaskInput(task, "demo-skill", dataset, "m", 30, 30))
                .isInstanceOf(DomainBadRequestException.class);

        // Oversized package > 128 bytes
        storage.putText("k/big-skill", "A".repeat(256));
        fileRepo.setFiles(20L, List.of(new SkillFile(20L, "SKILL.md", 256L, "text/markdown", null, "k/big-skill")));
        assertThatThrownBy(() -> extractor.stageTaskInput(task, "demo-skill", dataset, "m", 30, 30))
                .isInstanceOf(DomainBadRequestException.class);

        // Excess file count reports dedicated error.eval.runner.tooManySkillFiles with maxSkillFileCount (2)
        SkillStageExtractor countCappedExtractor = new SkillStageExtractor(
                fileRepo, storage, objectMapper, tempDir.resolve("stage-count"), 65_536, 2, 4096);
        storage.putText("k/s1", "# Skill");
        fileRepo.setFiles(20L, List.of(
                new SkillFile(20L, "SKILL.md", 7L, "text/markdown", null, "k/s1"),
                new SkillFile(20L, "a.txt", 7L, "text/plain", null, "k/s1"),
                new SkillFile(20L, "b.txt", 7L, "text/plain", null, "k/s1")
        ));
        assertThatThrownBy(() -> countCappedExtractor.stageTaskInput(task, "demo-skill", dataset, "m", 30, 30))
                .isInstanceOf(DomainBadRequestException.class)
                .satisfies(ex -> {
                    DomainBadRequestException dbe = (DomainBadRequestException) ex;
                    assertThat(dbe.messageCode()).isEqualTo("error.eval.runner.tooManySkillFiles");
                    assertThat(dbe.messageArgs()).containsExactly(2);
                });
    }

    @Test
    void rejectsPrePlantedSymlinkOrNonDirectoryStageRoot(@TempDir Path tempDir) throws IOException {
        InMemoryFileRepo fileRepo = new InMemoryFileRepo();
        InMemoryStorage storage = new InMemoryStorage();
        storage.putText("ds/3/snapshot.json", "{\"schemaVersion\":\"v1\",\"cases\":[]}");
        storage.putText("k/skill", "---\nname: demo-skill\n---\nInstructions");
        fileRepo.setFiles(22L, List.of(
                new SkillFile(22L, "SKILL.md", 38L, "text/markdown", null, "k/skill")
        ));
        EvalDataset dataset = frozenDataset(3L, "ds/3/snapshot.json");
        EvalTask task = sampleTask(12L, 22L, dataset.getId());

        // 1. Pre-planted regular file at stageRoot must fail with SecurityException
        Path fileRoot = Files.writeString(tempDir.resolve("fake-file-root"), "blocker");
        SkillStageExtractor fileRootExtractor = new SkillStageExtractor(
                fileRepo, storage, objectMapper, fileRoot, 65_536, 16, 65_536);
        assertThatThrownBy(() -> fileRootExtractor.stageTaskInput(task, "demo-skill", dataset, "m", 30, 30))
                .isInstanceOf(SecurityException.class);

        // 2. Pre-planted symbolic link at stageRoot must fail with SecurityException without touching target
        Path targetVictimDir = Files.createDirectory(tempDir.resolve("victim-target"));
        Path symlinkRoot = tempDir.resolve("symlink-stage-root");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(symlinkRoot, targetVictimDir);
            symlinkCreated = true;
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException ignored) {
            // Unprivileged Windows hosts without Developer Mode disallow creating symlinks in user tests.
        }
        if (symlinkCreated) {
            SkillStageExtractor symlinkExtractor = new SkillStageExtractor(
                    fileRepo, storage, objectMapper, symlinkRoot, 65_536, 16, 65_536);
            assertThatThrownBy(() -> symlinkExtractor.stageTaskInput(task, "demo-skill", dataset, "m", 30, 30))
                    .isInstanceOf(SecurityException.class);
            try (var victimFiles = Files.list(targetVictimDir)) {
                assertThat(victimFiles.toList()).isEmpty();
            }
        }

        // 3. Linux /proc/self/status fsuid parser extracts column 4 (fsuid) rather than real/root symlink UID
        assertThat(SkillStageExtractor.parseProcessFsUidFromProcStatus(List.of(
                "Name:\tjava",
                "Uid:\t0\t10001\t10001\t65534",
                "Gid:\t10001\t10001\t10001\t10001"
        ))).isEqualTo(65534);
        assertThat(SkillStageExtractor.parseProcessFsUidFromProcStatus(List.of(
                "Uid:\t100\t100\t100\t100"
        ))).isEqualTo(100);
        assertThat(SkillStageExtractor.parseProcessFsUidFromProcStatus(List.of("Name:\tjava"))).isNull();
    }

    @Test
    void sweepsAgedOrphanStageDirectoriesWhilePreservingActiveAndRecentDirs(@TempDir Path tempDir) throws IOException {
        InMemoryFileRepo fileRepo = new InMemoryFileRepo();
        InMemoryStorage storage = new InMemoryStorage();
        Path stageRoot = tempDir.resolve("sweep-stage");
        SkillStageExtractor extractor = new SkillStageExtractor(
                fileRepo, storage, objectMapper, stageRoot, 65_536, 16, 65_536);

        // Non-existent stageRoot returns 0 without creating the directory
        assertThat(extractor.sweepOrphanStageDirectories(Instant.now(), id -> false)).isZero();
        assertThat(stageRoot).doesNotExist();

        Files.createDirectories(stageRoot);
        Instant now = Instant.now();
        Instant tenMinAgo = now.minus(Duration.ofMinutes(10));

        Path agedOrphan = Files.createDirectory(stageRoot.resolve("task-101-deadbeef"));
        Files.writeString(agedOrphan.resolve("marker.txt"), "stale");
        Files.setLastModifiedTime(agedOrphan, java.nio.file.attribute.FileTime.from(tenMinAgo));

        Path agedButActive = Files.createDirectory(stageRoot.resolve("task-102-cafebabe"));
        Files.setLastModifiedTime(agedButActive, java.nio.file.attribute.FileTime.from(tenMinAgo));

        Path recentInactive = Files.createDirectory(stageRoot.resolve("task-103-12345678"));
        Files.setLastModifiedTime(recentInactive, java.nio.file.attribute.FileTime.from(now));

        int removed = extractor.sweepOrphanStageDirectories(
                now.minus(Duration.ofMinutes(2)),
                taskId -> taskId == 102L
        );
        assertThat(removed).isEqualTo(1);
        assertThat(agedOrphan).doesNotExist();
        assertThat(agedButActive).exists();
        assertThat(recentInactive).exists();

        assertThat(DockerOpenCodeEvalRunner.isManagedDockerIdentifier("6f5b27b1d70c")).isTrue();
        assertThat(DockerOpenCodeEvalRunner.isManagedDockerIdentifier("skillhub-eval-42-a1b2c3d4")).isTrue();
        assertThat(DockerOpenCodeEvalRunner.isManagedDockerIdentifier("recorded-exec-42")).isFalse();
        assertThat(DockerOpenCodeEvalRunner.isManagedDockerIdentifier("--privileged")).isFalse();
        assertThat(DockerOpenCodeEvalRunner.extractManagedTaskIdFromLabels(
                "desktop.docker.io/ports.scheme=v2,skillhub.eval.managed=true,skillhub.eval.taskId=999999"))
                .isEqualTo(999_999L);
    }

    @Test
    void stagesSkillAndSnapshotCleanlyAndRefusesCleanupOutsideStageRoot(@TempDir Path tempDir) throws IOException {
        InMemoryFileRepo fileRepo = new InMemoryFileRepo();
        InMemoryStorage storage = new InMemoryStorage();
        storage.putText("ds/2/snapshot.json", "{\"schemaVersion\":\"v1\",\"cases\":[]}");
        storage.putText("k/skill", "---\nname: demo-skill\n---\nInstructions");
        storage.putText("k/helper", "print('ok')");

        fileRepo.setFiles(21L, List.of(
                new SkillFile(21L, "skill.md", 38L, "text/markdown", null, "k/skill"),
                new SkillFile(21L, "scripts/run.py", 11L, "text/x-python", null, "k/helper")
        ));

        Path stageRoot = tempDir.resolve("stage-root");
        Path outsideDir = Files.createDirectory(tempDir.resolve("do-not-touch"));
        Path outsideFile = Files.writeString(outsideDir.resolve("keep.txt"), "safe");

        SkillStageExtractor extractor = new SkillStageExtractor(
                fileRepo, storage, objectMapper, stageRoot, 65_536, 16, 65_536);

        EvalDataset dataset = frozenDataset(2L, "ds/2/snapshot.json");
        EvalTask task = sampleTask(11L, 21L, dataset.getId());

        StagedTaskInput staged = extractor.stageTaskInput(task, "demo-skill", dataset, "m1", 30, 30);
        assertThat(staged.inputMountDir().resolve("skill/demo-skill/SKILL.md")).isRegularFile();
        assertThat(staged.inputMountDir().resolve("skill/demo-skill/scripts/run.py")).isRegularFile();
        assertThat(staged.inputMountDir().resolve("dataset/snapshot.json")).isRegularFile();
        assertThat(staged.inputMountDir().resolve("task.json")).isRegularFile();

        // Attempting to clean up a directory outside stageRoot must be ignored
        extractor.cleanupStageDirectory(outsideDir);
        assertThat(outsideFile).exists();

        // Cleaning up the staged directory removes it completely
        extractor.cleanupStageDirectory(staged.taskStageRoot());
        assertThat(staged.taskStageRoot()).doesNotExist();
    }

    private static EvalDataset frozenDataset(Long id, String uri) {
        Instant now = Instant.parse("2026-12-27T12:00:00Z");
        EvalDataset ds = EvalDataset.createDraft(1L, 10L, "ds", DatasetSource.USER_PROVIDED, "v1", "u", now);
        setId(ds, id);
        ds.markValidated(1, now);
        ds.freeze(uri, now);
        return ds;
    }

    private static EvalTask sampleTask(Long taskId, Long versionId, Long datasetId) {
        Instant now = Instant.parse("2026-12-27T12:00:00Z");
        EvalTask task = EvalTask.create(1L, 10L, versionId, "1.0.0", datasetId, "opencode", 60, "u", now);
        setId(task, taskId);
        return task;
    }

    private static void setId(Object entity, Long id) {
        try {
            Field f = entity.getClass().getDeclaredField("id");
            f.setAccessible(true);
            f.set(entity, id);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static final class InMemoryFileRepo implements SkillFileRepository {
        private final Map<Long, List<SkillFile>> byVersion = new ConcurrentHashMap<>();

        void setFiles(Long versionId, List<SkillFile> files) {
            byVersion.put(versionId, new ArrayList<>(files));
        }

        @Override
        public List<SkillFile> findByVersionId(Long versionId) {
            return byVersion.getOrDefault(versionId, List.of());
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
            byVersion.remove(versionId);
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
