package com.iflytek.skillhub.domain.authoring.service;

import com.iflytek.skillhub.domain.authoring.DraftRevision;
import com.iflytek.skillhub.domain.authoring.DraftRevisionFile;
import com.iflytek.skillhub.domain.authoring.DraftRevisionFileRepository;
import com.iflytek.skillhub.domain.authoring.DraftRevisionRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.skill.validation.SkillPackagePolicy;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only domain service for browsing historical draft revisions, reading snapshot
 * files, and computing structured file diffs between any two persisted revisions.
 */
@Service
public class DraftRevisionService {

    /** Cap per-file inline diff content so large files do not bloat diff responses. */
    public static final long MAX_INLINE_DIFF_BYTES = 512L * 1024;

    public enum FileChangeType {
        ADDED,
        MODIFIED,
        DELETED
    }

    public record RevisionFileContent(DraftRevisionFile file, byte[] content) {}

    public record FileDiffEntry(
            String filePath,
            FileChangeType changeType,
            String fromSha256,
            String toSha256,
            Long fromSize,
            Long toSize,
            String fromContent,
            String toContent,
            boolean binary,
            boolean truncated
    ) {}

    public record RevisionDiff(
            Long draftId,
            int fromRevision,
            int toRevision,
            List<FileDiffEntry> changes
    ) {}

    private final SkillDraftService draftService;
    private final DraftRevisionRepository revisionRepository;
    private final DraftRevisionFileRepository revisionFileRepository;
    private final ObjectStorageService objectStorageService;

    public DraftRevisionService(SkillDraftService draftService,
                                DraftRevisionRepository revisionRepository,
                                DraftRevisionFileRepository revisionFileRepository,
                                ObjectStorageService objectStorageService) {
        this.draftService = draftService;
        this.revisionRepository = revisionRepository;
        this.revisionFileRepository = revisionFileRepository;
        this.objectStorageService = objectStorageService;
    }

    @Transactional(readOnly = true)
    public List<DraftRevision> listRevisions(Long draftId, String userId, Set<String> platformRoles) {
        draftService.getOwnedDraft(draftId, userId, platformRoles);
        return revisionRepository.findByDraftIdOrderByRevisionDesc(draftId);
    }

    @Transactional(readOnly = true)
    public List<DraftRevisionFile> listRevisionFiles(Long draftId, int revision,
                                                     String userId, Set<String> platformRoles) {
        draftService.getOwnedDraft(draftId, userId, platformRoles);
        requireRevision(draftId, revision);
        return revisionFileRepository.findByDraftIdAndRevisionOrderByFilePath(draftId, revision);
    }

    @Transactional(readOnly = true)
    public RevisionFileContent readRevisionFile(Long draftId, int revision, String rawPath,
                                                String userId, Set<String> platformRoles) {
        draftService.getOwnedDraft(draftId, userId, platformRoles);
        requireRevision(draftId, revision);
        String path;
        try {
            path = SkillPackagePolicy.canonicalizeSkillMdPath(
                    SkillPackagePolicy.normalizeEntryPath(rawPath));
        } catch (IllegalArgumentException exception) {
            throw new DomainBadRequestException("error.authoring.file.path.invalid", rawPath);
        }
        DraftRevisionFile file = revisionFileRepository
                .findByDraftIdAndRevisionAndFilePath(draftId, revision, path)
                .orElseThrow(() -> new DomainNotFoundException("error.authoring.file.notFound", path));
        return new RevisionFileContent(file, readBytes(file));
    }

    @Transactional(readOnly = true)
    public RevisionDiff diffRevisions(Long draftId, int fromRevision, int toRevision,
                                      String userId, Set<String> platformRoles) {
        draftService.getOwnedDraft(draftId, userId, platformRoles);
        requireRevision(draftId, fromRevision);
        requireRevision(draftId, toRevision);

        Map<String, DraftRevisionFile> fromFiles = indexByPath(
                revisionFileRepository.findByDraftIdAndRevisionOrderByFilePath(draftId, fromRevision));
        Map<String, DraftRevisionFile> toFiles = indexByPath(
                revisionFileRepository.findByDraftIdAndRevisionOrderByFilePath(draftId, toRevision));

        Set<String> allPaths = new TreeSet<>();
        allPaths.addAll(fromFiles.keySet());
        allPaths.addAll(toFiles.keySet());

        List<FileDiffEntry> changes = new ArrayList<>();
        for (String path : allPaths) {
            DraftRevisionFile before = fromFiles.get(path);
            DraftRevisionFile after = toFiles.get(path);
            if (before == null && after != null) {
                changes.add(buildDiffEntry(path, FileChangeType.ADDED, null, after));
            } else if (before != null && after == null) {
                changes.add(buildDiffEntry(path, FileChangeType.DELETED, before, null));
            } else if (before != null && after != null && !before.getSha256().equals(after.getSha256())) {
                changes.add(buildDiffEntry(path, FileChangeType.MODIFIED, before, after));
            }
        }
        return new RevisionDiff(draftId, fromRevision, toRevision, List.copyOf(changes));
    }

    private DraftRevision requireRevision(Long draftId, int revision) {
        return revisionRepository.findByDraftIdAndRevision(draftId, revision)
                .orElseThrow(() -> new DomainNotFoundException(
                        "error.authoring.revision.notFound", draftId, revision));
    }

    private Map<String, DraftRevisionFile> indexByPath(List<DraftRevisionFile> files) {
        Map<String, DraftRevisionFile> byPath = new LinkedHashMap<>();
        for (DraftRevisionFile file : files) {
            byPath.put(file.getFilePath(), file);
        }
        return byPath;
    }

    private FileDiffEntry buildDiffEntry(String path, FileChangeType changeType,
                                         DraftRevisionFile before, DraftRevisionFile after) {
        boolean tooLarge = (before != null && before.getSize() > MAX_INLINE_DIFF_BYTES)
                || (after != null && after.getSize() > MAX_INLINE_DIFF_BYTES);
        if (tooLarge) {
            return new FileDiffEntry(
                    path, changeType,
                    before == null ? null : before.getSha256(),
                    after == null ? null : after.getSha256(),
                    before == null ? null : before.getSize(),
                    after == null ? null : after.getSize(),
                    null, null, false, true);
        }

        DecodedContent decodedBefore = before == null ? null : decodeTextOrBinary(readBytes(before));
        DecodedContent decodedAfter = after == null ? null : decodeTextOrBinary(readBytes(after));
        boolean binary = (decodedBefore != null && decodedBefore.binary())
                || (decodedAfter != null && decodedAfter.binary());

        return new FileDiffEntry(
                path, changeType,
                before == null ? null : before.getSha256(),
                after == null ? null : after.getSha256(),
                before == null ? null : before.getSize(),
                after == null ? null : after.getSize(),
                binary || decodedBefore == null ? null : decodedBefore.text(),
                binary || decodedAfter == null ? null : decodedAfter.text(),
                binary, false);
    }

    private record DecodedContent(String text, boolean binary) {}

    private DecodedContent decodeTextOrBinary(byte[] bytes) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
            return new DecodedContent(text, false);
        } catch (CharacterCodingException exception) {
            return new DecodedContent(null, true);
        }
    }

    private byte[] readBytes(DraftRevisionFile file) {
        try (InputStream input = objectStorageService.getObject(file.getStorageKey())) {
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Failed to read draft revision file: " + file.getFilePath(), exception);
        }
    }
}
