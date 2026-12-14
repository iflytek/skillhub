package com.iflytek.skillhub.domain.authoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.authoring.DraftRevision;
import com.iflytek.skillhub.domain.authoring.DraftRevisionFile;
import com.iflytek.skillhub.domain.authoring.DraftRevisionFileRepository;
import com.iflytek.skillhub.domain.authoring.DraftRevisionRepository;
import com.iflytek.skillhub.domain.authoring.DraftRevisionSource;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DraftRevisionServiceTest {

    private SkillDraftService draftService;
    private DraftRevisionRepository revisionRepository;
    private DraftRevisionFileRepository revisionFileRepository;
    private ObjectStorageService storageService;
    private DraftRevisionService service;

    @BeforeEach
    void setUp() {
        draftService = mock(SkillDraftService.class);
        revisionRepository = mock(DraftRevisionRepository.class);
        revisionFileRepository = mock(DraftRevisionFileRepository.class);
        storageService = mock(ObjectStorageService.class);
        service = new DraftRevisionService(draftService, revisionRepository, revisionFileRepository, storageService);
    }

    @Test
    void diffRevisionsReportsAddedModifiedDeletedAndBinaryFiles() {
        when(revisionRepository.findByDraftIdAndRevision(10L, 1)).thenReturn(Optional.of(
                new DraftRevision(10L, 1, "d1", 3, 100L, DraftRevisionSource.CREATE, null, "owner")));
        when(revisionRepository.findByDraftIdAndRevision(10L, 2)).thenReturn(Optional.of(
                new DraftRevision(10L, 2, "d2", 3, 120L, DraftRevisionSource.EDIT, null, "owner")));

        DraftRevisionFile unchanged1 = new DraftRevisionFile(10L, 1, "README.md", "same", 5L, "text/markdown", "k-same");
        DraftRevisionFile unchanged2 = new DraftRevisionFile(10L, 2, "README.md", "same", 5L, "text/markdown", "k-same");
        DraftRevisionFile mod1 = new DraftRevisionFile(10L, 1, "SKILL.md", "sha1", 6L, "text/markdown", "k-v1");
        DraftRevisionFile mod2 = new DraftRevisionFile(10L, 2, "SKILL.md", "sha2", 6L, "text/markdown", "k-v2");
        DraftRevisionFile deleted = new DraftRevisionFile(10L, 1, "references/old.md", "sha-old", 3L, "text/markdown", "k-old");
        DraftRevisionFile addedBin = new DraftRevisionFile(10L, 2, "assets/icon.png", "sha-bin", 4L, "image/png", "k-bin");

        when(revisionFileRepository.findByDraftIdAndRevisionOrderByFilePath(10L, 1))
                .thenReturn(List.of(unchanged1, mod1, deleted));
        when(revisionFileRepository.findByDraftIdAndRevisionOrderByFilePath(10L, 2))
                .thenReturn(List.of(unchanged2, mod2, addedBin));

        when(storageService.getObject("k-v1")).thenReturn(stream("v1-doc"));
        when(storageService.getObject("k-v2")).thenReturn(stream("v2-doc"));
        when(storageService.getObject("k-old")).thenReturn(stream("old"));
        when(storageService.getObject("k-bin"))
                .thenReturn(new ByteArrayInputStream(new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47}));

        DraftRevisionService.RevisionDiff diff = service.diffRevisions(10L, 1, 2, "owner", Set.of());

        assertThat(diff.fromRevision()).isEqualTo(1);
        assertThat(diff.toRevision()).isEqualTo(2);
        assertThat(diff.changes()).hasSize(3);

        assertThat(diff.changes().get(0)).satisfies(entry -> {
            assertThat(entry.filePath()).isEqualTo("SKILL.md");
            assertThat(entry.changeType()).isEqualTo(DraftRevisionService.FileChangeType.MODIFIED);
            assertThat(entry.fromContent()).isEqualTo("v1-doc");
            assertThat(entry.toContent()).isEqualTo("v2-doc");
            assertThat(entry.binary()).isFalse();
        });
        assertThat(diff.changes().get(1)).satisfies(entry -> {
            assertThat(entry.filePath()).isEqualTo("assets/icon.png");
            assertThat(entry.changeType()).isEqualTo(DraftRevisionService.FileChangeType.ADDED);
            assertThat(entry.binary()).isTrue();
            assertThat(entry.toContent()).isNull();
        });
        assertThat(diff.changes().get(2)).satisfies(entry -> {
            assertThat(entry.filePath()).isEqualTo("references/old.md");
            assertThat(entry.changeType()).isEqualTo(DraftRevisionService.FileChangeType.DELETED);
            assertThat(entry.fromContent()).isEqualTo("old");
            assertThat(entry.toContent()).isNull();
        });
    }

    @Test
    void rejectsMissingRevisionSnapshot() {
        when(revisionRepository.findByDraftIdAndRevision(10L, 99)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.listRevisionFiles(10L, 99, "owner", Set.of()))
                .isInstanceOf(DomainNotFoundException.class);
    }

    private static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
