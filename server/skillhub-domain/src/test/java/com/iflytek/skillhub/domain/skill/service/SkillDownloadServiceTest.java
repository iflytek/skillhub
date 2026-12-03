package com.iflytek.skillhub.domain.skill.service;

import com.iflytek.skillhub.domain.event.SkillDownloadedEvent;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.*;
import com.iflytek.skillhub.storage.ObjectMetadata;
import com.iflytek.skillhub.storage.ObjectStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SkillDownloadServiceTest {

    @Mock
    private NamespaceRepository namespaceRepository;
    @Mock
    private SkillRepository skillRepository;
    @Mock
    private SkillVersionRepository skillVersionRepository;
    @Mock
    private SkillVersionStatsRepository skillVersionStatsRepository;
    @Mock
    private SkillFileRepository skillFileRepository;
    @Mock
    private SkillTagRepository skillTagRepository;
    @Mock
    private ObjectStorageService objectStorageService;
    @Mock
    private VisibilityChecker visibilityChecker;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private SkillDownloadService service;
    private SkillSlugResolutionService skillSlugResolutionService;

    @BeforeEach
    void setUp() {
        skillSlugResolutionService = new SkillSlugResolutionService(skillRepository);
        service = new SkillDownloadService(
                namespaceRepository,
                skillRepository,
                skillVersionRepository,
                skillVersionStatsRepository,
                skillFileRepository,
                skillTagRepository,
                objectStorageService,
                visibilityChecker,
                eventPublisher,
                skillSlugResolutionService
        );
    }

    @Test
    void missingDerivedScanBundleIsRebuiltFromEveryStoredFile() throws Exception {
        SkillVersion version = new SkillVersion(8L, "1.0.0", "owner");
        setId(version, 42L); version.setFileCount(1);
        SkillFile file = new SkillFile(42L, "SKILL.md", 3L, "text/markdown", "sha", "source/SKILL.md");
        when(skillFileRepository.findByVersionId(42L)).thenReturn(List.of(file));
        when(objectStorageService.exists("packages/8/42/bundle.zip")).thenReturn(false);
        when(objectStorageService.exists("source/SKILL.md")).thenReturn(true);
        when(objectStorageService.getObject("source/SKILL.md")).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        assertEquals("packages/8/42/bundle.zip", service.ensureScanBundle(version));
        var content = org.mockito.ArgumentCaptor.forClass(InputStream.class);
        verify(objectStorageService).putObject(eq("packages/8/42/bundle.zip"), content.capture(), anyLong(), eq("application/zip"));
        try (ZipInputStream zip = new ZipInputStream(content.getValue())) {
            assertEquals("SKILL.md", zip.getNextEntry().getName());
            assertArrayEquals(new byte[]{1, 2, 3}, zip.readAllBytes());
        }
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void incompleteDerivedPackageCannotBeScannedAsPartialBundle() throws Exception {
        SkillVersion version = new SkillVersion(8L, "1.0.0", "owner");
        setId(version, 42L); version.setFileCount(1);
        when(skillFileRepository.findByVersionId(42L)).thenReturn(List.of(
                new SkillFile(42L, "SKILL.md", 3L, "text/markdown", "sha", "missing/SKILL.md")));
        assertThrows(DomainBadRequestException.class, () -> service.ensureScanBundle(version));
        verify(objectStorageService, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void testDownloadLatest_Success() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setDisplayName("Test Skill");
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);

        SkillVersion version = new SkillVersion(1L, "1.0.0", userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        String storageKey = "packages/1/10/bundle.zip";
        InputStream content = new ByteArrayInputStream("test".getBytes());
        ObjectMetadata metadata = new ObjectMetadata(1000L, "application/zip", Instant.now());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, userId, userNsRoles, java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version));
        when(objectStorageService.exists(storageKey)).thenReturn(true);
        when(objectStorageService.getMetadata(storageKey)).thenReturn(metadata);
        when(objectStorageService.getObject(storageKey)).thenReturn(content);
        when(objectStorageService.generatePresignedUrl(eq(storageKey), any(), eq("Test Skill-1.0.0.zip"))).thenReturn(null);

        // Act
        SkillDownloadService.DownloadResult result = service.downloadLatest(namespaceSlug, skillSlug, userId, userNsRoles);

        // Assert
        assertNotNull(result);
        assertEquals("Test Skill-1.0.0.zip", result.filename());
        assertEquals(1000L, result.contentLength());
        assertNotNull(result.openContent());
        verify(skillRepository).incrementDownloadCount(1L);
        verify(skillVersionStatsRepository).incrementDownloadCount(10L, 1L);
        verify(eventPublisher).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadLatest_ShouldRejectSkillWithoutLatest() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "missing-latest";

        Namespace namespace = new Namespace(namespaceSlug, "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.downloadLatest(namespaceSlug, skillSlug, null, Map.of()));

        assertEquals("error.skill.notFound", ex.messageCode());
        assertArrayEquals(new Object[]{skillSlug}, ex.messageArgs());
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadLatest_ShouldRejectYankedLatestVersion() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "yanked-latest";

        Namespace namespace = new Namespace(namespaceSlug, "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);

        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner-1");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        version.setYankedAt(Instant.parse("2026-06-12T00:00:00Z"));

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, null, Map.of(), java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.downloadLatest(namespaceSlug, skillSlug, null, Map.of()));

        assertEquals("error.skill.version.notDownloadable", ex.messageCode());
        assertArrayEquals(new Object[]{"1.0.0"}, ex.messageArgs());
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadLatest_ShouldRejectAnonymousArchivedNamespaceSkill() throws Exception {
        String namespaceSlug = "archived";
        String skillSlug = "archived-skill";

        Namespace namespace = new Namespace(namespaceSlug, "Archived", "owner-1");
        setId(namespace, 1L);
        namespace.setStatus(com.iflytek.skillhub.domain.namespace.NamespaceStatus.ARCHIVED);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);

        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner-1");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        ObjectMetadata metadata = new ObjectMetadata(1000L, "application/zip", Instant.now());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, null, Map.of(), java.util.Set.of())).thenReturn(true);
        org.mockito.Mockito.lenient().when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version));
        org.mockito.Mockito.lenient().when(objectStorageService.exists("packages/1/10/bundle.zip")).thenReturn(true);
        org.mockito.Mockito.lenient().when(objectStorageService.getMetadata("packages/1/10/bundle.zip")).thenReturn(metadata);
        org.mockito.Mockito.lenient().when(objectStorageService.getObject("packages/1/10/bundle.zip"))
                .thenReturn(new ByteArrayInputStream("test".getBytes()));
        org.mockito.Mockito.lenient()
                .when(objectStorageService.generatePresignedUrl(eq("packages/1/10/bundle.zip"), any(), eq("archived-skill-1.0.0.zip")))
                .thenReturn(null);

        assertThrows(com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException.class, () ->
                service.downloadLatest(namespaceSlug, skillSlug, null, Map.of()));
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void downloadRejectsPublicArchivedSkillEvenThoughItsMetadataRemainsReadable() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "archived-skill", "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 9L);
        skill.setStatus(SkillStatus.ARCHIVED);
        skill.setLatestVersionId(10L);
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "archived-skill")).thenReturn(List.of(skill));

        assertThrows(com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException.class, () ->
                service.downloadLatest("global", "archived-skill", "viewer", Map.of()));

        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadLatest_ShouldRejectAnonymousHiddenPrivateAndUnpublishedSkills() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        setId(namespace, 1L);

        Skill hiddenSkill = new Skill(1L, "hidden", "owner-1", SkillVisibility.PUBLIC);
        setId(hiddenSkill, 11L);
        hiddenSkill.setStatus(SkillStatus.ACTIVE);
        hiddenSkill.setLatestVersionId(101L);
        hiddenSkill.setHidden(true);

        Skill privateSkill = new Skill(1L, "private", "owner-1", SkillVisibility.PRIVATE);
        setId(privateSkill, 12L);
        privateSkill.setStatus(SkillStatus.ACTIVE);
        privateSkill.setLatestVersionId(102L);

        Skill unpublishedSkill = new Skill(1L, "unpublished", "owner-1", SkillVisibility.PUBLIC);
        setId(unpublishedSkill, 13L);
        unpublishedSkill.setStatus(SkillStatus.ACTIVE);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "hidden")).thenReturn(List.of(hiddenSkill));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "private")).thenReturn(List.of(privateSkill));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "unpublished")).thenReturn(List.of(unpublishedSkill));

        assertThrows(DomainBadRequestException.class, () ->
                service.downloadLatest("global", "hidden", null, Map.of()));
        assertThrows(com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException.class, () ->
                service.downloadLatest("global", "private", null, Map.of()));
        assertThrows(DomainBadRequestException.class, () ->
                service.downloadLatest("global", "unpublished", null, Map.of()));
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadByTag_Success() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String tagName = "stable";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setDisplayName("Test Skill");
        skill.setStatus(SkillStatus.ACTIVE);
        SkillTag tag = new SkillTag(1L, tagName, 10L, userId);
        SkillVersion version = new SkillVersion(1L, "1.0.0", userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        String storageKey = "packages/1/10/bundle.zip";
        InputStream content = new ByteArrayInputStream("test".getBytes());
        ObjectMetadata metadata = new ObjectMetadata(1000L, "application/zip", Instant.now());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, userId, userNsRoles, java.util.Set.of())).thenReturn(true);
        when(skillTagRepository.findBySkillIdAndTagName(1L, tagName)).thenReturn(Optional.of(tag));
        when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version));
        when(objectStorageService.exists(storageKey)).thenReturn(true);
        when(objectStorageService.getMetadata(storageKey)).thenReturn(metadata);
        when(objectStorageService.getObject(storageKey)).thenReturn(content);
        when(objectStorageService.generatePresignedUrl(eq(storageKey), any(), eq("Test Skill-1.0.0.zip"))).thenReturn(null);

        // Act
        SkillDownloadService.DownloadResult result = service.downloadByTag(namespaceSlug, skillSlug, tagName, userId, userNsRoles);

        // Assert
        assertNotNull(result);
        assertEquals("Test Skill-1.0.0.zip", result.filename());
        assertNotNull(result.openContent());
        verify(skillRepository).incrementDownloadCount(1L);
        verify(skillVersionStatsRepository).incrementDownloadCount(10L, 1L);
        verify(eventPublisher).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_WithPresignedUrlStillProvidesStreamFallback() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String versionStr = "1.0.0";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setDisplayName("Generate Commit Message");
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion version = new SkillVersion(1L, versionStr, userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        String storageKey = "packages/1/10/bundle.zip";
        InputStream content = new ByteArrayInputStream("test".getBytes());
        ObjectMetadata metadata = new ObjectMetadata(1000L, "application/zip", Instant.now());

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, userId, userNsRoles, java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, versionStr)).thenReturn(Optional.of(version));
        when(objectStorageService.exists(storageKey)).thenReturn(true);
        when(objectStorageService.getMetadata(storageKey)).thenReturn(metadata);
        when(objectStorageService.getObject(storageKey)).thenReturn(content);
        when(objectStorageService.generatePresignedUrl(eq(storageKey), any(), eq("Generate Commit Message-1.0.0.zip")))
                .thenReturn("http://minio.local/presigned");

        SkillDownloadService.DownloadResult result = service.downloadVersion(namespaceSlug, skillSlug, versionStr, userId, userNsRoles);

        assertEquals("http://minio.local/presigned", result.presignedUrl());
        assertNotNull(result.openContent());
        verify(skillRepository).incrementDownloadCount(1L);
        verify(skillVersionStatsRepository).incrementDownloadCount(10L, 1L);
        verify(eventPublisher).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_ShouldRejectOtherUsersDraftVersion() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String versionStr = "1.0.0";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(9L);
        SkillVersion version = new SkillVersion(1L, versionStr, userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.DRAFT);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, "another-user", userNsRoles, java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, versionStr)).thenReturn(Optional.of(version));

        assertThrows(DomainForbiddenException.class, () ->
                service.downloadVersion(namespaceSlug, skillSlug, versionStr, "another-user", userNsRoles));
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_ShouldRejectDownloadUnavailablePublishedVersion() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String versionStr = "1.0.0";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion version = new SkillVersion(1L, versionStr, userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(false);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, userId, userNsRoles, java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, versionStr)).thenReturn(Optional.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.downloadVersion(namespaceSlug, skillSlug, versionStr, userId, userNsRoles));

        assertEquals("error.skill.version.notDownloadable", ex.messageCode());
        assertArrayEquals(new Object[]{versionStr}, ex.messageArgs());
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_ShouldRejectYankedPublishedVersion() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String versionStr = "1.0.0";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion version = new SkillVersion(1L, versionStr, userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        version.setYankedAt(Instant.parse("2026-06-12T00:00:00Z"));

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, userId, userNsRoles, java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, versionStr)).thenReturn(Optional.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.downloadVersion(namespaceSlug, skillSlug, versionStr, userId, userNsRoles));

        assertEquals("error.skill.version.notDownloadable", ex.messageCode());
        assertArrayEquals(new Object[]{versionStr}, ex.messageArgs());
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_ShouldFallbackToBundledFilesWhenBundleIsMissing() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String versionStr = "1.0.0";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setDisplayName("Generate Commit Message");
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion version = new SkillVersion(1L, versionStr, userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        SkillFile file = new SkillFile(10L, "SKILL.md", 4L, "text/markdown", "hash", "skills/1/10/SKILL.md");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, userId, userNsRoles, java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, versionStr)).thenReturn(Optional.of(version));
        when(objectStorageService.exists("packages/1/10/bundle.zip")).thenReturn(false);
        when(skillFileRepository.findByVersionId(10L)).thenReturn(List.of(file));
        when(objectStorageService.exists("skills/1/10/SKILL.md")).thenReturn(true);
        when(objectStorageService.getObject("skills/1/10/SKILL.md")).thenReturn(new ByteArrayInputStream("test".getBytes()));

        SkillDownloadService.DownloadResult result = service.downloadVersion(namespaceSlug, skillSlug, versionStr, userId, userNsRoles);

        assertNull(result.presignedUrl());
        assertTrue(result.fallbackBundle());
        assertEquals("Generate Commit Message-1.0.0.zip", result.filename());
        assertEquals("application/zip", result.contentType());
        assertTrue(result.contentLength() > 0);

        try (ZipInputStream zipInputStream = new ZipInputStream(result.openContent())) {
            var entry = zipInputStream.getNextEntry();
            assertNotNull(entry);
            assertEquals("SKILL.md", entry.getName());
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            zipInputStream.transferTo(output);
            assertEquals("test", output.toString());
        }

        verify(skillRepository).incrementDownloadCount(1L);
        verify(skillVersionStatsRepository).incrementDownloadCount(10L, 1L);
        verify(eventPublisher).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_AllowsAnonymousForGlobalPublicSkill() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "system");
        setId(namespace, 1L);
        namespace.setType(NamespaceType.GLOBAL);

        Skill skill = new Skill(1L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setDisplayName("Demo Skill");
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);

        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner-1");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo-skill")).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, null, Map.of(), java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.0.0")).thenReturn(Optional.of(version));
        when(objectStorageService.exists("packages/1/10/bundle.zip")).thenReturn(false);
        when(skillFileRepository.findByVersionId(10L)).thenReturn(List.of(
                new SkillFile(10L, "SKILL.md", 4L, "text/markdown", "hash", "skills/1/10/SKILL.md")));
        when(objectStorageService.exists("skills/1/10/SKILL.md")).thenReturn(true);
        when(objectStorageService.getObject("skills/1/10/SKILL.md")).thenReturn(new ByteArrayInputStream("test".getBytes()));

        SkillDownloadService.DownloadResult result = service.downloadVersion("global", "demo-skill", "1.0.0", null, Map.of());

        assertNotNull(result);
        assertEquals("Demo Skill-1.0.0.zip", result.filename());
        verify(skillRepository).incrementDownloadCount(1L);
        verify(skillVersionStatsRepository).incrementDownloadCount(10L, 1L);
        verify(eventPublisher).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_AllowsAnonymousForTeamNamespacePublicSkill() throws Exception {
        Namespace namespace = new Namespace("team-ai", "Team AI", "owner-1");
        setId(namespace, 2L);
        namespace.setType(NamespaceType.TEAM);

        Skill skill = new Skill(2L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setDisplayName("Demo Skill");
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);

        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner-1");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);

        when(namespaceRepository.findBySlug("team-ai")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(2L, "demo-skill")).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, null, Map.of(), java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.0.0")).thenReturn(Optional.of(version));
        when(objectStorageService.exists("packages/1/10/bundle.zip")).thenReturn(false);
        when(skillFileRepository.findByVersionId(10L)).thenReturn(List.of(
                new SkillFile(10L, "SKILL.md", 4L, "text/markdown", "hash", "skills/1/10/SKILL.md")));
        when(objectStorageService.exists("skills/1/10/SKILL.md")).thenReturn(true);
        when(objectStorageService.getObject("skills/1/10/SKILL.md")).thenReturn(new ByteArrayInputStream("test".getBytes()));

        SkillDownloadService.DownloadResult result = service.downloadVersion("team-ai", "demo-skill", "1.0.0", null, Map.of());

        assertNotNull(result);
        assertEquals("Demo Skill-1.0.0.zip", result.filename());
        verify(skillRepository).incrementDownloadCount(1L);
        verify(skillVersionStatsRepository).incrementDownloadCount(10L, 1L);
        verify(eventPublisher).publishEvent(any(SkillDownloadedEvent.class));
    }

    @Test
    void testDownloadVersion_RejectsAnonymousPendingReviewPublicSkill() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "system");
        setId(namespace, 1L);
        namespace.setType(NamespaceType.GLOBAL);

        Skill skill = new Skill(1L, "demo-skill", "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);

        SkillVersion version = new SkillVersion(1L, "1.1.0", "owner-1");
        setId(version, 11L);
        version.setStatus(SkillVersionStatus.PENDING_REVIEW);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo-skill")).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, null, Map.of(), java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(1L, "1.1.0")).thenReturn(Optional.of(version));

        assertThrows(DomainForbiddenException.class, () ->
                service.downloadVersion("global", "demo-skill", "1.1.0", null, Map.of()));
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
        verify(skillVersionStatsRepository, never()).incrementDownloadCount(anyLong(), anyLong());
        verify(eventPublisher, never()).publishEvent(any(SkillDownloadedEvent.class));
    }

    /** A service whose owner-based reads consult real TEAM membership; the owner here has left. */
    private SkillDownloadService serviceForRemovedOwner(Namespace namespace) {
        var members = mock(com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository.class);
        lenient().when(members.findByNamespaceIdAndUserId(namespace.getId(), "removed-owner")).thenReturn(Optional.empty());
        lenient().when(namespaceRepository.findById(namespace.getId())).thenReturn(Optional.of(namespace));
        var ownerAccess = new SkillOwnerAccessPolicy(
                namespaceRepository,
                com.iflytek.skillhub.domain.namespace.NamespaceAccessTestSupport.manual(members));
        return new SkillDownloadService(namespaceRepository, skillRepository, skillVersionRepository,
                skillVersionStatsRepository, skillFileRepository, skillTagRepository, objectStorageService,
                new VisibilityChecker(ownerAccess), eventPublisher, skillSlugResolutionService);
    }

    @ParameterizedTest
    @EnumSource(value = SkillVersionStatus.class, names = {"DRAFT", "REJECTED", "PENDING_REVIEW", "UPLOADED"})
    void removedTeamOwnerCannotDownloadInternalVersionsEvenOfPublicSkill(SkillVersionStatus status) throws Exception {
        Namespace namespace = new Namespace("team", "Team", "admin");
        setId(namespace, 1L);
        service = serviceForRemovedOwner(namespace);
        Skill skill = new Skill(1L, "owned", "removed-owner", SkillVisibility.PUBLIC);
        setId(skill, 9L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(8L);
        SkillVersion version = new SkillVersion(9L, "1.1.0", "removed-owner");
        setId(version, 10L);
        version.setStatus(status);
        when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "owned")).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(9L, "1.1.0")).thenReturn(Optional.of(version));

        var denied = assertThrows(DomainForbiddenException.class,
                () -> service.downloadVersion("team", "owned", "1.1.0", "removed-owner", Map.of()));
        assertEquals("error.skill.owner.membershipEnded", denied.messageCode());
        verifyNoInteractions(objectStorageService, eventPublisher);
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
    }

    @ParameterizedTest
    @EnumSource(value = SkillVisibility.class, names = {"NAMESPACE_ONLY", "PRIVATE"})
    void removedTeamOwnerCannotDownloadPublishedInternalSkill(SkillVisibility visibility) throws Exception {
        Namespace namespace = new Namespace("team", "Team", "admin");
        setId(namespace, 1L);
        service = serviceForRemovedOwner(namespace);
        Skill skill = new Skill(1L, "owned", "removed-owner", visibility);
        setId(skill, 9L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);
        when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "owned")).thenReturn(List.of(skill));

        var denied = assertThrows(DomainForbiddenException.class,
                () -> service.downloadVersion("team", "owned", "1.0.0", "removed-owner", Map.of()));
        assertEquals("error.skill.owner.membershipEnded", denied.messageCode());
        verifyNoInteractions(objectStorageService, eventPublisher);
    }

    @Test
    void removedTeamOwnerDownloadsPublicPublishedVersionLikeAnyoneElse() throws Exception {
        Namespace namespace = new Namespace("team", "Team", "admin");
        setId(namespace, 1L);
        service = serviceForRemovedOwner(namespace);
        Skill skill = new Skill(1L, "owned", "removed-owner", SkillVisibility.PUBLIC);
        setId(skill, 9L);
        skill.setDisplayName("Owned");
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);
        SkillVersion version = new SkillVersion(9L, "1.0.0", "removed-owner");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "owned")).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(9L, "1.0.0")).thenReturn(Optional.of(version));
        when(objectStorageService.exists("packages/9/10/bundle.zip")).thenReturn(false);
        when(skillFileRepository.findByVersionId(10L)).thenReturn(List.of(
                new SkillFile(10L, "SKILL.md", 4L, "text/markdown", "hash", "skills/9/10/SKILL.md")));
        when(objectStorageService.exists("skills/9/10/SKILL.md")).thenReturn(true);
        when(objectStorageService.getObject("skills/9/10/SKILL.md")).thenReturn(new ByteArrayInputStream("test".getBytes()));

        var result = service.downloadVersion("team", "owned", "1.0.0", "removed-owner", Map.of());

        assertEquals("Owned-1.0.0.zip", result.filename());
        verify(skillRepository).incrementDownloadCount(9L);
    }

    @ParameterizedTest
    @EnumSource(value = SkillVersionStatus.class, names = {"SCANNING", "SCAN_FAILED", "YANKED"})
    void currentOwnerReadExceptionDoesNotBypassUnsafeVersionState(SkillVersionStatus status) throws Exception {
        Namespace namespace = new Namespace("team", "Team", "admin");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "owned", "owner", SkillVisibility.NAMESPACE_ONLY);
        setId(skill, 9L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion version = new SkillVersion(9L, "1.0.0", "owner");
        version.setStatus(status);
        when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "owned")).thenReturn(List.of(skill));
        when(visibilityChecker.canAccess(skill, "owner", Map.of(), java.util.Set.of())).thenReturn(true);
        when(skillVersionRepository.findBySkillIdAndVersion(9L, "1.0.0")).thenReturn(Optional.of(version));
        assertThrows(DomainBadRequestException.class,
                () -> service.downloadVersion("team", "owned", "1.0.0", "owner", Map.of()));
        verifyNoInteractions(objectStorageService, eventPublisher);
        verify(skillRepository, never()).incrementDownloadCount(anyLong());
    }

    private void setId(Object entity, Long id) throws Exception {
        Field idField = entity.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, id);
    }
}
