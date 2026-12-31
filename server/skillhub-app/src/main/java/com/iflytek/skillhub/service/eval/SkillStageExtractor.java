package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillFileRepository;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Safely materializes a pinned Skill version's files, frozen dataset snapshot, and task metadata
 * into an isolated host staging directory for read-only (`:ro`) container mounting.
 *
 * <p>Enforces canonical path confinement (`toRealPath` + {@link LinkOption#NOFOLLOW_LINKS}),
 * rejects path traversal segments and symbolic links, caps total extracted file count and bytes,
 * normalizes POSIX read/traverse permissions for non-root container UID {@code 10001} even under
 * restrictive host {@code umask 077}, and deletes staged directories without following symlinks.
 */
public class SkillStageExtractor {

    private static final Logger log = LoggerFactory.getLogger(SkillStageExtractor.class);
    private static final boolean SUPPORTS_POSIX =
            FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    private static final boolean SUPPORTS_UNIX_VIEW =
            FileSystems.getDefault().supportedFileAttributeViews().contains("unix");
    private static final Integer CURRENT_UNIX_UID = resolveCurrentProcessUnixUid();
    private static final Pattern TASK_STAGE_DIR_PATTERN =
            Pattern.compile("^task-([1-9][0-9]*)-[0-9a-fA-F]{8}$");

    private static final Set<PosixFilePermission> DIR_PERMS = EnumSet.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE
    );
    private static final Set<PosixFilePermission> FILE_PERMS = EnumSet.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.OTHERS_READ
    );
    private static final Set<PosixFilePermission> EXEC_FILE_PERMS = DIR_PERMS;

    private final SkillFileRepository skillFileRepository;
    private final ObjectStorageService objectStorageService;
    private final ObjectMapper objectMapper;
    private final Path stageRoot;
    private final int maxSkillPackageBytes;
    private final int maxSkillFileCount;
    private final int maxDatasetBytes;

    public SkillStageExtractor(SkillFileRepository skillFileRepository,
                               ObjectStorageService objectStorageService,
                               ObjectMapper objectMapper,
                               Path stageRoot,
                               int maxSkillPackageBytes,
                               int maxSkillFileCount,
                               int maxDatasetBytes) {
        this.skillFileRepository = skillFileRepository;
        this.objectStorageService = objectStorageService;
        this.objectMapper = objectMapper;
        this.stageRoot = stageRoot.toAbsolutePath().normalize();
        this.maxSkillPackageBytes = maxSkillPackageBytes > 0 ? maxSkillPackageBytes : 16 * 1024 * 1024;
        this.maxSkillFileCount = maxSkillFileCount > 0 ? maxSkillFileCount : 256;
        this.maxDatasetBytes = maxDatasetBytes > 0 ? maxDatasetBytes : 4 * 1024 * 1024;
    }

    public record StagedTaskInput(Path taskStageRoot, Path inputMountDir) {
    }

    public StagedTaskInput stageTaskInput(EvalTask task,
                                          String skillSlug,
                                          EvalDataset frozenDataset,
                                          String modelId,
                                          int perCaseTimeoutSeconds,
                                          int llmTimeoutSeconds) {
        validateSafeSlug(skillSlug);
        List<SkillFile> skillFiles = skillFileRepository.findByVersionId(task.getSkillVersionId());
        if (skillFiles.isEmpty()) {
            throw new DomainBadRequestException("error.eval.dataset.skillMdMissing", task.getSkillVersion());
        }
        if (skillFiles.size() > maxSkillFileCount) {
            throw new DomainBadRequestException("error.eval.runner.tooManySkillFiles", maxSkillFileCount);
        }

        Path taskStageDir = null;
        try {
            Path realRoot = ensureTrustedStageRoot();

            String dirName = "task-" + task.getId() + "-" + UUID.randomUUID().toString().substring(0, 8);
            taskStageDir = Files.createDirectory(realRoot.resolve(dirName));
            applyPosixPermissions(taskStageDir, DIR_PERMS);

            Path inputDir = Files.createDirectory(taskStageDir.resolve("input"));
            applyPosixPermissions(inputDir, DIR_PERMS);

            Path datasetDir = Files.createDirectory(inputDir.resolve("dataset"));
            applyPosixPermissions(datasetDir, DIR_PERMS);

            Path skillParentDir = Files.createDirectory(inputDir.resolve("skill"));
            applyPosixPermissions(skillParentDir, DIR_PERMS);

            Path skillDir = Files.createDirectory(skillParentDir.resolve(skillSlug));
            applyPosixPermissions(skillDir, DIR_PERMS);
            Path realSkillDir = skillDir.toRealPath(LinkOption.NOFOLLOW_LINKS);

            long totalSkillBytes = 0L;
            boolean hasSkillMarkdown = false;

            for (SkillFile file : skillFiles) {
                Path safeRelPath = sanitizeRelativeFilePath(file.getFilePath());
                if (safeRelPath.getNameCount() == 1
                        && "skill.md".equals(safeRelPath.getFileName().toString().toLowerCase(Locale.ROOT))) {
                    safeRelPath = Paths.get("SKILL.md");
                    hasSkillMarkdown = true;
                } else if ("skill.md".equals(safeRelPath.toString().toLowerCase(Locale.ROOT))) {
                    hasSkillMarkdown = true;
                }

                Path targetFile = ensureSafeFileDestination(realSkillDir, safeRelPath);
                long remainingBudget = maxSkillPackageBytes - totalSkillBytes;
                long copied = copyBoundedFromStorage(file.getStorageKey(), targetFile, remainingBudget);
                totalSkillBytes += copied;

                boolean executableScript = isExecutableScriptPath(safeRelPath);
                applyPosixPermissions(targetFile, executableScript ? EXEC_FILE_PERMS : FILE_PERMS);
            }

            if (!hasSkillMarkdown) {
                throw new DomainBadRequestException("error.eval.dataset.skillMdMissing", task.getSkillVersion());
            }

            Path snapshotTarget = datasetDir.resolve("snapshot.json");
            copyBoundedFromStorage(frozenDataset.getSnapshotUri(), snapshotTarget, maxDatasetBytes);
            applyPosixPermissions(snapshotTarget, FILE_PERMS);

            Path taskJsonTarget = inputDir.resolve("task.json");
            byte[] taskMetaBytes = objectMapper.writeValueAsBytes(Map.of(
                    "taskId", task.getId(),
                    "skillSlug", skillSlug,
                    "skillVersion", task.getSkillVersion(),
                    "model", modelId == null || modelId.isBlank() ? "deepseek/deepseek-v4.1-flash-1214" : modelId,
                    "perCaseTimeoutSeconds", Math.max(5, perCaseTimeoutSeconds),
                    "llmTimeoutSeconds", Math.max(10, llmTimeoutSeconds)
            ));
            Files.write(taskJsonTarget, taskMetaBytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            applyPosixPermissions(taskJsonTarget, FILE_PERMS);

            return new StagedTaskInput(taskStageDir, inputDir);
        } catch (RuntimeException exception) {
            cleanupStageDirectory(taskStageDir);
            throw exception;
        } catch (IOException exception) {
            cleanupStageDirectory(taskStageDir);
            throw new IllegalStateException("Failed to stage evaluation input for task " + task.getId(), exception);
        }
    }

    public void cleanupStageDirectory(Path candidateDir) {
        if (candidateDir == null) {
            return;
        }
        try {
            if (Files.isSymbolicLink(stageRoot) || !Files.exists(stageRoot, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            Path parent = stageRoot.getParent();
            if (parent == null || !Files.exists(parent)) {
                return;
            }
            Path canonicalRoot = parent.toRealPath().resolve(stageRoot.getFileName());
            if (Files.isSymbolicLink(canonicalRoot) || !Files.isDirectory(canonicalRoot, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            Path candidateParent = candidateDir.toAbsolutePath().normalize().getParent();
            if (candidateParent == null || !Files.exists(candidateParent, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            Path normalized = candidateParent.toRealPath().resolve(candidateDir.getFileName());
            if (!normalized.startsWith(canonicalRoot)
                    || normalized.equals(canonicalRoot)
                    || Files.isSymbolicLink(normalized)) {
                log.warn("Refusing to clean up path outside eval stage root: {}", candidateDir);
                return;
            }
            if (!Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            Files.walkFileTree(normalized, EnumSet.noneOf(java.nio.file.FileVisitOption.class), 32,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                            Files.deleteIfExists(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                            Files.deleteIfExists(dir);
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException | RuntimeException exception) {
            log.warn("Failed to clean up staged eval directory {}: {}",
                    candidateDir, exception.getClass().getSimpleName());
        }
    }

    /**
     * Sweeps orphaned {@code task-<taskId>-<nonce>} staging directories older than
     * {@code modifiedBeforeCutoff} whose corresponding task is no longer active, and unlinks any
     * unexpected symbolic links directly under {@link #stageRoot} without traversing them.
     */
    public int sweepOrphanStageDirectories(Instant modifiedBeforeCutoff,
                                           Predicate<Long> isTaskActivePredicate) {
        try {
            if (Files.isSymbolicLink(stageRoot) || !Files.exists(stageRoot, LinkOption.NOFOLLOW_LINKS)) {
                return 0;
            }
            Path canonicalRoot = ensureTrustedStageRoot();
            int removed = 0;
            List<Path> children;
            try (var stream = Files.list(canonicalRoot)) {
                children = stream.toList();
            }
            for (Path child : children) {
                try {
                    // Dedicated staging root must never contain top-level symlinks; unlink any unexpected
                    // link entry directly without traversing into its target.
                    if (Files.isSymbolicLink(child)) {
                        if (Files.deleteIfExists(child)) {
                            removed++;
                        }
                        continue;
                    }
                    if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    String name = child.getFileName().toString();
                    Matcher matcher = TASK_STAGE_DIR_PATTERN.matcher(name);
                    if (!matcher.matches()) {
                        continue;
                    }
                    Long taskId;
                    try {
                        taskId = Long.valueOf(matcher.group(1));
                    } catch (NumberFormatException ignored) {
                        continue;
                    }
                    BasicFileAttributes attrs = Files.readAttributes(
                            child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!attrs.lastModifiedTime().toInstant().isBefore(modifiedBeforeCutoff)) {
                        continue;
                    }
                    if (isTaskActivePredicate != null && isTaskActivePredicate.test(taskId)) {
                        continue;
                    }
                    cleanupStageDirectory(child);
                    if (!Files.exists(child, LinkOption.NOFOLLOW_LINKS)) {
                        removed++;
                    }
                } catch (IOException | RuntimeException childException) {
                    log.debug("Skipped stage entry {} during orphan sweep: {}",
                            child, childException.getClass().getSimpleName());
                }
            }
            return removed;
        } catch (IOException | SecurityException exception) {
            log.warn("Skipped orphan eval stage sweep under {}: {}",
                    stageRoot, exception.getClass().getSimpleName());
            return 0;
        }
    }

    static void validateSafeSlug(String slug) {
        if (slug == null || slug.isBlank()
                || slug.contains("/") || slug.contains("\\")
                || slug.contains("..") || slug.indexOf('\0') >= 0
                || ".".equals(slug.trim())) {
            throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", String.valueOf(slug));
        }
    }

    static Path sanitizeRelativeFilePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank() || rawPath.indexOf('\0') >= 0) {
            throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", String.valueOf(rawPath));
        }
        String unified = rawPath.trim().replace('\\', '/');
        if (unified.startsWith("/") || unified.endsWith("/")) {
            throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", rawPath);
        }
        String[] segments = unified.split("/");
        Path rel = null;
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg) || seg.contains(":")) {
                throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", rawPath);
            }
            rel = (rel == null) ? Paths.get(seg) : rel.resolve(seg);
        }
        if (rel == null) {
            throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", rawPath);
        }
        return rel;
    }

    private static Path ensureSafeFileDestination(Path realSkillDir, Path safeRelPath) throws IOException {
        Path current = realSkillDir;
        for (int i = 0; i < safeRelPath.getNameCount() - 1; i++) {
            current = current.resolve(safeRelPath.getName(i));
            if (Files.isSymbolicLink(current)) {
                throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", safeRelPath.toString());
            }
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(current);
                applyPosixPermissions(current, DIR_PERMS);
            } else if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", safeRelPath.toString());
            }
        }
        Path realParent = current.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!realParent.startsWith(realSkillDir)) {
            throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", safeRelPath.toString());
        }
        Path target = realParent.resolve(safeRelPath.getFileName());
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new DomainBadRequestException("error.eval.runner.invalidSkillPath", safeRelPath.toString());
        }
        return target;
    }

    private long copyBoundedFromStorage(String storageKey, Path destination, long maxAllowedBytes) throws IOException {
        if (maxAllowedBytes < 0) {
            throw new DomainBadRequestException("error.eval.runner.skillPackageTooLarge", maxSkillPackageBytes);
        }
        long total = 0L;
        byte[] buffer = new byte[8_192];
        try (InputStream in = objectStorageService.getObject(storageKey);
             OutputStream out = Files.newOutputStream(destination,
                     StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > maxAllowedBytes) {
                    throw new DomainBadRequestException(
                            "error.eval.runner.skillPackageTooLarge", maxSkillPackageBytes);
                }
                out.write(buffer, 0, read);
            }
        }
        return total;
    }

    /**
     * Ensures {@link #stageRoot} is a genuine directory owned by the current OS user and never a
     * pre-planted symbolic link in a shared temporary directory (such as {@code /tmp}).
     */
    Path ensureTrustedStageRoot() throws IOException {
        if (Files.isSymbolicLink(stageRoot)) {
            throw new SecurityException("Refusing to use symbolic link as eval stage root: " + stageRoot);
        }
        Path parent = stageRoot.getParent();
        if (parent == null) {
            throw new SecurityException("Eval stage root must have a parent directory: " + stageRoot);
        }
        Files.createDirectories(parent);
        Path realParent = parent.toRealPath();
        Path canonicalRoot = realParent.resolve(stageRoot.getFileName());

        if (Files.isSymbolicLink(canonicalRoot)) {
            throw new SecurityException("Refusing to use symbolic link as eval stage root: " + canonicalRoot);
        }
        if (!Files.exists(canonicalRoot, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectory(canonicalRoot);
            } catch (FileAlreadyExistsException ignored) {
                // Concurrent worker created it first; fall through to strict verification below.
            }
        }
        if (Files.isSymbolicLink(canonicalRoot) || !Files.isDirectory(canonicalRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("Eval stage root is not a regular directory: " + canonicalRoot);
        }
        if (SUPPORTS_POSIX) {
            verifyTrustedDirectoryOwner(canonicalRoot);
        }
        Path resolvedFollow = canonicalRoot.toRealPath();
        Path resolvedNoFollow = canonicalRoot.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!resolvedFollow.equals(resolvedNoFollow)) {
            throw new SecurityException("Eval stage root failed symlink canonicalization check: " + canonicalRoot);
        }
        applyPosixPermissions(resolvedNoFollow, DIR_PERMS);
        return resolvedNoFollow;
    }

    private static void verifyTrustedDirectoryOwner(Path canonicalRoot) throws IOException {
        if (SUPPORTS_UNIX_VIEW && CURRENT_UNIX_UID != null) {
            Object rawUid = Files.getAttribute(canonicalRoot, "unix:uid", LinkOption.NOFOLLOW_LINKS);
            if (rawUid instanceof Number dirUid && dirUid.intValue() != CURRENT_UNIX_UID) {
                throw new SecurityException("Eval stage root UID " + dirUid.intValue()
                        + " does not match process UID " + CURRENT_UNIX_UID + ": " + canonicalRoot);
            }
            return;
        }
        String currentUser = System.getProperty("user.name");
        UserPrincipal dirOwner = Files.getOwner(canonicalRoot, LinkOption.NOFOLLOW_LINKS);
        if (currentUser != null && !currentUser.isBlank() && !"?".equals(currentUser)
                && dirOwner != null && !currentUser.equals(dirOwner.getName())) {
            throw new SecurityException("Eval stage root is owned by untrusted user '"
                    + dirOwner.getName() + "': " + canonicalRoot);
        }
    }

    /**
     * Resolves the kernel filesystem UID ({@code fsuid}) that owns newly created directories on
     * Linux. Prefers column 4 of {@code /proc/self/status} ({@code Uid: real effective saved fs}),
     * falling back to {@code stat()} on {@code /proc/self.toRealPath()} (never {@code lstat()} on
     * the {@code /proc/self} procfs symlink itself, whose link inode is owned by {@code root}).
     */
    private static Integer resolveCurrentProcessUnixUid() {
        if (!SUPPORTS_UNIX_VIEW) {
            return null;
        }
        Path procStatus = Paths.get("/proc/self/status");
        if (Files.isReadable(procStatus)) {
            try {
                Integer parsedFsUid = parseProcessFsUidFromProcStatus(Files.readAllLines(procStatus));
                if (parsedFsUid != null) {
                    return parsedFsUid;
                }
            } catch (IOException ignored) {
                // fall through to /proc/self target stat
            }
        }
        Path procSelf = Paths.get("/proc/self");
        if (!Files.exists(procSelf)) {
            return null;
        }
        try {
            Object uid = Files.getAttribute(procSelf.toRealPath(), "unix:uid");
            return (uid instanceof Number num) ? num.intValue() : null;
        } catch (IOException | UnsupportedOperationException ignored) {
            return null;
        }
    }

    static Integer parseProcessFsUidFromProcStatus(List<String> lines) {
        if (lines == null) {
            return null;
        }
        for (String line : lines) {
            if (line != null && line.startsWith("Uid:")) {
                String[] parts = line.substring(4).trim().split("\\s+");
                int targetIndex = parts.length >= 4 ? 3 : (parts.length >= 2 ? 1 : 0);
                if (parts.length > targetIndex && !parts[targetIndex].isEmpty()) {
                    try {
                        return Integer.valueOf(parts[targetIndex]);
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private static boolean isExecutableScriptPath(Path relPath) {
        String lower = relPath.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        return lower.startsWith("scripts/") || lower.endsWith(".sh") || lower.endsWith(".py");
    }

    private static void applyPosixPermissions(Path path, Set<PosixFilePermission> perms) {
        if (!SUPPORTS_POSIX || path == null) {
            return;
        }
        if (Files.isSymbolicLink(path)) {
            throw new SecurityException("Refusing to modify permissions on symbolic link: " + path);
        }
        try {
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems (e.g. Windows NTFS) mount world-readable in Docker Desktop automatically.
        }
    }
}
