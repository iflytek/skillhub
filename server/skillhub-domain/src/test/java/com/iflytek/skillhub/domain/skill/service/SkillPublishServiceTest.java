package com.iflytek.skillhub.domain.skill.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.iflytek.skillhub.domain.event.ReviewSubmittedEvent;
import com.iflytek.skillhub.domain.event.SkillPublishedEvent;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.security.SecurityScanService;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.review.TeamAutoPublicationPolicy;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.*;
import com.iflytek.skillhub.domain.skill.metadata.SkillMetadata;
import com.iflytek.skillhub.domain.skill.metadata.SkillMetadataParser;
import com.iflytek.skillhub.domain.skill.validation.PackageEntry;
import com.iflytek.skillhub.domain.skill.validation.PrePublishValidator;
import com.iflytek.skillhub.domain.skill.validation.SkillPackageValidator;
import com.iflytek.skillhub.domain.skill.validation.ValidationResult;
import com.iflytek.skillhub.storage.ObjectStorageService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SkillPublishServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-18T12:00:00Z"), ZoneOffset.UTC);

    @Mock
    private NamespaceRepository namespaceRepository;
    @Mock
    private NamespaceMemberRepository namespaceMemberRepository;
    @Mock
    private SkillRepository skillRepository;
    @Mock
    private SkillVersionRepository skillVersionRepository;
    @Mock
    private SkillFileRepository skillFileRepository;
    @Mock
    private ObjectStorageService objectStorageService;
    @Mock
    private SkillPackageValidator skillPackageValidator;
    @Mock
    private SkillMetadataParser skillMetadataParser;
    @Mock
    private PrePublishValidator prePublishValidator;
    @Mock
    private ReviewTaskRepository reviewTaskRepository;
    @Mock
    private SecurityScanService securityScanService;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private SkillStorageDeletionCompensationService compensationService;
    @Mock
    private org.springframework.beans.factory.ObjectProvider<com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService> conversionRestriction;
    private final com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy ownerAccess =
            org.mockito.Mockito.mock(com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy.class);

    private SkillPublishService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        // Default responsibility mirrors the real policy for these fixtures; individual tests can
        // still override it to model a departed owner or a pending conversion.
        lenient().when(ownerAccess.isResponsible(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> {
                    com.iflytek.skillhub.domain.skill.Skill skill = invocation.getArgument(0);
                    String user = invocation.getArgument(1);
                    return user != null && (user.equals(skill.getOwnerId())
                            || (skill.isNamespaceOwned() && user.equals(skill.getMaintainerId())));
                });
        lenient().when(conversionRestriction.getIfAvailable()).thenReturn(null);
        service = new SkillPublishService(ownerAccess,
                conversionRestriction,
                namespaceRepository,
                com.iflytek.skillhub.domain.namespace.NamespaceAccessTestSupport
                        .manual(namespaceMemberRepository),

                skillRepository,
                skillVersionRepository,
                skillFileRepository,
                objectStorageService,
                skillPackageValidator,
                skillMetadataParser,
                prePublishValidator,
                objectMapper,
                reviewTaskRepository,
                securityScanService,
                compensationService,
                eventPublisher,
                CLOCK
        );
        lenient().when(securityScanService.isEnabled()).thenReturn(true);
        lenient().when(skillMetadataParser.getMaxOverviewLength()).thenReturn(20_000);
        lenient().when(skillVersionRepository.findBySkillIdAndStatus(anyLong(), eq(SkillVersionStatus.PENDING_REVIEW)))
                .thenReturn(List.of());
        lenient().when(reviewTaskRepository.save(any(ReviewTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        service.setTeamAutoPublicationPolicy(new TeamAutoPublicationPolicy(namespaceMemberRepository));
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void grantedMemberFirstTeamOnlyPublicationCapturesGrantAndDefersReviewerNotification() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        UUID grantId = member.grantTeamAutoPublication();
        stubTeamPublish(member, null, "1.0.0");

        SkillPublishService.PublishResult result = service.publishFromEntries(
                "team", teamEntries("1.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of());

        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        ReviewTask task = savedReviewTask();
        assertEquals(grantId, task.getAutoPublicationGrantId());
        assertTrue(task.isSubmissionMaySubmit());
        assertFalse(task.isManualReviewNotified());
        verify(securityScanService).triggerScan(eq(10L), anyList(), eq("publisher"));
        verify(eventPublisher, never()).publishEvent(any(ReviewSubmittedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(SkillPublishedEvent.class));
    }

    @Test
    void grantedMemberSameVisibilityTeamOnlyUpdateCapturesGrant() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        UUID grantId = member.grantTeamAutoPublication();
        Skill existing = new Skill(1L, "sample", "publisher", SkillVisibility.NAMESPACE_ONLY);
        setId(existing, 7L);
        existing.setLatestVersionId(70L);
        stubTeamPublish(member, existing, "2.0.0");

        SkillPublishService.PublishResult result = service.publishFromEntries(
                "team", teamEntries("2.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of());

        assertFalse(result.newSkill());
        assertEquals(grantId, savedReviewTask().getAutoPublicationGrantId());
        assertEquals(70L, existing.getLatestVersionId(), "pending update must not move the published pointer");
    }

    @Test
    void uploadThatChangesExistingSkillVisibilityToTeamOnlyNeverCapturesGrant() throws Exception {
        for (SkillVisibility current : List.of(SkillVisibility.PRIVATE, SkillVisibility.PUBLIC)) {
            reset(reviewTaskRepository, eventPublisher);
            when(reviewTaskRepository.save(any(ReviewTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
            NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
            member.grantTeamAutoPublication();
            Skill existing = new Skill(1L, "sample", "publisher", current);
            setId(existing, 7L);
            stubTeamPublish(member, existing, "3.0.0");

            service.publishFromEntries(
                    "team", teamEntries("3.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of());

            ReviewTask task = savedReviewTask();
            assertNull(task.getAutoPublicationGrantId(), "visibility expansion from " + current);
            assertEquals(current, existing.getVisibility());
            verify(eventPublisher).publishEvent(any(ReviewSubmittedEvent.class));
        }
    }

    @Test
    void publicPrivateUngrantedAndNonMemberRolesNeverCaptureGrant() throws Exception {
        NamespaceMember granted = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        granted.grantTeamAutoPublication();
        stubTeamPublish(granted, null, "1.0.0");
        service.publishFromEntries("team", teamEntries("1.0.0"), "publisher", SkillVisibility.PUBLIC, Set.of());
        assertNull(savedReviewTask().getAutoPublicationGrantId());

        reset(reviewTaskRepository);
        when(reviewTaskRepository.save(any(ReviewTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        service.publishFromEntries("team", teamEntries("1.0.0"), "publisher", SkillVisibility.PRIVATE, Set.of());
        verify(reviewTaskRepository, never()).save(any(ReviewTask.class));

        NamespaceMember ungranted = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "publisher")).thenReturn(Optional.of(ungranted));
        service.publishFromEntries("team", teamEntries("1.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of());
        assertNull(savedReviewTask().getAutoPublicationGrantId());

        NamespaceMember admin = new NamespaceMember(1L, "publisher", NamespaceRole.ADMIN);
        admin.grantTeamAutoPublication();
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "publisher")).thenReturn(Optional.of(admin));
        service.publishFromEntries("team", teamEntries("1.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of());
        assertNull(savedReviewTask().getAutoPublicationGrantId());
    }

    @Test
    void grantedMemberInGlobalNamespaceNeverCapturesGrant() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        member.grantTeamAutoPublication();
        stubTeamPublish(member, null, "1.0.0");
        Namespace global = namespaceRepository.findBySlug("team").orElseThrow();
        global.setType(com.iflytek.skillhub.domain.namespace.NamespaceType.GLOBAL);

        service.publishFromEntries("team", teamEntries("1.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of());

        assertNull(savedReviewTask().getAutoPublicationGrantId());
    }

    @Test
    void grantedMemberPublishDeniedByScannerLeavesNoTaskOrVersion() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        member.grantTeamAutoPublication();
        stubTeamPublish(member, null, "1.0.0");
        when(securityScanService.isEnabled()).thenReturn(false);

        assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                "team", teamEntries("1.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of()));

        verify(skillVersionRepository, never()).save(any());
        verify(reviewTaskRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void rereleaseOfTeamOnlySkillReappliesPolicyAndPublicRereleaseDoesNot() throws Exception {
        for (SkillVisibility visibility : List.of(SkillVisibility.NAMESPACE_ONLY, SkillVisibility.PUBLIC)) {
            reset(reviewTaskRepository);
            when(reviewTaskRepository.save(any(ReviewTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
            NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
            UUID grantId = member.grantTeamAutoPublication();
            Skill skill = new Skill(1L, "sample", "publisher", visibility);
            setId(skill, 7L);
            skill.setLatestVersionId(70L);
            stubTeamPublish(member, skill, "1.0.1");
            SkillVersion source = new SkillVersion(7L, "1.0.0", "publisher");
            setId(source, 70L);
            source.setStatus(SkillVersionStatus.PUBLISHED);
            String sourceMd = "---\nname: sample\ndescription: Example\nversion: 1.0.0\n---\nBody";
            SkillFile file = new SkillFile(70L, "SKILL.md", (long) sourceMd.length(), "text/markdown", "h", "k");
            when(skillRepository.findById(7L)).thenReturn(Optional.of(skill));
            Namespace team = namespaceRepository.findBySlug("team").orElseThrow();
            when(namespaceRepository.findById(1L)).thenReturn(Optional.of(team));
            when(skillVersionRepository.findBySkillIdAndVersion(7L, "1.0.0")).thenReturn(Optional.of(source));
            when(skillFileRepository.findByVersionId(70L)).thenReturn(List.of(file));
            when(objectStorageService.getObject("k"))
                    .thenReturn(new java.io.ByteArrayInputStream(sourceMd.getBytes(StandardCharsets.UTF_8)));
            when(skillMetadataParser.parse(anyString())).thenReturn(new SkillMetadata(
                    "sample", "Example", "1.0.1", "Body", Map.of("name", "sample", "version", "1.0.1")));

            service.rereleasePublishedVersion(7L, "1.0.0", "1.0.1", "publisher",
                    Map.of(1L, NamespaceRole.MEMBER), true);

            UUID captured = savedReviewTask().getAutoPublicationGrantId();
            assertEquals(visibility == SkillVisibility.NAMESPACE_ONLY ? grantId : null, captured);
        }
    }

    private void stubTeamPublish(NamespaceMember member, Skill existing, String version) throws Exception {
        Namespace namespace = new Namespace("team", "Team", "owner");
        setId(namespace, 1L);
        lenient().when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        lenient().when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "publisher"))
                .thenReturn(Optional.of(member));
        lenient().when(skillPackageValidator.validate(anyList())).thenReturn(ValidationResult.pass());
        lenient().when(skillMetadataParser.parse(anyString()))
                .thenReturn(new SkillMetadata("sample", "Example", version, "Body", Map.of()));
        lenient().when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        lenient().when(skillRepository.findByNamespaceIdAndSlug(1L, "sample"))
                .thenReturn(existing == null ? List.of() : List.of(existing));
        lenient().when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(1L, "sample", "publisher"))
                .thenReturn(Optional.ofNullable(existing));
        lenient().when(skillRepository.save(any(Skill.class))).thenAnswer(invocation -> {
            Skill skill = invocation.getArgument(0);
            if (skill.getId() == null) {
                setId(skill, 7L);
            }
            return skill;
        });
        lenient().when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
    }

    private List<PackageEntry> teamEntries(String version) {
        String content = "---\nname: sample\ndescription: Example\nversion: " + version + "\n---\nBody";
        return List.of(new PackageEntry("SKILL.md", content.getBytes(StandardCharsets.UTF_8),
                content.length(), "text/markdown"));
    }

    private ReviewTask savedReviewTask() {
        ArgumentCaptor<ReviewTask> task = ArgumentCaptor.forClass(ReviewTask.class);
        verify(reviewTaskRepository, atLeastOnce()).save(task.capture());
        return task.getValue();
    }

    @Test
    void inheritsOnlyPublishedCustomPresentationAndFreezesSnapshot() throws Exception {
        String content = "---\nname: test-skill\ndescription: New default\nversion: 2.0.0\n---\nBody";
        PackageEntry entry = new PackageEntry("SKILL.md", content.getBytes(StandardCharsets.UTF_8),
                content.length(), "text/markdown");
        List<PackageEntry> entries = List.of(entry);
        Namespace namespace = new Namespace("test-ns", "Test NS", "owner");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "test-skill", "owner", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setSummary("Published custom");
        skill.setLatestVersionId(11L);
        SkillVersion previous = new SkillVersion(1L, "1.0.0", "owner");
        setId(previous, 11L);
        previous.setStatus(SkillVersionStatus.PUBLISHED);
        previous.setParsedMetadataJson(objectMapper.writeValueAsString(Map.of(
                "name", "test-skill", "description", "Old default", "version", "1.0.0",
                "body", "Body", "frontmatter", Map.of(),
                "shortDescriptionOverride", "Published custom", "overviewOverride", "# Custom overview",
                "complianceSnapshot", Map.of("status", "PASS"))));
        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "owner"))
                .thenReturn(Optional.of(mock(NamespaceMember.class)));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(content)).thenReturn(new SkillMetadata("test-skill", "New default", "2.0.0", "Body", Map.of()));
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(1L, "test-skill")).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(1L, "test-skill", "owner")).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of(previous));
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(call -> {
            SkillVersion version = call.getArgument(0);
            if (version.getId() == null) setId(version, 12L);
            return version;
        });
        SkillVersion pending = service.publishFromEntries("test-ns", entries, "owner", SkillVisibility.PUBLIC,
                Set.of(), true, null, null, null, false).version();
        assertEquals("Published custom", skill.getSummary());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, pending.getStatus());
        JsonNode snapshot = objectMapper.readTree(pending.getParsedMetadataJson());
        assertEquals("1.0.0", snapshot.path("presentationInheritedFrom").asText());
        assertEquals("Published custom", snapshot.path("shortDescriptionOverride").asText());
        assertEquals("# Custom overview", snapshot.path("overviewOverride").asText());
        assertEquals("New default", snapshot.path("description").asText());

        SkillVersion reset = service.publishFromEntries("test-ns", entries, "owner", SkillVisibility.PUBLIC,
                Set.of(), true, null, null, null, true).version();
        JsonNode resetSnapshot = objectMapper.readTree(reset.getParsedMetadataJson());
        assertTrue(resetSnapshot.path("shortDescriptionOverride").isNull());
        assertTrue(resetSnapshot.path("overviewOverride").isNull());
        assertTrue(resetSnapshot.path("presentationInheritedFrom").isNull());
        SkillMetadata restored = objectMapper.readerFor(SkillMetadata.class)
                .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .readValue(reset.getParsedMetadataJson());
        assertEquals("New default", restored.shortDescription());
        assertEquals("Body", restored.overview());
        assertEquals("Published custom", skill.getSummary());

        previous.setParsedMetadataJson(objectMapper.writeValueAsString(
                new SkillMetadata("test-skill", "Old default", "1.0.0", "Body", Map.of())));
        SkillVersion defaults = service.publishFromEntries("test-ns", entries, "owner", SkillVisibility.PUBLIC,
                Set.of(), true, null, null, null, false).version();
        JsonNode defaultSnapshot = objectMapper.readTree(defaults.getParsedMetadataJson());
        assertTrue(defaultSnapshot.path("shortDescriptionOverride").isNull());
        assertTrue(defaultSnapshot.path("presentationInheritedFrom").isNull());

        SkillVersion publishedReset = service.publishFromEntries("test-ns", entries, "owner", SkillVisibility.PUBLIC,
                Set.of("SUPER_ADMIN"), true, null, null, null, true).version();
        assertEquals(SkillVersionStatus.PUBLISHED, publishedReset.getStatus());
        assertEquals("New default", skill.getSummary());
        assertEquals("Body", objectMapper.readerFor(SkillMetadata.class)
                .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .<SkillMetadata>readValue(publishedReset.getParsedMetadataJson()).overview());
    }

    @Test
    void testPublishFromEntries_Success() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        PackageEntry file1 = new PackageEntry("file1.txt", "content".getBytes(), 7, "text/plain");
        List<PackageEntry> entries = List.of(skillMd, file1);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        // Act
        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        // Assert
        assertNotNull(result);
        assertEquals(1L, result.skillId());
        assertEquals("test-skill", result.slug());
        assertEquals("1.0.0", result.version().getVersion());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        verify(skillFileRepository).saveAll(anyList());
        verify(objectStorageService, atLeastOnce()).putObject(anyString(), any(), anyLong(), anyString());
        verify(reviewTaskRepository).save(any(ReviewTask.class));
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        ReviewSubmittedEvent submittedEvent = (ReviewSubmittedEvent) eventCaptor.getValue();
        assertEquals(1L, submittedEvent.skillId());
        assertEquals(10L, submittedEvent.versionId());
        assertEquals(publisherId, submittedEvent.submitterId());
        assertEquals(1L, submittedEvent.namespaceId());
    }

    @Test
    void testPublishFromEntries_ShouldRequireConfirmationWhenWarningsExist() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.warn(List.of("Disallowed file extension: malware.exe")));
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.warn(List.of(
                "SKILL.md line 5 contains a value that looks like a secret or token.")));

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        ));

        assertEquals("error.skill.publish.precheck.confirmRequired", exception.messageCode());
        assertTrue(String.valueOf(exception.messageArgs()[0]).contains("Disallowed file extension: malware.exe"));
        assertTrue(String.valueOf(exception.messageArgs()[0]).contains("looks like a secret or token"));
        verify(skillVersionRepository, never()).save(any(SkillVersion.class));
    }

    @Test
    void testPublishFromEntries_ShouldPersistComplianceSnapshot() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = """
                ---
                name: test-skill
                description: Test
                version: 1.0.0
                x-astron-compliance:
                  - standard: mitre-attack
                    version: v19.1
                    controlId: T1059
                    title: Command and Scripting Interpreter
                    evidence:
                      - type: packaged-file
                        path: references/standards.md
                ---
                Body
                """;
        PackageEntry skillMd = new PackageEntry(
                "SKILL.md",
                skillMdContent.getBytes(StandardCharsets.UTF_8),
                skillMdContent.getBytes(StandardCharsets.UTF_8).length,
                "text/markdown");
        PackageEntry standards = new PackageEntry(
                "references/standards.md",
                "MITRE evidence".getBytes(StandardCharsets.UTF_8),
                "MITRE evidence".getBytes(StandardCharsets.UTF_8).length,
                "text/markdown");
        List<PackageEntry> entries = List.of(skillMd, standards);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        Map<String, Object> frontmatter = Map.of(
                "name", "test-skill",
                "description", "Test",
                "version", "1.0.0",
                "x-astron-compliance", List.of(Map.of(
                        "standard", "mitre-attack",
                        "version", "v19.1",
                        "controlId", "T1059",
                        "title", "Command and Scripting Interpreter",
                        "evidence", List.of(Map.of(
                                "type", "packaged-file",
                                "path", "references/standards.md"
                        ))
                ))
        );
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", frontmatter);
        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        JsonNode parsedMetadata = objectMapper.readTree(result.version().getParsedMetadataJson());
        JsonNode complianceSnapshot = parsedMetadata.get("complianceSnapshot");
        assertNotNull(complianceSnapshot);
        assertEquals("1.0", complianceSnapshot.get("schemaVersion").asText());
        assertTrue(complianceSnapshot.get("digest").asText().startsWith("sha256:"));
        assertEquals("mitre-attack", complianceSnapshot.get("items").get(0).get("standard").asText());
        assertEquals("T1059", complianceSnapshot.get("items").get(0).get("controlId").asText());
        assertEquals("references/standards.md",
                complianceSnapshot.get("items").get(0).get("evidence").get(0).get("path").asText());
        assertEquals("85c516832d12f0c1c86675c2751bd37dcdbdd0573b5a8da74a1bb022089e73d3",
                complianceSnapshot.get("items").get(0).get("evidence").get(0).get("sha256").asText());
    }

    @Test
    void testPublishFromEntries_ShouldRejectInvalidComplianceSnapshotBeforePersisting() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = """
                ---
                name: test-skill
                description: Test
                version: 1.0.0
                x-astron-compliance:
                  - standard: mitre-attack
                    version: v19.1
                    controlId: T1059
                    evidence:
                      - type: packaged-file
                        path: references/missing.md
                ---
                Body
                """;
        PackageEntry skillMd = new PackageEntry(
                "SKILL.md",
                skillMdContent.getBytes(StandardCharsets.UTF_8),
                skillMdContent.getBytes(StandardCharsets.UTF_8).length,
                "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        Map<String, Object> frontmatter = Map.of(
                "name", "test-skill",
                "description", "Test",
                "version", "1.0.0",
                "x-astron-compliance", List.of(Map.of(
                        "standard", "mitre-attack",
                        "version", "v19.1",
                        "controlId", "T1059",
                        "evidence", List.of(Map.of(
                                "type", "packaged-file",
                                "path", "references/missing.md"
                        ))
                ))
        );
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", frontmatter);
        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        ));

        assertEquals("error.skill.metadata.compliance.invalid", exception.messageCode());
        assertTrue(String.valueOf(exception.messageArgs()[0]).contains("references/missing.md"));
        verify(skillVersionRepository, never()).save(any(SkillVersion.class));
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void testPublishFromEntries_ShouldAllowPublishAfterWarningConfirmation() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());
        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.warn(List.of("Disallowed file extension: malware.exe")));
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.warn(List.of(
                "SKILL.md line 5 contains a value that looks like a secret or token.")));
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of(),
                true
        );

        assertEquals("1.0.0", result.version().getVersion());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        verify(skillVersionRepository, atLeastOnce()).save(any(SkillVersion.class));
    }

    @Test
    void testPublishFromEntries_ShouldPreserveSettledReviewHistoryWhenReplacingRejectedVersion() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        SkillVersion rejectedVersion = new SkillVersion(1L, "1.0.0", publisherId);
        rejectedVersion.setStatus(SkillVersionStatus.REJECTED);
        setId(rejectedVersion, 8L);
        SkillFile oldFile = new SkillFile(8L, "SKILL.md", (long) skillMdContent.length(), "text/markdown", "abc", "skills/1/8/SKILL.md");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PENDING_REVIEW)).thenReturn(List.of());
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.0.0")).thenReturn(Optional.of(rejectedVersion));
        when(skillFileRepository.findByVersionId(8L)).thenReturn(List.of(oldFile));
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        assertEquals("1.0.0", result.version().getVersion());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        verify(reviewTaskRepository, never()).deleteBySkillVersionIdIn(List.of(8L));
        verify(skillFileRepository).deleteByVersionId(8L);
        verify(skillVersionRepository).delete(rejectedVersion);
        verify(skillVersionRepository, times(2)).flush();
        verify(objectStorageService).deleteObjects(List.of("skills/1/8/SKILL.md", "packages/1/8/bundle.zip"));

        ArgumentCaptor<ReviewTask> reviewTaskCaptor = ArgumentCaptor.forClass(ReviewTask.class);
        verify(reviewTaskRepository).save(reviewTaskCaptor.capture());
        assertEquals(result.version().getId(), reviewTaskCaptor.getValue().getSkillVersionId());
        assertEquals(skill.getId(), reviewTaskCaptor.getValue().getSkillId());
        assertEquals("1.0.0", reviewTaskCaptor.getValue().getSkillVersion());
        assertEquals(publisherId, reviewTaskCaptor.getValue().getSubmittedBy());
    }

    @Test
    void testPublishFromEntries_ShouldRejectReplacementOfYankedVersion() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        SkillVersion yankedVersion = new SkillVersion(1L, "1.0.0", publisherId);
        yankedVersion.setStatus(SkillVersionStatus.YANKED);
        setId(yankedVersion, 8L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.0.0")).thenReturn(Optional.of(yankedVersion));

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () ->
                service.publishFromEntries(
                        namespaceSlug,
                        entries,
                        publisherId,
                        SkillVisibility.PUBLIC,
                        Set.of()
                ));

        assertEquals("error.skill.version.exists", exception.messageCode());
        verify(reviewTaskRepository, never()).deleteBySkillVersionIdIn(anyList());
        verify(skillVersionRepository, never()).delete(any());
        verify(skillFileRepository, never()).deleteByVersionId(any());
    }

    @Test
    void testPublishFromEntries_ShouldDeleteReplacedVersionStorageAfterCommitWhenSynchronizationIsActive() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        SkillVersion draftVersion = new SkillVersion(1L, "1.0.0", publisherId);
        draftVersion.setStatus(SkillVersionStatus.DRAFT);
        setId(draftVersion, 8L);
        SkillFile oldFile = new SkillFile(8L, "SKILL.md", (long) skillMdContent.length(), "text/markdown", "abc", "skills/1/8/SKILL.md");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PENDING_REVIEW)).thenReturn(List.of());
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.0.0")).thenReturn(Optional.of(draftVersion));
        when(skillFileRepository.findByVersionId(8L)).thenReturn(List.of(oldFile));
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        TransactionSynchronizationManager.initSynchronization();

        service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        verify(objectStorageService, never()).deleteObjects(List.of("skills/1/8/SKILL.md"));
        verify(objectStorageService, never()).deleteObject("packages/1/8/bundle.zip");

        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(objectStorageService).deleteObjects(List.of("skills/1/8/SKILL.md", "packages/1/8/bundle.zip"));
    }

    @Test
    void testPublishFromEntries_ShouldRecordCompensationWhenDeferredDeleteFails() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        SkillVersion draftVersion = new SkillVersion(1L, "1.0.0", publisherId);
        draftVersion.setStatus(SkillVersionStatus.DRAFT);
        setId(draftVersion, 8L);
        SkillFile oldFile = new SkillFile(8L, "SKILL.md", (long) skillMdContent.length(), "text/markdown", "abc", "skills/1/8/SKILL.md");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PENDING_REVIEW)).thenReturn(List.of());
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.0.0")).thenReturn(Optional.of(draftVersion));
        when(skillFileRepository.findByVersionId(8L)).thenReturn(List.of(oldFile));
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);
        doThrow(new RuntimeException("s3 down")).when(objectStorageService).deleteObjects(anyList());

        TransactionSynchronizationManager.initSynchronization();

        service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(compensationService).recordFailure(
                eq(1L),
                eq("test-ns"),
                eq("test-skill"),
                eq(List.of("skills/1/8/SKILL.md", "packages/1/8/bundle.zip")),
                contains("s3 down")
        );
    }

    @Test
    void testPublishFromEntries_ShouldFlushDeletedVersionBeforeSavingReplacement() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0-beta\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0-beta", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setLatestVersionId(8L);
        SkillVersion draftVersion = new SkillVersion(1L, "1.0.0-beta", publisherId);
        draftVersion.setStatus(SkillVersionStatus.DRAFT);
        setId(draftVersion, 8L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.0.0-beta")).thenReturn(Optional.of(draftVersion));
        when(skillFileRepository.findByVersionId(8L)).thenReturn(List.of());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        assertNull(skill.getLatestVersionId());
        InOrder inOrder = inOrder(skillRepository, skillVersionRepository);
        inOrder.verify(skillRepository).save(skill);
        inOrder.verify(skillRepository).flush();
        inOrder.verify(skillVersionRepository).delete(draftVersion);
        inOrder.verify(skillVersionRepository).flush();
        inOrder.verify(skillVersionRepository, times(2)).save(any(SkillVersion.class));
        inOrder.verify(skillRepository).save(skill);
    }

    @Test
    void testPublishFromEntries_ShouldSlugifyNameBeforeLookupAndResponse() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: Smoke Skill Two\ndescription: Test\nversion: 0.2.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("Smoke Skill Two", "Test", "0.2.0", "Body", Map.of());

        Skill skill = new Skill(1L, "smoke-skill-two", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 2L);
        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("smoke-skill-two"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("smoke-skill-two"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("0.2.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 20L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        assertEquals("smoke-skill-two", result.slug());
        verify(skillRepository).findByNamespaceIdAndSlug(1L, "smoke-skill-two");
        verify(reviewTaskRepository).save(any(ReviewTask.class));
    }

    @Test
    void testPublishFromEntries_SuperAdminShouldAutoPublish() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: Auto Skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        SkillMetadata metadata = new SkillMetadata("Auto Skill", "Test", "1.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "auto-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("auto-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("auto-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of("SUPER_ADMIN")
        );

        assertEquals(SkillVersionStatus.PUBLISHED, result.version().getStatus());
        assertEquals(Instant.now(CLOCK), result.version().getPublishedAt());
        verify(reviewTaskRepository, never()).save(any(ReviewTask.class));
        verify(skillRepository).save(argThat(savedSkill ->
                savedSkill.getLatestVersionId() != null && savedSkill.getLatestVersionId().equals(10L)));
        var published = ArgumentCaptor.forClass(SkillPublishedEvent.class);
        verify(eventPublisher).publishEvent(published.capture());
        assertEquals(1L, published.getValue().snapshot().namespaceId());
        assertEquals(publisherId, published.getValue().snapshot().actorId());
        assertEquals("user", published.getValue().snapshot().actorType());
        assertEquals("auto_publish", published.getValue().snapshot().source());
        assertNotNull(published.getValue().snapshot().occurredAt());
    }

    @Test
    void testPublishFromEntries_ShouldRejectArchivedSkill() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());
        Skill archivedSkill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        archivedSkill.setStatus(SkillStatus.ARCHIVED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(archivedSkill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(archivedSkill));

        assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        ));
    }

    @Test
    void testPublishFromEntries_ShouldAutoGenerateVersionWhenMissing() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", null, "Body", Map.of());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC)));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC)));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), anyString())).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug, entries, publisherId, SkillVisibility.PUBLIC, Set.of());

        // Version should be auto-generated in format yyyyMMdd.HHmmss using system timezone
        String version = result.version().getVersion();
        assertTrue(version.matches("\\d{8}\\.\\d{6}"), "Version should match format yyyyMMdd.HHmmss");
        assertTrue(version.startsWith("20260318"), "Version should start with date 20260318");
    }

    @Test
    void testPublishFromEntries_NamespaceNotFound() {
        // Arrange
        String namespaceSlug = "nonexistent";
        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.empty());

        // Act & Assert
        assertThrows(DomainBadRequestException.class, () ->
                service.publishFromEntries(namespaceSlug, List.of(), "user-100", SkillVisibility.PUBLIC, Set.of())
        );
    }

    @Test
    void testPublishFromEntries_ShouldRejectFrozenNamespace() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        namespace.setStatus(NamespaceStatus.FROZEN);
        setId(namespace, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));

        assertThrows(DomainBadRequestException.class, () ->
                service.publishFromEntries(namespaceSlug, entries, publisherId, SkillVisibility.PUBLIC, Set.of()));
    }

    @Test
    void testPublishFromEntries_NotAMember() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.empty());

        // Act & Assert
        assertThrows(DomainBadRequestException.class, () ->
                service.publishFromEntries(namespaceSlug, List.of(), publisherId, SkillVisibility.PUBLIC, Set.of())
        );
    }

    @Test
    void testPublishFromEntries_SuperAdminShouldBypassNamespaceMembership() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: Admin Skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        SkillMetadata metadata = new SkillMetadata("Admin Skill", "Test", "1.0.0", "Body", Map.of());
        Skill skill = new Skill(1L, "admin-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("admin-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("admin-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of("SUPER_ADMIN")
        );

        assertEquals(SkillVersionStatus.PUBLISHED, result.version().getStatus());
        verify(namespaceMemberRepository, never()).findByNamespaceIdAndUserId(any(), any());
    }

    @Test
    void testPublishFromEntries_AllowsDescriptionLongerThanPreviousDatabaseLimit() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String longDescription = "x".repeat(513);
        String skillMdContent = "---\nname: Too Long Skill\ndescription: ignored\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("Too Long Skill", longDescription, "1.0.0", "Body", Map.of());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());

        Skill skill = new Skill(namespace.getId(), "too-long-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 10L);
        when(skillRepository.findByNamespaceIdAndSlug(namespace.getId(), "too-long-skill")).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(namespace.getId(), "too-long-skill", publisherId)).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.0.0")).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any())).thenAnswer(invocation -> {
            SkillVersion version = invocation.getArgument(0);
            if (version.getId() == null) {
                setId(version, 20L);
            }
            return version;
        });

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        assertEquals(longDescription, skill.getSummary());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        verify(prePublishValidator).validate(any());
        verify(skillRepository).save(skill);
    }

    @Test
    void testRereleasePublishedVersion_ShouldCloneFilesAndSubmitForReview() throws Exception {
        String publisherId = "user-100";
        Skill skill = new Skill(1L, "demo-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 11L);
        skill.setDisplayName("Demo Skill");
        skill.setSummary("Original summary");
        skill.setLatestVersionId(21L);
        Namespace namespace = new Namespace("global", "Global", "owner");
        setId(namespace, 1L);

        SkillVersion sourceVersion = new SkillVersion(skill.getId(), "1.2.3", publisherId);
        setId(sourceVersion, 21L);
        sourceVersion.setStatus(SkillVersionStatus.PUBLISHED);
        sourceVersion.setParsedMetadataJson("{\"displayNameOverride\":\"原网页标题\",\"shortDescriptionOverride\":\"Custom summary\",\"overviewOverride\":\"# Custom overview\"}");
        sourceVersion.setPublishedAt(Instant.parse("2026-03-15T10:00:00Z"));

        String sourceSkillMd = """
                ---
                name: Demo Skill
                description: Original summary
                version: 1.2.3
                ---
                Hello world
                """;
        byte[] readmeBytes = "# Demo".getBytes(StandardCharsets.UTF_8);

        SkillFile skillMdFile = new SkillFile(sourceVersion.getId(), "SKILL.md", (long) sourceSkillMd.getBytes(StandardCharsets.UTF_8).length, "text/markdown", "hash1", "skills/11/21/SKILL.md");
        SkillFile readmeFile = new SkillFile(sourceVersion.getId(), "README.md", (long) readmeBytes.length, "text/markdown", "hash2", "skills/11/21/README.md");

        SkillMetadata rereleaseMetadata = new SkillMetadata(
                "Demo Skill",
                "Original summary",
                "1.2.4",
                "Hello world",
                Map.of("name", "Demo Skill", "description", "Original summary", "version", "1.2.4"));

        when(skillRepository.findById(skill.getId())).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(skill.getNamespaceId())).thenReturn(Optional.of(namespace));
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.3")).thenReturn(Optional.of(sourceVersion));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.4")).thenReturn(Optional.empty());
        when(skillFileRepository.findByVersionId(sourceVersion.getId())).thenReturn(List.of(skillMdFile, readmeFile));
        when(objectStorageService.getObject(skillMdFile.getStorageKey())).thenReturn(new java.io.ByteArrayInputStream(sourceSkillMd.getBytes(StandardCharsets.UTF_8)));
        when(objectStorageService.getObject(readmeFile.getStorageKey())).thenReturn(new java.io.ByteArrayInputStream(readmeBytes));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(1L, "demo-skill", publisherId))
                .thenReturn(Optional.of(skill));
        when(skillPackageValidator.validate(anyList())).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(rereleaseMetadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 30L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.rereleasePublishedVersion(
                skill.getId(),
                "1.2.3",
                "1.2.4",
                publisherId,
                Map.of(skill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.OWNER),
                false
        );

        assertEquals("1.2.4", result.version().getVersion());
        assertEquals("原网页标题", objectMapper.readTree(result.version().getParsedMetadataJson()).path("displayNameOverride").asText());
        assertEquals("Custom summary", objectMapper.readTree(result.version().getParsedMetadataJson()).path("shortDescriptionOverride").asText());
        assertEquals("# Custom overview", objectMapper.readTree(result.version().getParsedMetadataJson()).path("overviewOverride").asText());
        assertEquals("Original summary", skill.getSummary(), "Pending rerelease must not change the public summary");
        // Rerelease for PUBLIC skill should go to PENDING_REVIEW (respecting visibility rules)
        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        // Review task should be created for PUBLIC skill
        verify(reviewTaskRepository).save(any());
        verify(eventPublisher, never()).publishEvent(any(SkillPublishedEvent.class));
        verify(skillPackageValidator).validate(argThat(entries ->
                entries.size() == 2
                        && entries.stream().anyMatch(entry ->
                        entry.path().equals("SKILL.md")
                                && new String(entry.content(), StandardCharsets.UTF_8).contains("version: 1.2.4"))));
        verify(prePublishValidator).validate(any());
    }

    @Test
    void testRereleasePublishedVersion_ShouldRejectDuplicateTargetVersion() throws Exception {
        String publisherId = "user-100";
        Skill skill = new Skill(1L, "demo-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 11L);
        SkillVersion sourceVersion = new SkillVersion(skill.getId(), "1.2.3", publisherId);
        setId(sourceVersion, 21L);
        sourceVersion.setStatus(SkillVersionStatus.PUBLISHED);
        SkillVersion existingTarget = new SkillVersion(skill.getId(), "1.2.4", publisherId);
        setId(existingTarget, 22L);

        when(skillRepository.findById(skill.getId())).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.3")).thenReturn(Optional.of(sourceVersion));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.4")).thenReturn(Optional.of(existingTarget));

        assertThrows(DomainBadRequestException.class, () -> service.rereleasePublishedVersion(
                skill.getId(),
                "1.2.3",
                "1.2.4",
                publisherId,
                Map.of(skill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.OWNER),
                false
        ));
    }

    @Test
    void testRereleasePublishedVersion_PrivateSkill_ShouldGoToUploaded() throws Exception {
        String publisherId = "user-100";
        Skill skill = new Skill(1L, "demo-skill", publisherId, SkillVisibility.PRIVATE);
        setId(skill, 11L);
        skill.setDisplayName("Demo Skill");
        skill.setSummary("Original summary");
        Namespace namespace = new Namespace("global", "Global", "owner");
        setId(namespace, 1L);

        SkillVersion sourceVersion = new SkillVersion(skill.getId(), "1.2.3", publisherId);
        setId(sourceVersion, 21L);
        sourceVersion.setStatus(SkillVersionStatus.PUBLISHED);
        sourceVersion.setPublishedAt(Instant.parse("2026-03-15T10:00:00Z"));

        String sourceSkillMd = """
                ---
                name: Demo Skill
                description: Original summary
                version: 1.2.3
                ---
                Hello world
                """;

        SkillFile skillMdFile = new SkillFile(sourceVersion.getId(), "SKILL.md", (long) sourceSkillMd.getBytes(StandardCharsets.UTF_8).length, "text/markdown", "hash1", "skills/11/21/SKILL.md");

        SkillMetadata rereleaseMetadata = new SkillMetadata(
                "Demo Skill",
                "Original summary",
                "1.2.4",
                "Hello world",
                Map.of("name", "Demo Skill", "description", "Original summary", "version", "1.2.4"));

        when(skillRepository.findById(skill.getId())).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(skill.getNamespaceId())).thenReturn(Optional.of(namespace));
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.3")).thenReturn(Optional.of(sourceVersion));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.4")).thenReturn(Optional.empty());
        when(skillFileRepository.findByVersionId(sourceVersion.getId())).thenReturn(List.of(skillMdFile));
        when(objectStorageService.getObject(skillMdFile.getStorageKey())).thenReturn(new java.io.ByteArrayInputStream(sourceSkillMd.getBytes(StandardCharsets.UTF_8)));
        when(skillPackageValidator.validate(anyList())).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(rereleaseMetadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 30L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.rereleasePublishedVersion(
                skill.getId(),
                "1.2.3",
                "1.2.4",
                publisherId,
                Map.of(skill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.OWNER),
                false
        );

        assertEquals("1.2.4", result.version().getVersion());
        // Rerelease for PRIVATE skill should go to UPLOADED status
        assertEquals(SkillVersionStatus.UPLOADED, result.version().getStatus());
        // No review task for PRIVATE skill
        verify(reviewTaskRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(SkillPublishedEvent.class));
        // latestVersionId should be updated for PRIVATE skill
        assertEquals(30L, skill.getLatestVersionId());
    }

    @Test
    void testRereleasePublishedVersion_ShouldRequireConfirmationWhenWarningsExist() throws Exception {
        String publisherId = "user-100";
        Skill skill = new Skill(1L, "demo-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 11L);
        skill.setDisplayName("Demo Skill");
        skill.setSummary("Original summary");
        Namespace namespace = new Namespace("global", "Global", "owner");
        setId(namespace, 1L);

        SkillVersion sourceVersion = new SkillVersion(skill.getId(), "1.2.3", publisherId);
        setId(sourceVersion, 21L);
        sourceVersion.setStatus(SkillVersionStatus.PUBLISHED);
        sourceVersion.setPublishedAt(Instant.parse("2026-03-15T10:00:00Z"));

        String sourceSkillMd = "---\nname: Demo Skill\ndescription: Original summary\nversion: 1.2.3\n---\nHello world";
        SkillFile skillMdFile = new SkillFile(sourceVersion.getId(), "SKILL.md", (long) sourceSkillMd.getBytes(StandardCharsets.UTF_8).length, "text/markdown", "hash1", "skills/11/21/SKILL.md");
        SkillMetadata rereleaseMetadata = new SkillMetadata(
                "Demo Skill", "Original summary", "1.2.4", "Hello world",
                Map.of("name", "Demo Skill", "description", "Original summary", "version", "1.2.4"));

        when(skillRepository.findById(skill.getId())).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(skill.getNamespaceId())).thenReturn(Optional.of(namespace));
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.3")).thenReturn(Optional.of(sourceVersion));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.4")).thenReturn(Optional.empty());
        when(skillFileRepository.findByVersionId(sourceVersion.getId())).thenReturn(List.of(skillMdFile));
        when(objectStorageService.getObject(skillMdFile.getStorageKey())).thenReturn(new java.io.ByteArrayInputStream(sourceSkillMd.getBytes(StandardCharsets.UTF_8)));
        when(skillPackageValidator.validate(anyList())).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(rereleaseMetadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.warn(List.of(
                "SKILL.md line 5 contains a value that looks like a secret or token.")));

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.rereleasePublishedVersion(
                skill.getId(), "1.2.3", "1.2.4", publisherId,
                Map.of(skill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.OWNER),
                false
        ));

        assertEquals("error.skill.publish.precheck.confirmRequired", exception.messageCode());
        assertTrue(String.valueOf(exception.messageArgs()[0]).contains("looks like a secret or token"));
        verify(skillVersionRepository, never()).save(any(SkillVersion.class));
    }

    @Test
    void testRereleasePublishedVersion_ShouldSucceedWhenWarningsConfirmed() throws Exception {
        String publisherId = "user-100";
        Skill skill = new Skill(1L, "demo-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 11L);
        skill.setDisplayName("Demo Skill");
        skill.setSummary("Original summary");
        Namespace namespace = new Namespace("global", "Global", "owner");
        setId(namespace, 1L);

        SkillVersion sourceVersion = new SkillVersion(skill.getId(), "1.2.3", publisherId);
        setId(sourceVersion, 21L);
        sourceVersion.setStatus(SkillVersionStatus.PUBLISHED);
        sourceVersion.setPublishedAt(Instant.parse("2026-03-15T10:00:00Z"));

        String sourceSkillMd = "---\nname: Demo Skill\ndescription: Original summary\nversion: 1.2.3\n---\nHello world";
        SkillFile skillMdFile = new SkillFile(sourceVersion.getId(), "SKILL.md", (long) sourceSkillMd.getBytes(StandardCharsets.UTF_8).length, "text/markdown", "hash1", "skills/11/21/SKILL.md");
        SkillMetadata rereleaseMetadata = new SkillMetadata(
                "Demo Skill", "Original summary", "1.2.4", "Hello world",
                Map.of("name", "Demo Skill", "description", "Original summary", "version", "1.2.4"));

        when(skillRepository.findById(skill.getId())).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(skill.getNamespaceId())).thenReturn(Optional.of(namespace));
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.3")).thenReturn(Optional.of(sourceVersion));
        when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), "1.2.4")).thenReturn(Optional.empty());
        when(skillFileRepository.findByVersionId(sourceVersion.getId())).thenReturn(List.of(skillMdFile));
        when(objectStorageService.getObject(skillMdFile.getStorageKey())).thenReturn(new java.io.ByteArrayInputStream(sourceSkillMd.getBytes(StandardCharsets.UTF_8)));
        when(skillPackageValidator.validate(anyList())).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(rereleaseMetadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.warn(List.of(
                "SKILL.md line 5 contains a value that looks like a secret or token.")));
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) { setId(saved, 30L); }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        SkillPublishService.PublishResult result = service.rereleasePublishedVersion(
                skill.getId(), "1.2.3", "1.2.4", publisherId,
                Map.of(skill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.OWNER),
                true  // confirmWarnings = true → should bypass warning and succeed
        );

        assertEquals("1.2.4", result.version().getVersion());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        verify(skillVersionRepository, atLeastOnce()).save(any(SkillVersion.class));
    }

    @Test
    void testPublishFromEntries_ShouldRejectWhenOtherOwnerHasPublishedSkill() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-200";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        // Existing skill owned by another user with a published version
        Skill existingSkill = new Skill(1L, "test-skill", "user-100", SkillVisibility.PUBLIC);
        setId(existingSkill, 1L);
        SkillVersion publishedVersion = new SkillVersion(1L, "0.1.0", "user-100");
        publishedVersion.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(existingSkill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of(publishedVersion));

        assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug, entries, publisherId, SkillVisibility.PUBLIC, Set.of()
        ));
    }

    @Test
    void testPublishFromEntries_ShouldRejectWithPrivateConflictWhenOtherOwnerHasPrivatePublishedSkill() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-200";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        Skill existingSkill = new Skill(1L, "test-skill", "user-100", SkillVisibility.PRIVATE);
        setId(existingSkill, 1L);
        SkillVersion publishedVersion = new SkillVersion(1L, "0.1.0", "user-100");
        publishedVersion.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(existingSkill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of(publishedVersion));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug, entries, publisherId, SkillVisibility.PRIVATE, Set.of()
        ));
        assertEquals("error.skill.publish.nameConflict.private", ex.messageCode());
    }

    @Test
    void testPublishFromEntries_ShouldAllowWhenOtherOwnerHasNonPublishedSkill() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-200";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        // Existing skill owned by another user with NO published version
        Skill existingSkill = new Skill(1L, "test-skill", "user-100", SkillVisibility.PUBLIC);
        setId(existingSkill, 1L);

        Skill newSkill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(newSkill, 2L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(existingSkill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of());
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.empty());
        when(skillRepository.save(any(Skill.class))).thenReturn(newSkill);
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) setId(saved, 10L);
            return saved;
        });

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug, entries, publisherId, SkillVisibility.PUBLIC, Set.of()
        );

        assertNotNull(result);
        assertEquals("test-skill", result.slug());
    }

    @Test
    void testPublishFromEntries_ShouldAutoWithdrawPendingVersions() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 2.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "2.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        // Existing pending version
        SkillVersion pendingV1 = new SkillVersion(1L, "1.0.0", publisherId);
        pendingV1.setStatus(SkillVersionStatus.PENDING_REVIEW);
        setId(pendingV1, 5L);
        ReviewTask pendingTask = new ReviewTask(5L, 1L, publisherId);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PENDING_REVIEW)).thenReturn(List.of(pendingV1));
        when(reviewTaskRepository.findBySkillVersionIdAndStatus(5L, com.iflytek.skillhub.domain.review.ReviewTaskStatus.PENDING))
                .thenReturn(Optional.of(pendingTask));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("2.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) setId(saved, 10L);
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        service.publishFromEntries(namespaceSlug, entries, publisherId, SkillVisibility.PUBLIC, Set.of());

        // Verify pending version was withdrawn to UPLOADED (not DRAFT, so it remains visible)
        assertEquals(SkillVersionStatus.UPLOADED, pendingV1.getStatus());
        verify(reviewTaskRepository).delete(pendingTask);
        verify(skillVersionRepository).save(pendingV1);
    }

    @Test
    void testPublishFromEntries_ShouldDeferVisibilityChangeUntilApproval() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 2.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "2.0.0", "Body", Map.of());

        // Skill was created with PRIVATE visibility
        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PRIVATE);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("2.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 20L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);

        // Act — submit with PUBLIC visibility on an existing PRIVATE skill
        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        // Assert — current published visibility stays unchanged until approval
        assertEquals(SkillVisibility.PRIVATE, skill.getVisibility());
        assertEquals(SkillVisibility.PUBLIC, result.version().getRequestedVisibility());
    }

    @Test
    void testSkillVersionStatus_ShouldSupportScanningLifecycleStates() {
        assertEquals(SkillVersionStatus.SCANNING, SkillVersionStatus.valueOf("SCANNING"));
        assertEquals(SkillVersionStatus.SCAN_FAILED, SkillVersionStatus.valueOf("SCAN_FAILED"));
    }

    @Test
    void testPublishFromEntries_PublicWhenScannerDisabled_ShouldRejectBeforeSideEffects() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        PublishFixture fixture = stubValidPublishInputs(namespaceSlug, publisherId, "test-skill", "test-skill", "1.0.0", true);
        when(securityScanService.isEnabled()).thenReturn(false);

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug,
                fixture.entries(),
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        ));

        assertEquals("error.security.scanner.required", exception.messageCode());
        verify(skillRepository, never()).findByNamespaceIdAndSlug(anyLong(), anyString());
        verify(skillRepository, never()).save(any(Skill.class));
        verify(skillVersionRepository, never()).save(any(SkillVersion.class));
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
        verify(reviewTaskRepository, never()).save(any(ReviewTask.class));
    }

    @Test
    void testPublishFromEntries_NamespaceOnlyWhenScannerDisabled_ShouldRejectBeforeSideEffects() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        PublishFixture fixture = stubValidPublishInputs(namespaceSlug, publisherId, "team-skill", "team-skill", "1.0.0", true);
        when(securityScanService.isEnabled()).thenReturn(false);

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug,
                fixture.entries(),
                publisherId,
                SkillVisibility.NAMESPACE_ONLY,
                Set.of()
        ));

        assertEquals("error.security.scanner.required", exception.messageCode());
        verify(skillRepository, never()).findByNamespaceIdAndSlug(anyLong(), anyString());
        verify(skillRepository, never()).save(any(Skill.class));
        verify(skillVersionRepository, never()).save(any(SkillVersion.class));
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
        verify(reviewTaskRepository, never()).save(any(ReviewTask.class));
    }

    @Test
    void testPublishFromEntries_PrivateWhenScannerDisabled_ShouldAllowUploadWithoutScan() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        PublishFixture fixture = stubValidPublishInputs(namespaceSlug, publisherId, "private-skill", "private-skill", "1.0.0", true);
        when(securityScanService.isEnabled()).thenReturn(false);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                fixture.entries(),
                publisherId,
                SkillVisibility.PRIVATE,
                Set.of()
        );

        assertEquals(SkillVersionStatus.UPLOADED, result.version().getStatus());
        verify(securityScanService, never()).triggerScan(anyLong(), anyList(), anyString());
        verify(reviewTaskRepository, never()).save(any(ReviewTask.class));
    }

    @Test
    void testPublishFromEntries_SuperAdminPublicWhenScannerDisabled_ShouldStillRejectBeforeAutoPublish() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "admin-user";
        PublishFixture fixture = stubValidPublishInputs(namespaceSlug, publisherId, "admin-skill", "admin-skill", "1.0.0", false);
        when(securityScanService.isEnabled()).thenReturn(false);

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug,
                fixture.entries(),
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of("SUPER_ADMIN")
        ));

        assertEquals("error.security.scanner.required", exception.messageCode());
        verify(skillVersionRepository, never()).save(any(SkillVersion.class));
        verify(eventPublisher, never()).publishEvent(any(SkillPublishedEvent.class));
    }

    @Test
    void testValidateOnly_PublicWhenScannerDisabled_ShouldReturnScannerRequiredError() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        List<PackageEntry> entries = skillEntries("test-skill", "1.0.0");
        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());
        when(securityScanService.isEnabled()).thenReturn(false);
        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());

        SkillPublishService.DryRunResult result = service.validateOnly(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        assertFalse(result.valid());
        assertTrue(result.errors().contains("error.security.scanner.required"));
    }

    @Test
    void testPublishFromEntries_WhenScannerEnabled_ShouldCreateReviewTaskAndTriggerScan() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        PackageEntry file1 = new PackageEntry("file1.txt", "content".getBytes(), 7, "text/plain");
        List<PackageEntry> entries = List.of(skillMd, file1);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());
        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);
        when(securityScanService.isEnabled()).thenReturn(true);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of()
        );

        assertNotNull(result);
        verify(reviewTaskRepository).save(any(ReviewTask.class));
        verify(securityScanService).triggerScan(eq(10L), anyList(), eq(publisherId));
    }

    @Test
    void testPublishFromEntries_SuperAdmin_WhenScannerEnabled_ShouldTriggerScan() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "admin-user";
        String skillMdContent = "---\nname: admin-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        SkillMetadata metadata = new SkillMetadata("admin-skill", "Test", "1.0.0", "Body", Map.of());
        Skill skill = new Skill(1L, "admin-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("admin-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("admin-skill"), eq(publisherId))).thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        when(skillRepository.save(any())).thenReturn(skill);
        when(securityScanService.isEnabled()).thenReturn(true);

        SkillPublishService.PublishResult result = service.publishFromEntries(
                namespaceSlug,
                entries,
                publisherId,
                SkillVisibility.PUBLIC,
                Set.of("SUPER_ADMIN")
        );

        assertEquals(SkillVersionStatus.PUBLISHED, result.version().getStatus());
        verify(securityScanService).triggerScan(eq(10L), anyList(), eq(publisherId));
        verify(reviewTaskRepository, never()).save(any(ReviewTask.class));
    }

    @Test
    void publishBundleMember_existingSkillAsNamespaceAdmin_isBoundAndNonDestructive() throws Exception {
        String actorId = "namespace-admin";
        List<PackageEntry> entries = skillEntries("test-skill", "2.0.0");
        Namespace namespace = new Namespace("test-ns", "Test NS", "owner");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "test-skill", "another-owner", SkillVisibility.PUBLIC);
        setId(skill, 21L);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "2.0.0", "Body", Map.of());

        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, actorId))
                .thenReturn(Optional.of(mock(NamespaceMember.class)));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(1L, "test-skill")).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(21L, "2.0.0")).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) setId(saved, 31L);
            return saved;
        });
        when(skillRepository.save(skill)).thenReturn(skill);

        SkillPublishService.PublishResult result = service.publishBundleMemberFromEntries(
                "test-ns", 21L, "test-skill", "2.0.0", entries,
                entries.stream().collect(java.util.stream.Collectors.toMap(
                        PackageEntry::path, entry -> sha256(entry.content()))), actorId,
                SkillVisibility.PUBLIC, Map.of(1L, NamespaceRole.ADMIN), Set.of(), true);

        assertEquals(21L, result.skillId());
        assertEquals(31L, result.version().getId());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        verify(reviewTaskRepository, never()).delete(any());
        ArgumentCaptor<List<SkillFile>> savedFiles = ArgumentCaptor.forClass(List.class);
        verify(skillFileRepository).saveAll(savedFiles.capture());
        assertTrue(savedFiles.getValue().stream().allMatch(file -> entries.stream()
                .filter(entry -> entry.path().equals(file.getFilePath()))
                .anyMatch(entry -> sha256(entry.content()).equals(file.getSha256()))));
    }

    @Test
    void publishBundleMember_rejectsStagedContentWhoseShaChangedBeforeStorageWrites() throws Exception {
        String actorId = "namespace-admin";
        List<PackageEntry> entries = skillEntries("test-skill", "2.0.0");
        Namespace namespace = new Namespace("test-ns", "Test NS", "owner");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "test-skill", "another-owner", SkillVisibility.PUBLIC);
        setId(skill, 21L);

        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, actorId))
                .thenReturn(Optional.of(mock(NamespaceMember.class)));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(
                new SkillMetadata("test-skill", "Test", "2.0.0", "Body", Map.of()));
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(1L, "test-skill")).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(21L, "2.0.0")).thenReturn(Optional.empty());
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) setId(saved, 31L);
            return saved;
        });

        Map<String, String> wrongHashes = entryHashes(entries);
        wrongHashes.put(entries.getLast().path(), "0".repeat(64));
        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class,
                () -> service.publishBundleMemberFromEntries(
                        "test-ns", 21L, "test-skill", "2.0.0", entries, wrongHashes, actorId,
                        SkillVisibility.PUBLIC, Map.of(1L, NamespaceRole.ADMIN), Set.of(), true));

        assertEquals("error.suite.bundle.member.stateChanged", exception.messageCode());
        verify(skillFileRepository, never()).saveAll(anyList());
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void publishBundleMember_rejectsIncompleteStagedHashBindingBeforeVersionWrites() throws Exception {
        String actorId = "namespace-admin";
        List<PackageEntry> entries = skillEntries("test-skill", "2.0.0");
        Namespace namespace = new Namespace("test-ns", "Test NS", "owner");
        setId(namespace, 1L);

        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, actorId))
                .thenReturn(Optional.of(mock(NamespaceMember.class)));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(
                new SkillMetadata("test-skill", "Test", "2.0.0", "Body", Map.of()));

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class,
                () -> service.publishBundleMemberFromEntries(
                        "test-ns", 21L, "test-skill", "2.0.0", entries,
                        Map.of("SKILL.md", sha256(entries.getFirst().content())), actorId,
                        SkillVisibility.PUBLIC, Map.of(1L, NamespaceRole.ADMIN), Set.of(), true));

        assertEquals("error.suite.bundle.member.stateChanged", exception.messageCode());
        verify(skillVersionRepository, never()).save(any());
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void publishBundleMember_removedNamespaceMemberUsesRetryableAuthorizationError() throws Exception {
        String actorId = "removed-member";
        List<PackageEntry> entries = skillEntries("test-skill", "2.0.0");
        Namespace namespace = new Namespace("test-ns", "Test NS", "owner");
        setId(namespace, 1L);

        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, actorId))
                .thenReturn(Optional.empty());

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class,
                () -> service.publishBundleMemberFromEntries(
                        "test-ns", 21L, "test-skill", "2.0.0", entries, entryHashes(entries), actorId,
                        SkillVisibility.PUBLIC, Map.of(), Set.of(), true));

        assertEquals("error.skill.publish.publisher.notMember", exception.messageCode());
        verify(skillVersionRepository, never()).save(any());
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void publishBundleMember_pendingReviewAppeared_doesNotWithdrawOrWrite() throws Exception {
        String actorId = "owner";
        List<PackageEntry> entries = skillEntries("test-skill", "2.0.0");
        Namespace namespace = new Namespace("test-ns", "Test NS", actorId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "test-skill", actorId, SkillVisibility.PUBLIC);
        setId(skill, 21L);
        SkillVersion pending = new SkillVersion(21L, "1.5.0", actorId);
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);

        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, actorId))
                .thenReturn(Optional.of(mock(NamespaceMember.class)));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(
                new SkillMetadata("test-skill", "Test", "2.0.0", "Body", Map.of()));
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(1L, "test-skill")).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(21L, SkillVersionStatus.PENDING_REVIEW))
                .thenReturn(List.of(pending));

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class,
                () -> service.publishBundleMemberFromEntries(
                        "test-ns", 21L, "test-skill", "2.0.0", entries, entryHashes(entries), actorId,
                        SkillVisibility.PUBLIC, Map.of(1L, NamespaceRole.MEMBER), Set.of(), true));

        assertEquals("error.suite.bundle.member.stateChanged", exception.messageCode());
        assertEquals(SkillVersionStatus.PENDING_REVIEW, pending.getStatus());
        verify(reviewTaskRepository, never()).delete(any());
        verify(skillVersionRepository, never()).save(any());
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void publishBundleMember_targetVersionAppeared_doesNotReplaceArtifacts() throws Exception {
        String actorId = "owner";
        List<PackageEntry> entries = skillEntries("test-skill", "2.0.0");
        Namespace namespace = new Namespace("test-ns", "Test NS", actorId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "test-skill", actorId, SkillVisibility.PUBLIC);
        setId(skill, 21L);
        SkillVersion existing = new SkillVersion(21L, "2.0.0", actorId);
        existing.setStatus(SkillVersionStatus.UPLOADED);

        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, actorId))
                .thenReturn(Optional.of(mock(NamespaceMember.class)));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(
                new SkillMetadata("test-skill", "Test", "2.0.0", "Body", Map.of()));
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(1L, "test-skill")).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(21L, "2.0.0"))
                .thenReturn(Optional.of(existing));

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class,
                () -> service.publishBundleMemberFromEntries(
                        "test-ns", 21L, "test-skill", "2.0.0", entries, entryHashes(entries), actorId,
                        SkillVisibility.PUBLIC, Map.of(1L, NamespaceRole.MEMBER), Set.of(), true));

        assertEquals("error.suite.bundle.member.stateChanged", exception.messageCode());
        verify(skillFileRepository, never()).deleteByVersionId(anyLong());
        verify(skillVersionRepository, never()).delete(any());
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void publishBundleMember_newSkillCoordinateAppeared_doesNotCreateDuplicateOwnerRecord() throws Exception {
        String actorId = "publisher";
        List<PackageEntry> entries = skillEntries("test-skill", "1.0.0");
        Namespace namespace = new Namespace("test-ns", "Test NS", actorId);
        setId(namespace, 1L);
        Skill concurrent = new Skill(1L, "test-skill", "other-owner", SkillVisibility.PUBLIC);
        setId(concurrent, 22L);

        when(namespaceRepository.findBySlug("test-ns")).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, actorId))
                .thenReturn(Optional.of(mock(NamespaceMember.class)));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(
                new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of()));
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(1L, "test-skill")).thenReturn(List.of(concurrent));
        when(skillVersionRepository.findBySkillIdAndStatus(22L, SkillVersionStatus.PUBLISHED))
                .thenReturn(List.of());

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class,
                () -> service.publishBundleMemberFromEntries(
                        "test-ns", null, "test-skill", "1.0.0", entries, entryHashes(entries), actorId,
                        SkillVisibility.PUBLIC, Map.of(1L, NamespaceRole.MEMBER), Set.of(), true));

        assertEquals("error.suite.bundle.member.stateChanged", exception.messageCode());
        verify(skillRepository, never()).save(any());
        verify(skillVersionRepository, never()).save(any());
    }

    @Test
    void publishesDisplayNameWithoutChangingSlugOrVersionMetadataName() throws Exception {
        PublishFixture fixture = stubValidPublishInputs("test-ns", "user-100", "test-skill", "test-skill", "1.0.0", false);
        when(skillMetadataParser.parse(anyString())).thenReturn(new SkillMetadata(
                "test-skill", "Test", "1.0.0", "Body",
                Map.of("metadata", Map.of("display-name", "示例技能"))));

        SkillPublishService.PublishResult result = service.publishFromEntries(
                "test-ns", fixture.entries(), "user-100", SkillVisibility.PUBLIC, Set.of("SUPER_ADMIN"));

        assertEquals("test-skill", result.slug());
        ArgumentCaptor<Skill> saved = ArgumentCaptor.forClass(Skill.class);
        verify(skillRepository).save(saved.capture());
        assertEquals("示例技能", saved.getValue().getDisplayName());
        JsonNode snapshot = objectMapper.readTree(result.version().getParsedMetadataJson());
        assertEquals("test-skill", snapshot.path("name").asText());
        assertEquals("示例技能", snapshot.path("frontmatter").path("metadata").path("display-name").asText());
    }

    @Test
    void portalOverrideLivesInVersionAndNeverRewritesStoredSkillMd() throws Exception {
        PublishFixture fixture = stubValidPublishInputs("test-ns", "user-100", "test-skill", "test-skill", "1.0.0", false);
        when(skillMetadataParser.parse(anyString())).thenReturn(new SkillMetadata(
                "test-skill", "Test", "1.0.0", "Body", Map.of("metadata", Map.of("display-name", "包内标题"))));
        java.util.Map<String, byte[]> stored = new java.util.HashMap<>();
        doAnswer(invocation -> {
            stored.put(invocation.getArgument(0), ((java.io.InputStream) invocation.getArgument(1)).readAllBytes());
            return null;
        }).when(objectStorageService).putObject(anyString(), any(java.io.InputStream.class), anyLong(), anyString());

        var result = service.publishFromEntries("test-ns", fixture.entries(), "user-100",
                SkillVisibility.PUBLIC, Set.of("SUPER_ADMIN"), false, "  网页标题  ");
        SkillMetadata snapshot = objectMapper.readerFor(SkillMetadata.class)
                .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .readValue(result.version().getParsedMetadataJson());
        assertEquals("网页标题", snapshot.displayName());
        assertEquals("test-skill", result.slug());
        assertEquals("包内标题", ((Map<?, ?>) snapshot.frontmatter().get("metadata")).get("display-name"));
        byte[] original = fixture.entries().getFirst().content();
        assertArrayEquals(original, stored.entrySet().stream().filter(entry -> entry.getKey().endsWith("/SKILL.md"))
                .findFirst().orElseThrow().getValue());
    }

    @Test
    void pendingUpdateKeepsPublishedDisplayNameAndSummary() throws Exception {
        PublishFixture fixture = stubValidPublishInputs("test-ns", "user-100", "test-skill", "test-skill", "2.0.0", true);
        Skill skill = skillRepository.findByNamespaceIdAndSlugAndOwnerId(1L, "test-skill", "user-100").orElseThrow();
        skill.setLatestVersionId(9L);
        skill.setDisplayName("已审核的标题");
        skill.setSummary("Published summary");
        when(skillMetadataParser.parse(anyString())).thenReturn(new SkillMetadata(
                "test-skill", "Pending summary", "2.0.0", "Body",
                Map.of("metadata", Map.of("display-name", "待审核的标题"))));

        SkillPublishService.PublishResult result = service.publishFromEntries(
                "test-ns", fixture.entries(), "user-100", SkillVisibility.PUBLIC, Set.of());

        assertEquals(SkillVersionStatus.PENDING_REVIEW, result.version().getStatus());
        assertEquals("已审核的标题", skill.getDisplayName());
        assertEquals("Published summary", skill.getSummary());
        assertEquals(9L, skill.getLatestVersionId());
    }

    private record PublishFixture(List<PackageEntry> entries) {
    }

    private Map<String, String> entryHashes(List<PackageEntry> entries) {
        return entries.stream().collect(java.util.stream.Collectors.toMap(
                PackageEntry::path, entry -> sha256(entry.content())));
    }

    private PublishFixture stubValidPublishInputs(
            String namespaceSlug,
            String publisherId,
            String skillName,
            String skillSlug,
            String version,
            boolean stubMembership) throws Exception {
        List<PackageEntry> entries = skillEntries(skillName, version);
        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        SkillMetadata metadata = new SkillMetadata(skillName, "Test", version, "Body", Map.of());
        Skill skill = new Skill(namespace.getId(), skillSlug, publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        if (stubMembership) {
            NamespaceMember member = mock(NamespaceMember.class);
            when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        }
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(anyString())).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        lenient().when(skillRepository.findByNamespaceIdAndSlug(namespace.getId(), skillSlug)).thenReturn(List.of(skill));
        lenient().when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(namespace.getId(), skillSlug, publisherId)).thenReturn(Optional.of(skill));
        lenient().when(skillVersionRepository.findBySkillIdAndVersion(skill.getId(), version)).thenReturn(Optional.empty());
        lenient().when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> {
            SkillVersion saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                setId(saved, 10L);
            }
            return saved;
        });
        lenient().when(skillRepository.save(any(Skill.class))).thenReturn(skill);
        return new PublishFixture(entries);
    }

    private List<PackageEntry> skillEntries(String skillName, String version) {
        String skillMdContent = "---\nname: " + skillName + "\ndescription: Test\nversion: " + version + "\n---\nBody";
        PackageEntry skillMd = new PackageEntry(
                "SKILL.md",
                skillMdContent.getBytes(StandardCharsets.UTF_8),
                skillMdContent.getBytes(StandardCharsets.UTF_8).length,
                "text/markdown");
        PackageEntry readme = new PackageEntry("README.md", "content".getBytes(StandardCharsets.UTF_8), 7, "text/markdown");
        return List.of(skillMd, readme);
    }

    private String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Test
    void testPublishFromEntries_concurrentSkillInsertReturnsBusinessConflict() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        // No other owner's skill blocks the name, and this owner has none yet either.
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of());
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId)))
                .thenReturn(Optional.empty());
        // A concurrent publish inserts the same (namespace, slug, owner) coordinate first and wins the race.
        when(skillRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        doThrow(new DataIntegrityViolationException("duplicate key")).when(skillRepository).flush();

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug, entries, publisherId, SkillVisibility.PUBLIC, Set.of()));

        assertEquals("error.skill.publish.concurrentConflict", exception.messageCode());
        assertEquals("test-skill", String.valueOf(exception.messageArgs()[0]));
        verify(skillRepository).flush();
        verify(skillVersionRepository, never()).save(any(SkillVersion.class));
    }

    @Test
    void testPublishFromEntries_concurrentVersionInsertReturnsBusinessConflict() throws Exception {
        String namespaceSlug = "test-ns";
        String publisherId = "user-100";
        String skillMdContent = "---\nname: test-skill\ndescription: Test\nversion: 1.0.0\n---\nBody";

        PackageEntry skillMd = new PackageEntry("SKILL.md", skillMdContent.getBytes(), skillMdContent.length(), "text/markdown");
        List<PackageEntry> entries = List.of(skillMd);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        NamespaceMember member = mock(NamespaceMember.class);
        SkillMetadata metadata = new SkillMetadata("test-skill", "Test", "1.0.0", "Body", Map.of());

        Skill skill = new Skill(1L, "test-skill", publisherId, SkillVisibility.PUBLIC);
        setId(skill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(any(), eq(publisherId))).thenReturn(Optional.of(member));
        when(skillPackageValidator.validate(entries)).thenReturn(ValidationResult.pass());
        when(skillMetadataParser.parse(skillMdContent)).thenReturn(metadata);
        when(prePublishValidator.validate(any())).thenReturn(ValidationResult.pass());
        when(skillRepository.findByNamespaceIdAndSlug(any(), eq("test-skill"))).thenReturn(List.of(skill));
        when(skillRepository.findByNamespaceIdAndSlugAndOwnerId(any(), eq("test-skill"), eq(publisherId)))
                .thenReturn(Optional.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(any(), eq("1.0.0"))).thenReturn(Optional.empty());
        // A concurrent publish inserts the same (skillId, version) coordinate first and wins the race.
        when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(invocation -> invocation.getArgument(0));
        doThrow(new DataIntegrityViolationException("duplicate key")).when(skillVersionRepository).flush();

        DomainBadRequestException exception = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                namespaceSlug, entries, publisherId, SkillVisibility.PUBLIC, Set.of()));

        assertEquals("error.skill.publish.concurrentConflict", exception.messageCode());
        verify(skillVersionRepository).flush();
        // Nothing should be uploaded to object storage once the coordinate race is lost.
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    private void setId(Object entity, Long id) throws Exception {
        Field idField = entity.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, id);
    }

    @Test
    void publishFromEntries_SelectedSkillIdUpdatesThatRecord() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        Skill own = new Skill(1L, "sample", "publisher", SkillVisibility.NAMESPACE_ONLY);
        setId(own, 7L);
        own.setLatestVersionId(70L);
        Skill other = new Skill(1L, "sample", "someone-else", SkillVisibility.NAMESPACE_ONLY);
        setId(other, 8L);
        stubTeamPublish(member, own, "1.0.1");
        when(skillRepository.findByNamespaceIdAndSlug(1L, "sample")).thenReturn(List.of(own, other));
        lenient().when(skillVersionRepository.findBySkillIdAndStatus(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(SkillVersionStatus.PUBLISHED)))
                .thenReturn(List.of());

        SkillPublishService.PublishResult result = service.publishFromEntries(
                "team", teamEntries("1.0.1"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of(),
                true, null, null, null, false, 7L);

        assertEquals(7L, result.skillId());
    }

    @Test
    void publishFromEntries_RejectsAResponsibilityThatHasEnded() throws Exception {
        // A departed owner or a pending removal conversion leaves the historical owner id intact,
        // so the write must be refused by responsibility rather than by that id.
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        Skill own = new Skill(1L, "sample", "publisher", SkillVisibility.NAMESPACE_ONLY);
        setId(own, 7L);
        own.setLatestVersionId(70L);
        stubTeamPublish(member, own, "1.0.1");
        when(skillRepository.findByNamespaceIdAndSlug(1L, "sample")).thenReturn(List.of(own));
        when(ownerAccess.isResponsible(own, "publisher")).thenReturn(false);

        DomainBadRequestException error = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                "team", teamEntries("1.0.1"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of(),
                true, null, null, null, false, 7L));
        assertEquals("error.skill.notFound", error.messageCode());
        verify(skillVersionRepository, never()).save(any());
    }

    @Test
    void publishFromEntries_RejectsSelectedRecordOfAnotherOwner() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        Skill own = new Skill(1L, "sample", "publisher", SkillVisibility.NAMESPACE_ONLY);
        setId(own, 7L);
        Skill other = new Skill(1L, "sample", "someone-else", SkillVisibility.NAMESPACE_ONLY);
        setId(other, 8L);
        stubTeamPublish(member, own, "1.0.1");
        when(skillRepository.findByNamespaceIdAndSlug(1L, "sample")).thenReturn(List.of(own, other));

        // Fails exactly like an id that does not exist, so the id confirms nothing (REQ-ADDR-02).
        DomainBadRequestException error = assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                "team", teamEntries("1.0.1"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of(),
                true, null, null, null, false, 8L));
        assertEquals("error.skill.notFound", error.messageCode());
        verify(skillVersionRepository, never()).save(any());
    }

    @Test
    void publishFromEntries_RejectsUnknownSelectedRecord() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        Skill own = new Skill(1L, "sample", "publisher", SkillVisibility.NAMESPACE_ONLY);
        setId(own, 7L);
        stubTeamPublish(member, own, "1.0.1");
        when(skillRepository.findByNamespaceIdAndSlug(1L, "sample")).thenReturn(List.of(own));

        assertThrows(DomainBadRequestException.class, () -> service.publishFromEntries(
                "team", teamEntries("1.0.1"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of(),
                true, null, null, null, false, 999L));
        verify(skillVersionRepository, never()).save(any());
    }

    @Test
    void slugOnlyUploadOffersOnlyTheRecordTheCallerMaintains() throws Exception {
        TwoMaintainedRecords records = twoPublishedNamespaceRecords();

        SkillSelectionRequiredException error = assertThrows(SkillSelectionRequiredException.class,
                () -> service.publishFromEntries("team", teamEntries("2.0.0"), "publisher",
                        SkillVisibility.NAMESPACE_ONLY, Set.of(), true));

        assertEquals("error.skill.selectionRequired", error.messageCode());
        assertEquals(List.of(202L), error.candidates().stream()
                .map(SkillSelectionRequiredException.Candidate::skillId).toList());
        verify(skillRepository, never()).save(any(Skill.class));
        verify(skillVersionRepository, never()).save(any());
        assertEquals(2020L, records.maintained().getLatestVersionId());
    }

    @Test
    void selectedMaintainedRecordGetsTheVersionDespiteAnotherPublishedRecord() throws Exception {
        TwoMaintainedRecords records = twoPublishedNamespaceRecords();

        SkillPublishService.PublishResult result = service.publishFromEntries("team", teamEntries("2.0.0"),
                "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of(), true, null, null, null, false, 202L);

        assertEquals(202L, result.skillId());
        ArgumentCaptor<SkillVersion> saved = ArgumentCaptor.forClass(SkillVersion.class);
        verify(skillVersionRepository, atLeastOnce()).save(saved.capture());
        assertTrue(saved.getAllValues().stream().allMatch(version -> version.getSkillId().equals(202L)));
        assertEquals(2030L, records.foreign().getLatestVersionId());
    }

    @Test
    void selectingARecordTheCallerDoesNotMaintainFailsLikeAMissingId() throws Exception {
        twoPublishedNamespaceRecords();

        DomainBadRequestException foreign = assertThrows(DomainBadRequestException.class,
                () -> service.publishFromEntries("team", teamEntries("2.0.0"), "publisher",
                        SkillVisibility.NAMESPACE_ONLY, Set.of(), true, null, null, null, false, 203L));
        DomainBadRequestException missing = assertThrows(DomainBadRequestException.class,
                () -> service.publishFromEntries("team", teamEntries("2.0.0"), "publisher",
                        SkillVisibility.NAMESPACE_ONLY, Set.of(), true, null, null, null, false, 999L));

        assertEquals(missing.messageCode(), foreign.messageCode());
        assertArrayEquals(missing.messageArgs(), foreign.messageArgs());
        verify(skillVersionRepository, never()).save(any());
    }

    @Test
    void selectedRecordStillMeetsTheNameConflictWhenItsVisibilityChanges() throws Exception {
        twoPublishedNamespaceRecords();

        DomainBadRequestException error = assertThrows(DomainBadRequestException.class,
                () -> service.publishFromEntries("team", teamEntries("2.0.0"), "publisher",
                        SkillVisibility.PUBLIC, Set.of(), true, null, null, null, false, 202L));

        assertEquals("error.skill.publish.nameConflict", error.messageCode());
        verify(skillVersionRepository, never()).save(any());
    }

    @Test
    void tokenPublishWithSkillIdUpdatesThatRecordUnderTheTokenCapabilities() throws Exception {
        twoPublishedNamespaceRecords();

        SkillPublishService.PublishResult result = service.publishCandidateFromEntries("team",
                teamEntries("2.0.0"), "publisher", SkillVisibility.NAMESPACE_ONLY, Set.of(), true,
                null, null, null, false, Set.of(SkillTokenCapabilityPolicy.SUBMIT), 202L);

        assertEquals(202L, result.skillId());
        assertEquals(202L, savedReviewTask().getSkillId());
    }

    @Test
    void tokenPublishWithSkillIdOfAnotherRecordFailsLikeAMissingId() throws Exception {
        twoPublishedNamespaceRecords();

        DomainBadRequestException error = assertThrows(DomainBadRequestException.class,
                () -> service.publishCandidateFromEntries("team", teamEntries("2.0.0"), "publisher",
                        SkillVisibility.NAMESPACE_ONLY, Set.of(), true, null, null, null, false,
                        Set.of(SkillTokenCapabilityPolicy.SUBMIT, SkillTokenCapabilityPolicy.MANAGE), 203L));

        assertEquals("error.skill.notFound", error.messageCode());
        verify(skillVersionRepository, never()).save(any());
    }

    private record TwoMaintainedRecords(Skill maintained, Skill foreign) {
    }

    /** Namespace-owned 202 (maintained by the publisher) and 203 (someone else), both published. */
    private TwoMaintainedRecords twoPublishedNamespaceRecords() throws Exception {
        NamespaceMember member = new NamespaceMember(1L, "publisher", NamespaceRole.MEMBER);
        stubTeamPublish(member, null, "2.0.0");
        Skill maintained = Skill.namespaceOwned(1L, "sample", SkillVisibility.NAMESPACE_ONLY);
        setId(maintained, 202L);
        maintained.assignMaintainer("publisher");
        maintained.setLatestVersionId(2020L);
        Skill foreign = Skill.namespaceOwned(1L, "sample", SkillVisibility.NAMESPACE_ONLY);
        setId(foreign, 203L);
        foreign.assignMaintainer("someone-else");
        foreign.setLatestVersionId(2030L);
        when(skillRepository.findByNamespaceIdAndSlug(1L, "sample")).thenReturn(List.of(maintained, foreign));
        lenient().when(skillRepository.findById(202L)).thenReturn(Optional.of(maintained));
        lenient().when(skillRepository.findById(203L)).thenReturn(Optional.of(foreign));
        lenient().when(skillVersionRepository.findBySkillIdAndStatus(202L, SkillVersionStatus.PUBLISHED))
                .thenReturn(List.of(publishedVersion(202L, 2020L)));
        lenient().when(skillVersionRepository.findBySkillIdAndStatus(203L, SkillVersionStatus.PUBLISHED))
                .thenReturn(List.of(publishedVersion(203L, 2030L)));
        return new TwoMaintainedRecords(maintained, foreign);
    }

    private SkillVersion publishedVersion(Long skillId, Long versionId) throws Exception {
        SkillVersion version = new SkillVersion(skillId, "1.0.0", "publisher");
        setId(version, versionId);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        return version;
    }
}
