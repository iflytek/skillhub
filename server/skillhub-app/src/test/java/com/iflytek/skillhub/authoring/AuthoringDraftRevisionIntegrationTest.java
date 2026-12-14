package com.iflytek.skillhub.authoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.domain.authoring.DraftFile;
import com.iflytek.skillhub.domain.authoring.DraftRevision;
import com.iflytek.skillhub.domain.authoring.DraftRevisionSource;
import com.iflytek.skillhub.domain.authoring.SkillDraft;
import com.iflytek.skillhub.domain.authoring.service.DraftRevisionService;
import com.iflytek.skillhub.domain.authoring.service.SkillDraftService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end PostgreSQL integration test for persisted draft revision history:
 * automatic snapshotting on create/edit/delete, historical file reads, structured
 * diffs (including binary assets), non-destructive rollback to a new revision,
 * optimistic concurrency checks, and full storage cleanup on draft deletion.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({TestRedisConfig.class, AuthoringDraftRevisionIntegrationTest.InMemoryStorageConfig.class})
@Testcontainers
class AuthoringDraftRevisionIntegrationTest {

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

    private static final String USER = "author-rev-user";
    private static final String NS_SLUG = "authoring-rev-ns";
    private static final byte[] MINIMAL_PNG = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    };

    @Autowired private SkillDraftService draftService;
    @Autowired private DraftRevisionService revisionService;
    @Autowired private ObjectStorageService storageService;
    @Autowired private NamespaceRepository namespaceRepository;
    @Autowired private NamespaceMemberRepository namespaceMemberRepository;
    @Autowired private UserAccountRepository userAccountRepository;

    @TestConfiguration
    static class InMemoryStorageConfig {

        @Bean
        @Primary
        ObjectStorageService inMemoryObjectStorage() {
            return new AuthoringDraftFlowIntegrationTest.InMemoryObjectStorage();
        }
    }

    @BeforeEach
    void setUpNamespace() {
        if (userAccountRepository.findById(USER).isEmpty()) {
            userAccountRepository.save(new UserAccount(USER, USER, USER + "@example.com", null));
        }
        if (namespaceRepository.findBySlug(NS_SLUG).isEmpty()) {
            Namespace namespace = new Namespace(NS_SLUG, "Revision Test", USER);
            namespace.setStatus(NamespaceStatus.ACTIVE);
            Namespace saved = namespaceRepository.save(namespace);
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), USER, NamespaceRole.MEMBER));
        }
    }

    @Test
    void revisionHistoryDiffRestoreAndCleanupLifecycle() {
        // rev 1: CREATE with initial scaffold
        SkillDraft draft = draftService.createDraft(NS_SLUG, USER, "rev-demo", "Initial requirement", null);
        Long draftId = draft.getId();
        String rev1SkillMd = draftService.readFile(draftId, USER, "SKILL.md", null).asText();
        String rev1SkillMdKey = draftService.listFiles(draftId).get(0).getStorageKey();

        // rev 2: EDIT SKILL.md
        String rev2SkillMd = "---\nname: rev-demo\ndescription: Updated description\n---\n\n# V2\n";
        draftService.saveFile(draftId, USER, "SKILL.md",
                rev2SkillMd.getBytes(StandardCharsets.UTF_8), "text/markdown", 1, null);

        // rev 3: ADD references/guide.md
        String guideText = "# Guide v3\n";
        draftService.saveFile(draftId, USER, "references/guide.md",
                guideText.getBytes(StandardCharsets.UTF_8), "text/markdown", 2, null);

        // rev 4: ADD binary assets/logo.png
        draftService.saveFile(draftId, USER, "assets/logo.png", MINIMAL_PNG, "image/png", 3, null);

        // rev 5: DELETE references/guide.md
        draftService.deleteFile(draftId, USER, "references/guide.md", 4, null);

        // Verify full revision timeline (newest first)
        List<DraftRevision> revisions = revisionService.listRevisions(draftId, USER, Set.of());
        assertThat(revisions).extracting(DraftRevision::getRevision).containsExactly(5, 4, 3, 2, 1);
        assertThat(revisions).extracting(DraftRevision::getSource).containsExactly(
                DraftRevisionSource.DELETE_FILE,
                DraftRevisionSource.EDIT,
                DraftRevisionSource.EDIT,
                DraftRevisionSource.EDIT,
                DraftRevisionSource.CREATE);

        // Verify historical file read from rev 1 and deleted file from rev 3
        DraftRevisionService.RevisionFileContent oldSkillMd =
                revisionService.readRevisionFile(draftId, 1, "SKILL.md", USER, Set.of());
        assertThat(new String(oldSkillMd.content(), StandardCharsets.UTF_8)).isEqualTo(rev1SkillMd);

        DraftRevisionService.RevisionFileContent oldGuide =
                revisionService.readRevisionFile(draftId, 3, "references/guide.md", USER, Set.of());
        assertThat(new String(oldGuide.content(), StandardCharsets.UTF_8)).isEqualTo(guideText);

        // Verify structured diff between rev 1 and rev 4
        DraftRevisionService.RevisionDiff diff1To4 =
                revisionService.diffRevisions(draftId, 1, 4, USER, Set.of());
        assertThat(diff1To4.changes()).hasSize(3);
        assertThat(diff1To4.changes()).anySatisfy(entry -> {
            assertThat(entry.filePath()).isEqualTo("SKILL.md");
            assertThat(entry.changeType()).isEqualTo(DraftRevisionService.FileChangeType.MODIFIED);
            assertThat(entry.fromContent()).isEqualTo(rev1SkillMd);
            assertThat(entry.toContent()).isEqualTo(rev2SkillMd);
        });
        assertThat(diff1To4.changes()).anySatisfy(entry -> {
            assertThat(entry.filePath()).isEqualTo("assets/logo.png");
            assertThat(entry.changeType()).isEqualTo(DraftRevisionService.FileChangeType.ADDED);
            assertThat(entry.binary()).isTrue();
            assertThat(entry.toContent()).isNull();
        });
        assertThat(diff1To4.changes()).anySatisfy(entry -> {
            assertThat(entry.filePath()).isEqualTo("references/guide.md");
            assertThat(entry.changeType()).isEqualTo(DraftRevisionService.FileChangeType.ADDED);
            assertThat(entry.toContent()).isEqualTo(guideText);
        });

        // Stale expectedRevision is rejected with conflict
        assertThatThrownBy(() -> draftService.restoreRevision(draftId, 3, 2, USER, Set.of()))
                .isInstanceOf(DomainConflictException.class);

        // Restore rev 3 -> produces rev 6 (non-destructive), restores guide.md, removes logo.png
        SkillDraftService.RestoreRevisionOutcome restored =
                draftService.restoreRevision(draftId, 3, 5, USER, Set.of());
        assertThat(restored.revisionAdvanced()).isTrue();
        assertThat(restored.restoredFromRevision()).isEqualTo(3);
        assertThat(restored.draft().getRevision()).isEqualTo(6);
        assertThat(restored.draft().isCurrentRevisionValidated()).isFalse();

        List<DraftFile> restoredFiles = draftService.listFiles(draftId);
        assertThat(restoredFiles).extracting(DraftFile::getFilePath)
                .containsExactly("SKILL.md", "references/guide.md");
        assertThat(draftService.readFile(draftId, USER, "references/guide.md", null).asText())
                .isEqualTo(guideText);

        List<DraftRevision> afterRestore = revisionService.listRevisions(draftId, USER, Set.of());
        assertThat(afterRestore.get(0).getRevision()).isEqualTo(6);
        assertThat(afterRestore.get(0).getSource()).isEqualTo(DraftRevisionSource.RESTORE);
        assertThat(afterRestore.get(0).getRestoredFromRevision()).isEqualTo(3);

        // Restoring rev 3 again when digest already matches is a clean no-op
        SkillDraftService.RestoreRevisionOutcome noop =
                draftService.restoreRevision(draftId, 3, 6, USER, Set.of());
        assertThat(noop.revisionAdvanced()).isFalse();
        assertThat(noop.draft().getRevision()).isEqualTo(6);

        // Deleting the draft cleans up historical blobs (including rev 1 SKILL.md no longer in HEAD)
        assertThat(storageService.exists(rev1SkillMdKey)).isTrue();
        draftService.deleteDraft(draftId, USER, Set.of());
        assertThat(storageService.exists(rev1SkillMdKey)).isFalse();
    }
}
