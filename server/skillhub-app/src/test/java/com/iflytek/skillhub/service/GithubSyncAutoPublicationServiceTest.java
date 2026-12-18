package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.githubsync.GithubSyncAutoPublicationPolicy;
import com.iflytek.skillhub.domain.githubsync.GithubSyncScanCompletionHook;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.review.ReviewService;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.security.ScannerType;
import com.iflytek.skillhub.domain.security.SecurityAudit;
import com.iflytek.skillhub.domain.security.SecurityAuditRepository;
import com.iflytek.skillhub.domain.security.SecurityVerdict;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.githubsync.GithubSourceBinding;
import com.iflytek.skillhub.githubsync.GithubSourceRepository;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

/**
 * Rule-level coverage for the GitHub-sync automatic publication decision engine. The JDBC-backed
 * license/latest-target reads are stubbed with a tiny state machine rather than a real database;
 * the committed PostgreSQL behavior (row locks, fences, single fallback notification) is asserted by
 * the application-module integration test against the real schema.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GithubSyncAutoPublicationServiceTest {

    private static final Long NAMESPACE_ID = 1L;
    private static final Long SKILL_ID = 7L;
    private static final Long VERSION_ID = 70L;
    private static final Long TASK_ID = 700L;
    private static final Long SOURCE_ID = 5L;
    private static final String SCAN = "scan-task-1";

    @Mock private ReviewTaskRepository tasks;
    @Mock private NamespaceRepository namespaces;
    @Mock private SkillRepository skills;
    @Mock private SkillVersionRepository versions;
    @Mock private SecurityAuditRepository audits;
    @Mock private GithubSourceRepository sources;
    @Mock private ReviewAutoPublicationHandoff handoff;
    @Mock private ReviewService reviewService;
    @Mock private AuditLogService auditLogService;
    @Mock private EntityManager entityManager;
    @Mock private JdbcTemplate jdbc;

    private GithubSyncAutoPublicationService service;
    private Namespace namespace;
    private GithubSourceBinding binding;
    private Skill skill;
    private SkillVersion version;
    private ReviewTask task;
    private SecurityAudit audit;

    @BeforeEach
    void setUp() throws Exception {
        service = new GithubSyncAutoPublicationService(
                tasks, namespaces, skills, versions, audits, sources, handoff, reviewService,
                auditLogService, entityManager, jdbc);
        namespace = new Namespace("github", "GitHub", "github-sync-publisher");
        setId(namespace, NAMESPACE_ID);
        namespace.setType(NamespaceType.CATALOG);
        namespace.setStatus(NamespaceStatus.ACTIVE);
        binding = new GithubSourceBinding(NAMESPACE_ID, 42L, "octocat", "hello-world", SkillVisibility.PUBLIC);
        setId(binding, SOURCE_ID);
        binding.grantAutoPublication("admin-1", "trusted", Instant.parse("2026-12-17T10:00:00Z"));
        skill = new Skill(NAMESPACE_ID, "sample", "github-sync-publisher", SkillVisibility.PUBLIC);
        setId(skill, SKILL_ID);
        skill.setGithubSyncManaged(true);
        skill.setLatestVersionId(69L);
        version = new SkillVersion(SKILL_ID, "1.0.0", "github-sync-publisher");
        setId(version, VERSION_ID);
        version.setStatus(SkillVersionStatus.PENDING_REVIEW);
        version.setRequestedVisibility(SkillVisibility.PUBLIC);
        setField(version, "githubSyncIngestionId", UUID.randomUUID());
        task = ReviewTask.forGithubSyncSkillVersion(VERSION_ID, SKILL_ID, NAMESPACE_ID, "1.0.0",
                "github-sync-publisher", version.getGithubSyncIngestionId());
        setId(task, TASK_ID);
        task.captureAutoPublicationEligibility(binding.getAutoPublishTrustGrantId(), true);
        audit = new SecurityAudit(VERSION_ID, ScannerType.SKILL_SCANNER, SCAN);
        audit.setVerdict(SecurityVerdict.SAFE);
        audit.setIsSafe(true);
        audit.setScannedAt(Instant.now());

        when(tasks.findBySkillVersionIdAndStatus(VERSION_ID, ReviewTaskStatus.PENDING)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(sources.findById(SOURCE_ID)).thenReturn(Optional.of(binding));
        when(skills.findById(SKILL_ID)).thenReturn(Optional.of(skill));
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(audits.findLatestActiveByVersionIdAndScannerType(VERSION_ID, ScannerType.SKILL_SCANNER))
                .thenReturn(Optional.of(audit));
        when(reviewService.approveAutomatically(task, skill, version, SCAN)).thenReturn(true);
        when(tasks.existsBySkillIdAndRequestedVisibilityIsNotNullAndStatus(SKILL_ID, ReviewTaskStatus.PENDING))
                .thenReturn(false);
        when(jdbc.query(anyString(), any(ResultSetExtractor.class), any(UUID.class))).thenReturn(SOURCE_ID);
        stubSync(true, true, true, true);
    }
 
    private void stubSync(boolean latest, boolean licensePresent, boolean hasPrevious, boolean licenseUnchanged) {
        when(jdbc.query(anyString(), any(ResultSetExtractor.class),
                any(Long.class), any(Long.class), any(Long.class), any(UUID.class)))
                .thenAnswer(invocation -> new GithubSyncAutoPublicationService.SyncContext(
                        latest, licensePresent, hasPrevious, licenseUnchanged));
    }

    @Test
    void captureReturnsGrantForEligibleTrustedUpdate() {
        UUID grant = service.grantForSubmission(SOURCE_ID, skill, false, SkillVisibility.PUBLIC);
        assertThat(grant).isEqualTo(binding.getAutoPublishTrustGrantId());
    }

    @Test
    void captureReturnsNullForFirstPublicationVisibilityChangeOrUntrusted() {
        assertThat(service.grantForSubmission(SOURCE_ID, skill, true, SkillVisibility.PUBLIC)).isNull();
        assertThat(service.grantForSubmission(SOURCE_ID, skill, false, SkillVisibility.NAMESPACE_ONLY)).isNull();
        binding.revokeAutoPublication();
        assertThat(service.grantForSubmission(SOURCE_ID, skill, false, SkillVisibility.PUBLIC)).isNull();
    }

    @Test
    void captureRejectsNonCatalogNamespaceAndFirstPublicationWithoutBaseline() throws Exception {
        Namespace team = new Namespace("team", "Team", "owner");
        setId(team, 99L);
        team.setType(NamespaceType.TEAM);
        team.setStatus(NamespaceStatus.ACTIVE);
        when(namespaces.findById(99L)).thenReturn(Optional.of(team));
        binding = new GithubSourceBinding(99L, 42L, "octocat", "hello-world", SkillVisibility.PUBLIC);
        setId(binding, SOURCE_ID);
        binding.grantAutoPublication("admin-1", "trusted", Instant.now());
        when(sources.findById(SOURCE_ID)).thenReturn(Optional.of(binding));
        assertThat(service.grantForSubmission(SOURCE_ID, skill, false, SkillVisibility.PUBLIC)).isNull();

        // An active, non-hidden Skill without a published baseline (latestVersionId == null) is a
        // first publication, not a routine update.
        Skill first = new Skill(NAMESPACE_ID, "first", "github-sync-publisher", SkillVisibility.PUBLIC);
        setId(first, 700L);
        first.setGithubSyncManaged(true);
        first.setLatestVersionId(null);
        assertThat(service.isEligibleUpdate(first, false, SkillVisibility.PUBLIC)).isFalse();
    }

    @Test
    void safeCurrentRoundApprovesAsSystemAndAudits() {
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        verify(reviewService).approveAutomatically(task, skill, version, SCAN);
        verify(auditLogService).record(isNull(), eq("GITHUB_SYNC_AUTO_PUBLICATION_APPROVE"), eq("REVIEW_TASK"),
                eq(TASK_ID), isNull(), isNull(), isNull(), anyString());
        verify(handoff, never()).handOff(any());
    }

    @Test
    void unsafeOrFailedScansFallBackWithoutApproval() {
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.DANGEROUS);
        service.onCurrentScanFailed(VERSION_ID, SCAN);

        verify(reviewService, never()).approveAutomatically(any(), any(), any(), any());
        verify(handoff, times(2)).handOff(task);
    }

    @Test
    void revokedOrRegrantedSourceNeverRevivesTask() {
        UUID original = task.getAutoPublicationGrantId();
        binding.revokeAutoPublication();
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);
        binding.grantAutoPublication("admin-1", "again", Instant.parse("2026-12-17T11:00:00Z"));
        assertThat(binding.getAutoPublishTrustGrantId()).isNotEqualTo(original);
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        verify(reviewService, never()).approveAutomatically(any(), any(), any(), any());
        verify(handoff, times(2)).handOff(task);
    }

    @Test
    void licenseMissingOrChangedFallsBack() {
        stubSync(true, false, true, false);
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        stubSync(true, true, true, false);
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        verify(reviewService, never()).approveAutomatically(any(), any(), any(), any());
        verify(handoff, times(2)).handOff(task);
    }

    @Test
    void firstPublicationSupersededOrStaleRoundFallsBack() {
        stubSync(true, true, false, false);
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        stubSync(false, true, true, true);
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        stubSync(true, true, true, true);
        service.onCurrentScanCompleted(VERSION_ID, "older-scan", SecurityVerdict.SAFE);

        verify(reviewService, never()).approveAutomatically(any(), any(), any(), any());
        verify(handoff, times(3)).handOff(task);
    }

    @Test
    void nonCatalogOrInactiveNamespaceFallsBack() {
        namespace.setType(NamespaceType.TEAM);
        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        verify(reviewService, never()).approveAutomatically(any(), any(), any(), any());
        verify(handoff).handOff(task);
    }

    @Test
    void ungrantedTaskIsIgnoredEntirely() {
        ReviewTask manual = ReviewTask.forGithubSyncSkillVersion(VERSION_ID, SKILL_ID, NAMESPACE_ID,
                "1.0.0", "github-sync-publisher", version.getGithubSyncIngestionId());
        when(tasks.findBySkillVersionIdAndStatus(VERSION_ID, ReviewTaskStatus.PENDING)).thenReturn(Optional.of(manual));

        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);
        service.onCurrentScanFailed(VERSION_ID, SCAN);

        verify(reviewService, never()).approveAutomatically(any(), any(), any(), any());
        verify(handoff, never()).handOff(any());
    }

    @Test
    void lostRaceToAnotherTransitionDoesNotAuditApproval() {
        when(reviewService.approveAutomatically(task, skill, version, SCAN)).thenReturn(false);

        service.onCurrentScanCompleted(VERSION_ID, SCAN, SecurityVerdict.SAFE);

        verify(auditLogService, never()).record(any(), eq("GITHUB_SYNC_AUTO_PUBLICATION_APPROVE"), any(), any(),
                any(), any(), any(), any());
    }

    @Test
    void hookAndPolicyContractsAreSatisfied() {
        assertThat(service).isInstanceOf(GithubSyncAutoPublicationPolicy.class);
        assertThat(service).isInstanceOf(GithubSyncScanCompletionHook.class);
    }

    private void setId(Object entity, Long id) throws Exception {
        Field field = entity.getClass().getDeclaredField("id");
        field.setAccessible(true);
        field.set(entity, id);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

}
