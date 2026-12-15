package com.iflytek.skillhub.authoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.domain.authoring.SkillDraft;
import com.iflytek.skillhub.domain.authoring.service.DraftSubmitService;
import com.iflytek.skillhub.domain.authoring.service.FindingFixService;
import com.iflytek.skillhub.domain.authoring.service.SkillDraftService;
import com.iflytek.skillhub.domain.authoring.service.ValidationRunService;
import com.iflytek.skillhub.domain.authoring.validation.FindingStatus;
import com.iflytek.skillhub.domain.authoring.validation.ValidationFinding;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRun;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRunStatus;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.service.SkillPublishService;
import com.iflytek.skillhub.service.authoring.ValidationRunOrchestrator;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.lang.reflect.Field;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end integration test for the fix loop and publish submission gate on
 * PostgreSQL: create draft → break SKILL.md → fail validation with a fixable
 * finding → submit blocked → apply suggested fix → re-validate → submit into
 * the publish pipeline.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({TestRedisConfig.class, AuthoringFixAndSubmitIntegrationTest.InMemoryStorageConfig.class})
@Testcontainers
class AuthoringFixAndSubmitIntegrationTest {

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

    private static final String USER = "author-fix-submit-user";
    private static final String NS_SLUG = "authoring-fix-submit-ns";

    @Autowired private SkillDraftService draftService;
    @Autowired private ValidationRunService runService;
    @Autowired private ValidationRunOrchestrator orchestrator;
    @Autowired private FindingFixService fixService;
    @Autowired private DraftSubmitService submitService;
    @Autowired private NamespaceRepository namespaceRepository;
    @Autowired private NamespaceMemberRepository namespaceMemberRepository;
    @Autowired private UserAccountRepository userAccountRepository;

    @MockitoBean private SkillPublishService publishService;

    @TestConfiguration
    static class InMemoryStorageConfig {

        @Bean
        @Primary
        com.iflytek.skillhub.storage.ObjectStorageService inMemoryObjectStorage() {
            return new AuthoringDraftFlowIntegrationTest.InMemoryObjectStorage();
        }
    }

    @BeforeEach
    void setUpNamespace() {
        if (userAccountRepository.findById(USER).isEmpty()) {
            userAccountRepository.save(new UserAccount(USER, USER, USER + "@example.com", null));
        }
        if (namespaceRepository.findBySlug(NS_SLUG).isEmpty()) {
            Namespace namespace = new Namespace(NS_SLUG, "Fix Submit Test", USER);
            namespace.setStatus(NamespaceStatus.ACTIVE);
            Namespace saved = namespaceRepository.save(namespace);
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), USER, NamespaceRole.MEMBER));
        }
    }

    @Test
    void fullFixAndSubmitFlowEnforcesValidationGate() throws Exception {
        SkillDraft draft = draftService.createDraft(NS_SLUG, USER, "fix-submit-demo", "Demo skill", null);

        // Break SKILL.md by removing description so structure validation emits a fixable finding.
        String brokenSkillMd = "---\nname: fix-submit-demo\n---\n\n# Demo\n";
        draftService.saveFile(draft.getId(), USER, "SKILL.md",
                brokenSkillMd.getBytes(StandardCharsets.UTF_8), "text/markdown", draft.getRevision(), null);

        ValidationRun failedRun = startAndAwait(draft.getId());
        assertThat(failedRun.getStatus()).isEqualTo(ValidationRunStatus.FAILED);
        List<ValidationFinding> findings = runService.listFindings(failedRun.getId());
        ValidationFinding missingDesc = findings.stream()
                .filter(f -> "FRONTMATTER_FIELD_MISSING".equals(f.getRuleCode()))
                .findFirst()
                .orElseThrow();
        assertThat(missingDesc.hasSuggestion()).isTrue();

        // Submission must be rejected while validation has not succeeded for the current revision.
        assertThatThrownBy(() -> submitService.submit(draft.getId(), USER, SkillVisibility.PRIVATE, Set.of()))
                .isInstanceOf(DomainConflictException.class);

        // Apply the suggested fix: advances revision and marks the finding APPLIED.
        FindingFixService.FixOutcome fixOutcome = fixService.applyFix(
                failedRun.getId(), missingDesc.getId(), USER, Set.of());
        assertThat(fixOutcome.finding().getStatus()).isEqualTo(FindingStatus.APPLIED);
        assertThat(fixOutcome.draft().getRevision()).isEqualTo(3);

        // Still cannot submit until the new revision is re-validated.
        assertThatThrownBy(() -> submitService.submit(draft.getId(), USER, SkillVisibility.PRIVATE, Set.of()))
                .isInstanceOf(DomainConflictException.class);

        // Re-validate the repaired revision.
        ValidationRun passingRun = startAndAwait(draft.getId());
        assertThat(passingRun.getStatus()).isEqualTo(ValidationRunStatus.SUCCEEDED);
        assertThat(passingRun.getErrorCount()).isZero();

        // Mock publish pipeline and verify submit records coordinates on the draft.
        SkillVersion publishedVersion = new SkillVersion(888L, "1.0.0", USER);
        Field idField = SkillVersion.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(publishedVersion, 999L);
        when(publishService.publishFromEntries(eq(NS_SLUG), any(), eq(USER),
                eq(SkillVisibility.PUBLIC), eq(Set.of()), eq(true)))
                .thenReturn(new SkillPublishService.PublishResult(888L, "fix-submit-demo", publishedVersion, true));

        DraftSubmitService.SubmitOutcome submitted = submitService.submit(
                draft.getId(), USER, SkillVisibility.PUBLIC, Set.of());

        assertThat(submitted.skillId()).isEqualTo(888L);
        assertThat(submitted.versionId()).isEqualTo(999L);
        SkillDraft reloaded = draftService.getDraft(draft.getId());
        assertThat(reloaded.getSubmittedSkillId()).isEqualTo(888L);
        assertThat(reloaded.getSubmittedVersionId()).isEqualTo(999L);
        assertThat(reloaded.getSubmittedAt()).isNotNull();
    }

    private ValidationRun startAndAwait(Long draftId) throws InterruptedException {
        ValidationRun run = runService.startRun(draftId, USER, null);
        orchestrator.submit(run.getId());
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            ValidationRun current = runService.getRun(run.getId());
            if (!current.isActive()) {
                return current;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Validation run " + run.getId() + " did not finish in time");
    }
}
