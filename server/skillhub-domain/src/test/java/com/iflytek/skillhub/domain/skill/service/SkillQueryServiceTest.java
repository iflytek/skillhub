package com.iflytek.skillhub.domain.skill.service;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.review.PromotionRequestRepository;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.*;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.storage.ObjectStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SkillQueryServiceTest {

    @Mock
    private NamespaceRepository namespaceRepository;
    @Mock
    private SkillRepository skillRepository;
    @Mock
    private SkillVersionRepository skillVersionRepository;
    @Mock
    private SkillFileRepository skillFileRepository;
    @Mock
    private SkillTagRepository skillTagRepository;
    @Mock
    private ObjectStorageService objectStorageService;
    private VisibilityChecker visibilityChecker;
    @Mock
    private PromotionRequestRepository promotionRequestRepository;
    @Mock
    private ReviewTaskRepository reviewTaskRepository;
    @Mock
    private UserAccountRepository userAccountRepository;

    private SkillQueryService service;
    private SkillSlugResolutionService skillSlugResolutionService;
    private SkillLifecycleProjectionService skillLifecycleProjectionService;

    @BeforeEach
    void setUp() {
        visibilityChecker = new VisibilityChecker(skill -> true);
        skillSlugResolutionService = new SkillSlugResolutionService(skillRepository);
        skillLifecycleProjectionService = new SkillLifecycleProjectionService(skillVersionRepository);
        service = new SkillQueryService(org.mockito.Mockito.mock(com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy.class), namespaceRepository,
                skillRepository,
                skillVersionRepository,
                skillFileRepository,
                skillTagRepository,
                objectStorageService,
                visibilityChecker,
                promotionRequestRepository,
                reviewTaskRepository,
                skillSlugResolutionService,
                skillLifecycleProjectionService,
                userAccountRepository
        );
    }

    private com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository members;

    /** A service whose owner-based reads consult real TEAM membership, as in production. */
    private SkillQueryService serviceCheckingMembership() {
        members = mock(com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository.class);
        var ownerAccess = new SkillOwnerAccessPolicy(
                namespaceRepository,
                com.iflytek.skillhub.domain.namespace.NamespaceAccessTestSupport.manual(members));
        return new SkillQueryService(ownerAccess, namespaceRepository, skillRepository, skillVersionRepository,
                skillFileRepository, skillTagRepository, objectStorageService, new VisibilityChecker(ownerAccess),
                promotionRequestRepository, reviewTaskRepository, skillSlugResolutionService,
                skillLifecycleProjectionService, userAccountRepository);
    }

    private Skill ownedSkillInNamespace(NamespaceType type, SkillVisibility visibility, boolean published,
                                        boolean hidden) throws Exception {
        Namespace namespace = new Namespace("team", "Team", "admin");
        namespace.setType(type);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "owned", "owner", visibility);
        setId(skill, 9L);
        skill.setHidden(hidden);
        SkillVersion version = new SkillVersion(9L, "1.0.0", "owner");
        setId(version, 10L);
        version.setStatus(published ? SkillVersionStatus.PUBLISHED : SkillVersionStatus.DRAFT);
        if (published) {
            skill.setLatestVersionId(10L);
        }
        lenient().when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        lenient().when(namespaceRepository.findById(1L)).thenReturn(Optional.of(namespace));
        lenient().when(skillRepository.findByNamespaceIdAndSlug(1L, "owned")).thenReturn(List.of(skill));
        lenient().when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version));
        lenient().when(skillVersionRepository.findBySkillId(9L)).thenReturn(List.of(version));
        lenient().when(skillVersionRepository.findBySkillIdAndStatus(9L, SkillVersionStatus.PUBLISHED))
                .thenReturn(published ? List.of(version) : List.of());
        return skill;
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> internalSkillStates() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(SkillVisibility.NAMESPACE_ONLY, true, false),
                org.junit.jupiter.params.provider.Arguments.of(SkillVisibility.PRIVATE, true, false),
                org.junit.jupiter.params.provider.Arguments.of(SkillVisibility.PUBLIC, false, false),
                org.junit.jupiter.params.provider.Arguments.of(SkillVisibility.PUBLIC, true, true));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}, published={1}, hidden={2}")
    @org.junit.jupiter.params.provider.MethodSource("internalSkillStates")
    void removedTeamOwnerLosesInternalReadsUntilRejoining(SkillVisibility visibility, boolean published,
                                                          boolean hidden) throws Exception {
        service = serviceCheckingMembership();
        ownedSkillInNamespace(NamespaceType.TEAM, visibility, published, hidden);
        when(members.findByNamespaceIdAndUserId(1L, "owner")).thenReturn(Optional.empty());

        var detailDenied = assertThrows(DomainForbiddenException.class,
                () -> service.getSkillDetail("team", "owned", "owner", Map.of()));
        assertEquals("error.skill.owner.membershipEnded", detailDenied.messageCode());
        var versionsDenied = assertThrows(DomainForbiddenException.class,
                () -> service.listVersions("team", "owned", "owner", Map.of(), PageRequest.of(0, 10)));
        assertEquals("error.skill.owner.membershipEnded", versionsDenied.messageCode());

        when(members.findByNamespaceIdAndUserId(1L, "owner"))
                .thenReturn(Optional.of(mock(com.iflytek.skillhub.domain.namespace.NamespaceMember.class)));
        var rejoined = service.getSkillDetail("team", "owned", "owner", Map.of(1L, NamespaceRole.MEMBER));
        assertFalse(rejoined.ownerReadOnly());
        assertTrue(rejoined.canManageLifecycle());
    }

    @Test
    void removedTeamOwnerReadsPublicPublishedVersionLikeAnyoneElse() throws Exception {
        service = serviceCheckingMembership();
        Skill skill = ownedSkillInNamespace(NamespaceType.TEAM, SkillVisibility.PUBLIC, true, false);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion published = skillVersionRepository.findById(10L).orElseThrow();
        published.setDownloadReady(true);
        setField(published, "createdAt", Instant.parse("2026-01-01T00:00:00Z"));
        SkillVersion draft = new SkillVersion(9L, "1.1.0", "owner");
        setId(draft, 11L);
        draft.setStatus(SkillVersionStatus.DRAFT);
        setField(draft, "createdAt", Instant.parse("2026-02-01T00:00:00Z"));
        // Only a reader of internal content would list the draft.
        lenient().when(skillVersionRepository.findBySkillId(9L)).thenReturn(List.of(published, draft));
        when(members.findByNamespaceIdAndUserId(1L, "owner")).thenReturn(Optional.empty());
        lenient().when(skillRepository.findById(9L)).thenReturn(Optional.of(skill));
        lenient().when(objectStorageService.exists(anyString())).thenReturn(true);

        var detail = service.getSkillDetail("team", "owned", "owner", Map.of());
        assertTrue(detail.ownerReadOnly());
        assertFalse(detail.canManageLifecycle());
        assertNull(detail.ownerPreviewVersion());
        assertEquals("1.0.0", detail.headlineVersion().version());
        assertEquals(List.of("1.0.0"), service.listVersions("team", "owned", "owner", Map.of(), PageRequest.of(0, 10))
                .getContent().stream().map(SkillVersion::getVersion).toList());
        assertFalse(service.isDownloadAvailable(draft, "owner"));
    }

    @Test
    void globalOwnerKeepsOwnerReadsWithoutNamespaceMembership() throws Exception {
        service = serviceCheckingMembership();
        ownedSkillInNamespace(NamespaceType.GLOBAL, SkillVisibility.PRIVATE, true, false);

        var detail = service.getSkillDetail("team", "owned", "owner", Map.of());
        assertFalse(detail.ownerReadOnly());
        verifyNoInteractions(members);
    }

    private void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void testGetSkillDetail_Success() throws Exception {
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
        skill.setSummary("Test Summary");
        skill.setLatestVersionId(10L);

        SkillVersion version = new SkillVersion(1L, "1.0.0", userId);
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version));
        when(userAccountRepository.findById(userId)).thenReturn(Optional.of(new UserAccount(userId, "Alice", "alice@example.com", null)));

        // Act
        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles);

        // Assert
        assertNotNull(result);
        assertEquals(skillSlug, result.slug());
        assertEquals("Test Skill", result.displayName());
        assertEquals("Alice", result.ownerDisplayName());
        assertNotNull(result.headlineVersion());
        assertEquals("1.0.0", result.headlineVersion().version());
        assertFalse(result.canReport());
    }

    @Test
    void testGetSkillDetail_PrefersCurrentUsersOwnSkillOverOtherPublishedSkill() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);

        Skill publishedSkill = new Skill(1L, skillSlug, "user-200", SkillVisibility.PUBLIC);
        setId(publishedSkill, 1L);
        publishedSkill.setDisplayName("Published Skill");
        publishedSkill.setLatestVersionId(11L);

        Skill ownSkill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(ownSkill, 2L);
        ownSkill.setDisplayName("Own Skill");
        ownSkill.setLatestVersionId(22L);

        SkillVersion ownVersion = new SkillVersion(2L, "2.0.0", userId);
        setId(ownVersion, 22L);
        ownVersion.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(publishedSkill, ownSkill));
        when(skillVersionRepository.findById(22L)).thenReturn(Optional.of(ownVersion));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles);

        assertEquals(2L, result.id());
        assertEquals("Own Skill", result.displayName());
        assertNotNull(result.headlineVersion());
        assertEquals("2.0.0", result.headlineVersion().version());
        assertFalse(result.canReport());
    }

    @Test
    void testGetSkillDetail_AccessDenied() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-200", SkillVisibility.PRIVATE);
        setId(skill, 1L);
        skill.setLatestVersionId(11L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));

        // Act & Assert
        assertThrows(DomainForbiddenException.class, () ->
                service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles)
        );
    }

    @Test
    void testGetSkillDetail_ShouldHideArchivedNamespaceFromAnonymousUsers() throws Exception {
        String namespaceSlug = "archived-team";
        String skillSlug = "test-skill";

        Namespace namespace = new Namespace(namespaceSlug, "Archived Team", "user-1");
        namespace.setStatus(NamespaceStatus.ARCHIVED);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-200", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setLatestVersionId(11L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));

        assertThrows(DomainForbiddenException.class, () ->
                service.getSkillDetail(namespaceSlug, skillSlug, null, Map.of()));
    }

    @Test
    void getSkillDetailKeepsPublicArchivedSkillDirectlyReadableWithArchivedStatus() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "archived-skill", "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 9L);
        skill.setStatus(SkillStatus.ARCHIVED);
        skill.setLatestVersionId(10L);
        SkillVersion version = new SkillVersion(9L, "1.0.0", "owner-1");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "archived-skill")).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version));
        when(userAccountRepository.findById("owner-1"))
                .thenReturn(Optional.of(new UserAccount("owner-1", "Owner", null, null)));

        SkillQueryService.SkillDetailDTO detail =
                service.getSkillDetail("global", "archived-skill", "viewer", Map.of());

        assertEquals("ARCHIVED", detail.status());
        assertEquals("archived-skill", detail.slug());
    }

    @Test
    void namespaceDiscoveryQueriesOnlyActiveSkillsSoArchivedSkillIsAbsent() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        setId(namespace, 1L);
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndStatus(1L, SkillStatus.ACTIVE)).thenReturn(List.of());

        Page<Skill> result = service.listSkillsByNamespace("global", "viewer", Map.of(), PageRequest.of(0, 20));

        assertTrue(result.isEmpty());
        verify(skillRepository).findByNamespaceIdAndStatus(1L, SkillStatus.ACTIVE);
    }

    @Test
    void installableNamespaceDiscoveryFiltersBeforePaginationAndSortsBySlug() throws Exception {
        Namespace namespace = new Namespace("team-a", "Team A", "owner-1");
        setId(namespace, 1L);
        Skill ready = new Skill(1L, "ready", "owner-1", SkillVisibility.NAMESPACE_ONLY);
        setId(ready, 10L);
        ready.setLatestVersionId(100L);
        Skill draft = new Skill(1L, "draft", "owner-1", SkillVisibility.NAMESPACE_ONLY);
        setId(draft, 11L);
        draft.setLatestVersionId(101L);
        Skill publicReady = new Skill(1L, "public-ready", "owner-2", SkillVisibility.PUBLIC);
        setId(publicReady, 12L);
        publicReady.setLatestVersionId(102L);

        SkillVersion readyVersion = new SkillVersion(10L, "1.0.0", "owner-1");
        setId(readyVersion, 100L);
        readyVersion.setStatus(SkillVersionStatus.PUBLISHED);
        readyVersion.setDownloadReady(true);
        SkillVersion draftVersion = new SkillVersion(11L, "1.0.0", "owner-1");
        setId(draftVersion, 101L);
        draftVersion.setStatus(SkillVersionStatus.DRAFT);
        SkillVersion publicReadyVersion = new SkillVersion(12L, "2.0.0", "owner-2");
        setId(publicReadyVersion, 102L);
        publicReadyVersion.setStatus(SkillVersionStatus.PUBLISHED);
        publicReadyVersion.setDownloadReady(true);

        when(namespaceRepository.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndStatus(1L, SkillStatus.ACTIVE))
                .thenReturn(List.of(ready, draft, publicReady));
        when(skillVersionRepository.findByIdIn(List.of(100L, 101L, 102L)))
                .thenReturn(List.of(readyVersion, draftVersion, publicReadyVersion));

        Page<Skill> result = service.listInstallableSkillsByNamespace(
                "team-a", "viewer", Map.of(1L, NamespaceRole.MEMBER), PageRequest.of(0, 1));

        assertEquals(2, result.getTotalElements());
        assertEquals("public-ready", result.getContent().getFirst().getSlug());
        assertTrue(result.hasNext());
    }

    @Test
    void versionContentRejectsPublicArchivedSkillForNonManager() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "archived-skill", "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 9L);
        skill.setStatus(SkillStatus.ARCHIVED);
        skill.setLatestVersionId(10L);
        SkillVersion version = new SkillVersion(9L, "1.0.0", "owner-1");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "archived-skill")).thenReturn(List.of(skill));
        lenient().when(skillVersionRepository.findBySkillIdAndVersion(9L, "1.0.0"))
                .thenReturn(Optional.of(version));

        assertThrows(DomainForbiddenException.class, () ->
                service.listFiles("global", "archived-skill", "1.0.0", "viewer", Map.of()));
        verifyNoInteractions(skillFileRepository);
    }

    @Test
    void testListSkillsByNamespace() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);
        Pageable pageable = PageRequest.of(0, 10);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill1 = new Skill(1L, "skill1", userId, SkillVisibility.PUBLIC);
        setId(skill1, 1L);
        Skill skill2 = new Skill(1L, "skill2", "user-200", SkillVisibility.PRIVATE);
        setId(skill2, 2L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndStatus(1L, SkillStatus.ACTIVE)).thenReturn(List.of(skill1, skill2));

        // Act
        Page<Skill> result = service.listSkillsByNamespace(namespaceSlug, userId, userNsRoles, pageable);

        // Assert
        assertEquals(1, result.getTotalElements());
        assertEquals("skill1", result.getContent().get(0).getSlug());
    }

    @Test
    void testGetSkillDetail_ShouldHideOtherUsersUnpublishedSkill() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String viewerId = "user-300";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.ADMIN);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill unpublishedSkill = new Skill(1L, skillSlug, "user-200", SkillVisibility.PUBLIC);
        setId(unpublishedSkill, 1L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(unpublishedSkill));

        assertThrows(DomainBadRequestException.class, () ->
                service.getSkillDetail(namespaceSlug, skillSlug, viewerId, userNsRoles));
    }

    @Test
    void testListSkillsByNamespace_ShouldHideOtherUsersUnpublishedSkills() throws Exception {
        String namespaceSlug = "test-ns";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);
        Pageable pageable = PageRequest.of(0, 10);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill ownUnpublishedSkill = new Skill(1L, "own-skill", userId, SkillVisibility.PUBLIC);
        setId(ownUnpublishedSkill, 1L);
        Skill othersUnpublishedSkill = new Skill(1L, "other-skill", "user-200", SkillVisibility.PUBLIC);
        setId(othersUnpublishedSkill, 2L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndStatus(1L, SkillStatus.ACTIVE))
                .thenReturn(List.of(ownUnpublishedSkill, othersUnpublishedSkill));

        Page<Skill> result = service.listSkillsByNamespace(namespaceSlug, userId, userNsRoles, pageable);

        assertEquals(1, result.getTotalElements());
        assertEquals("own-skill", result.getContent().get(0).getSlug());
    }

    @Test
    void testListSkillsByNamespace_ShouldHideHiddenSkillsFromRegularUsers() throws Exception {
        String namespaceSlug = "test-ns";
        String userId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of();
        Pageable pageable = PageRequest.of(0, 10);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill visibleSkill = new Skill(1L, "visible-skill", "user-200", SkillVisibility.PUBLIC);
        setId(visibleSkill, 1L);
        visibleSkill.setLatestVersionId(11L);
        Skill hiddenSkill = new Skill(1L, "hidden-skill", "user-300", SkillVisibility.PUBLIC);
        setId(hiddenSkill, 2L);
        hiddenSkill.setLatestVersionId(12L);
        hiddenSkill.setHidden(true);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndStatus(1L, SkillStatus.ACTIVE))
                .thenReturn(List.of(visibleSkill, hiddenSkill));

        Page<Skill> result = service.listSkillsByNamespace(namespaceSlug, userId, userNsRoles, pageable);

        assertEquals(1, result.getTotalElements());
        assertEquals("visible-skill", result.getContent().get(0).getSlug());
    }

    @Test
    void testListFiles() throws Exception {
        // Arrange
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.0.0";

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion skillVersion = new SkillVersion(1L, version, "user-100");
        setId(skillVersion, 1L);
        skillVersion.setStatus(SkillVersionStatus.PUBLISHED);
        SkillFile file1 = new SkillFile(1L, "file1.txt", 100L, "text/plain", "hash1", "key1");
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(skillVersion));
        when(skillFileRepository.findByVersionId(1L)).thenReturn(List.of(file1));
        when(objectStorageService.exists("key1")).thenReturn(true);

        // Act
        List<SkillFile> result = service.listFiles(namespaceSlug, skillSlug, version, "user-100", userNsRoles);

        // Assert
        assertEquals(1, result.size());
        assertEquals("file1.txt", result.get(0).getFilePath());
    }

    @Test
    void testListFiles_ShouldRejectDraftVersion() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.0.0";
        String callerId = "user-999";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(1L);
        SkillVersion skillVersion = new SkillVersion(1L, version, "user-100");
        setId(skillVersion, 1L);
        skillVersion.setStatus(SkillVersionStatus.DRAFT);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(skillVersion));

        assertThrows(DomainBadRequestException.class, () ->
                service.listFiles(namespaceSlug, skillSlug, version, callerId, userNsRoles));
    }

    @Test
    void testGetFileContent_ShouldTranslateMissingStorageObject() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.0.0";
        String filePath = "SKILL.md";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion skillVersion = new SkillVersion(1L, version, "user-100");
        setId(skillVersion, 1L);
        skillVersion.setStatus(SkillVersionStatus.PUBLISHED);
        SkillFile file = new SkillFile(1L, filePath, 100L, "text/markdown", "hash1", "skills/1/1/SKILL.md");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(skillVersion));
        when(skillFileRepository.findByVersionIdAndFilePath(1L, filePath)).thenReturn(Optional.of(file));
        when(objectStorageService.exists(file.getStorageKey())).thenReturn(true);
        when(objectStorageService.getObject(file.getStorageKey()))
                .thenThrow(new UncheckedIOException(new java.io.FileNotFoundException(file.getStorageKey())));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.getFileContent(namespaceSlug, skillSlug, version, filePath, "user-100", userNsRoles));

        assertEquals("error.skill.file.notFound", ex.messageCode());
        assertArrayEquals(new Object[]{filePath}, ex.messageArgs());
        verify(skillFileRepository, never()).findByVersionId(1L);
    }

    @Test
    void testGetFileContentByVersionId_ShouldReadOnlySelectedFile() throws Exception {
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner");
        setId(version, 1L);
        SkillFile file = new SkillFile(1L, "SKILL.md", 12L, "text/markdown", "hash", "skill-key");
        when(skillVersionRepository.findById(1L)).thenReturn(Optional.of(version));
        when(skillFileRepository.findByVersionIdAndFilePath(1L, "SKILL.md")).thenReturn(Optional.of(file));
        when(objectStorageService.exists("skill-key")).thenReturn(true);
        when(objectStorageService.getObject("skill-key")).thenReturn(new ByteArrayInputStream("# Skill".getBytes()));

        try (InputStream content = service.getFileContentByVersionId(1L, "SKILL.md")) {
            assertEquals("# Skill", new String(content.readAllBytes()));
        }
        verify(skillFileRepository, never()).findByVersionId(1L);
        verify(objectStorageService, times(1)).exists("skill-key");
    }

    @Test
    void testGetReviewSkillSnapshot_ShouldNotCheckEveryStoredFile() throws Exception {
        Skill skill = new Skill(1L, "sample", "owner", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner");
        setId(version, 2L);
        version.setStatus(SkillVersionStatus.PENDING_REVIEW);
        SkillFile documentation = new SkillFile(2L, "README.md", 8L, "text/markdown", "hash", "readme-key");
        SkillFile other = new SkillFile(2L, "references/example.md", 8L, "text/markdown", "hash", "other-key");
        when(skillVersionRepository.findById(2L)).thenReturn(Optional.of(version));
        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(userAccountRepository.findById("owner")).thenReturn(Optional.empty());
        when(skillVersionRepository.findBySkillId(1L)).thenReturn(List.of(version));
        when(skillFileRepository.findByVersionId(2L)).thenReturn(List.of(documentation, other));
        when(objectStorageService.exists("readme-key")).thenReturn(true);
        when(objectStorageService.getObject("readme-key")).thenReturn(new ByteArrayInputStream("# Sample".getBytes()));

        SkillQueryService.ReviewSkillSnapshotDTO snapshot = service.getReviewSkillSnapshot(2L);

        assertEquals(2, snapshot.files().size());
        assertEquals("# Sample", snapshot.documentationContent());
        verify(objectStorageService, never()).exists("other-key");
    }

    @Test
    void reviewDocumentationPreviewRejectsOversizedStreamEvenWhenRecordedSizeIsSmall() throws Exception {
        Skill skill = new Skill(1L, "sample", "owner", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner");
        setId(version, 2L);
        SkillFile documentation = new SkillFile(2L, "README.md", 1L, "text/markdown", "hash", "readme-key");
        when(skillVersionRepository.findById(2L)).thenReturn(Optional.of(version));
        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(userAccountRepository.findById("owner")).thenReturn(Optional.empty());
        when(skillVersionRepository.findBySkillId(1L)).thenReturn(List.of(version));
        when(skillFileRepository.findByVersionId(2L)).thenReturn(List.of(documentation));
        when(objectStorageService.exists("readme-key")).thenReturn(true);
        when(objectStorageService.getObject("readme-key"))
                .thenReturn(new ByteArrayInputStream(new byte[256 * 1024 + 1]));

        var snapshot = service.getReviewSkillSnapshot(2L, true);

        assertEquals("README.md", snapshot.documentationPath());
        assertNull(snapshot.documentationContent());
        assertEquals(1, snapshot.files().size());
    }

    @Test
    void testListFiles_ShouldHideEntriesWhoseStorageObjectIsMissing() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.0.0";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion skillVersion = new SkillVersion(1L, version, "user-100");
        setId(skillVersion, 1L);
        skillVersion.setStatus(SkillVersionStatus.PUBLISHED);
        SkillFile availableFile = new SkillFile(1L, "SKILL.md", 100L, "text/markdown", "hash1", "skills/1/1/SKILL.md");
        SkillFile missingFile = new SkillFile(1L, "_meta.json", 100L, "application/json", "hash2", "skills/1/1/_meta.json");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(skillVersion));
        when(skillFileRepository.findByVersionId(1L)).thenReturn(List.of(availableFile, missingFile));
        when(objectStorageService.exists("skills/1/1/SKILL.md")).thenReturn(true);
        when(objectStorageService.exists("skills/1/1/_meta.json")).thenReturn(false);

        List<SkillFile> result = service.listFiles(namespaceSlug, skillSlug, version, "user-100", userNsRoles);

        assertEquals(1, result.size());
        assertEquals("SKILL.md", result.get(0).getFilePath());
    }

    @Test
    void testIsDownloadAvailable_ShouldReturnFalseWhenBundleIsMissing() throws Exception {
        SkillVersion version = new SkillVersion(1L, "1.0.0", "user-100");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(false);

        assertFalse(service.isDownloadAvailable(version));
    }

    @Test
    void testIsDownloadAvailable_ShouldReturnTrueWhenPublishedVersionHasFiles() throws Exception {
        SkillVersion version = new SkillVersion(1L, "1.0.0", "user-100");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);

        assertTrue(service.isDownloadAvailable(version));
    }

    @Test
    void testIsDownloadAvailable_ShouldReturnFalseWhenVersionIsYanked() throws Exception {
        SkillVersion version = new SkillVersion(1L, "1.0.0", "user-100");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        version.setYankedAt(Instant.parse("2026-06-12T00:00:00Z"));

        assertFalse(service.isDownloadAvailable(version));
    }

    @Test
    void testIsDownloadAvailable_ShouldNotHitObjectStorageForListSignals() throws Exception {
        SkillVersion version = new SkillVersion(1L, "1.0.0", "user-100");
        setId(version, 10L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);

        assertTrue(service.isDownloadAvailable(version));
        verifyNoInteractions(objectStorageService, skillFileRepository);
    }

    @Test
    void testGetVersionDetail_ShouldReturnMetadataPayload() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.0.0";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion skillVersion = new SkillVersion(1L, version, "user-100");
        setId(skillVersion, 10L);
        skillVersion.setStatus(SkillVersionStatus.PUBLISHED);
        skillVersion.setParsedMetadataJson("{\"name\":\"test-skill\"}");
        skillVersion.setManifestJson("[{\"path\":\"SKILL.md\"}]");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(skillVersion));

        SkillQueryService.SkillVersionDetailDTO result = service.getVersionDetail(
                namespaceSlug,
                skillSlug,
                version,
                "user-100",
                userNsRoles
        );

        assertEquals("{\"name\":\"test-skill\"}", result.parsedMetadataJson());
        assertEquals("[{\"path\":\"SKILL.md\"}]", result.manifestJson());
    }

    @Test
    void testListFilesByTag_ShouldResolveLatestTag() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);
        SkillVersion latestVersion = new SkillVersion(1L, "1.1.0", "user-100");
        setId(latestVersion, 11L);
        latestVersion.setStatus(SkillVersionStatus.PUBLISHED);
        SkillFile file = new SkillFile(11L, "README.md", 12L, "text/markdown", "hash", "storage-key");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(latestVersion));
        when(skillFileRepository.findByVersionId(11L)).thenReturn(List.of(file));
        when(objectStorageService.exists("storage-key")).thenReturn(true);

        List<SkillFile> result = service.listFilesByTag(namespaceSlug, skillSlug, "latest", "user-100", userNsRoles);

        assertEquals(1, result.size());
        assertEquals("README.md", result.get(0).getFilePath());
    }

    @Test
    void testListVersions_ShouldIncludePendingAndRejectedForLifecycleManagers() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String ownerId = "user-100";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.OWNER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        SkillVersion published = new SkillVersion(1L, "1.0.0", ownerId);
        setId(published, 10L);
        published.setStatus(SkillVersionStatus.PUBLISHED);
        published.setPublishedAt(java.time.Instant.parse("2026-03-01T10:00:00Z"));

        SkillVersion pending = new SkillVersion(1L, "1.1.0", ownerId);
        setId(pending, 11L);
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);

        SkillVersion rejected = new SkillVersion(1L, "1.2.0", ownerId);
        setId(rejected, 12L);
        rejected.setStatus(SkillVersionStatus.REJECTED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillId(1L)).thenReturn(List.of(pending, published, rejected));

        Page<SkillVersion> result = service.listVersions(namespaceSlug, skillSlug, ownerId, userNsRoles, PageRequest.of(0, 20));

        assertEquals(List.of("1.0.0", "1.2.0", "1.1.0"),
                result.getContent().stream().map(SkillVersion::getVersion).toList());
    }

    @Test
    void testResolveVersion_ShouldReturnLatestWhenHashDoesNotMatch() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(10L);

        SkillVersion version100 = new SkillVersion(1L, "1.0.0", "user-100");
        setId(version100, 9L);
        version100.setStatus(SkillVersionStatus.PUBLISHED);
        version100.setDownloadReady(true);
        SkillVersion version110 = new SkillVersion(1L, "1.1.0", "user-100");
        setId(version110, 10L);
        version110.setStatus(SkillVersionStatus.PUBLISHED);
        version110.setDownloadReady(true);

        SkillFile version100File = new SkillFile(9L, "SKILL.md", 10L, "text/markdown", "hash100", "key100");
        SkillFile version110File = new SkillFile(10L, "SKILL.md", 10L, "text/markdown", "hash110", "key110");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED))
                .thenReturn(List.of(version100, version110));
        when(skillVersionRepository.findById(10L)).thenReturn(Optional.of(version110));
        when(skillFileRepository.findByVersionId(9L)).thenReturn(List.of(version100File));
        when(skillFileRepository.findByVersionId(10L)).thenReturn(List.of(version110File));

        SkillQueryService.ResolvedVersionDTO result = service.resolveVersion(
                namespaceSlug,
                skillSlug,
                null,
                null,
                "sha256:does-not-match",
                "user-100",
                userNsRoles
        );

        assertEquals("1.1.0", result.version());
        assertEquals(Boolean.FALSE, result.matched());
        assertTrue(result.downloadUrl().contains("/versions/1.1.0/download"));
    }

    @Test
    void testResolveVersion_ShouldEncodeDownloadUrlPathSegments() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "smoke-skill-two";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Global", "user-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "user-100", SkillVisibility.PUBLIC);
        setId(skill, 3L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion version = new SkillVersion(3L, "1.0.0 beta", "user-100");
        setId(version, 11L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        SkillFile file = new SkillFile(11L, "SKILL.md", 10L, "text/markdown", "hash", "key");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(version));
        when(skillVersionRepository.findBySkillIdAndStatus(3L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of(version));
        when(skillFileRepository.findByVersionId(11L)).thenReturn(List.of(file));

        SkillQueryService.ResolvedVersionDTO result = service.resolveVersion(
                namespaceSlug,
                skillSlug,
                null,
                null,
                null,
                null,
                userNsRoles
        );

        assertEquals("/api/v1/skills/global/smoke-skill-two/versions/1.0.0%20beta/download?skillId=3", result.downloadUrl());
    }

    @Test
    void testResolveVersionById_ShouldKeepTheExactSelectedOwnerWhenSlugsCollide() throws Exception {
        Namespace namespace = new Namespace("team", "Team", "owner-1");
        setId(namespace, 1L);
        Skill selected = new Skill(1L, "shared", "other-owner", SkillVisibility.PUBLIC);
        setId(selected, 22L);
        selected.setStatus(SkillStatus.ACTIVE);
        selected.setLatestVersionId(220L);
        SkillVersion selectedVersion = new SkillVersion(22L, "1.0.0", "other-owner");
        setId(selectedVersion, 220L);
        selectedVersion.setStatus(SkillVersionStatus.PUBLISHED);
        selectedVersion.setDownloadReady(true);
        SkillFile file = new SkillFile(220L, "SKILL.md", 10L, "text/markdown", "hash", "key");

        when(skillVersionRepository.findById(220L)).thenReturn(Optional.of(selectedVersion));
        when(skillRepository.findById(22L)).thenReturn(Optional.of(selected));
        when(namespaceRepository.findById(1L)).thenReturn(Optional.of(namespace));
        when(skillFileRepository.findByVersionId(220L)).thenReturn(List.of(file));

        SkillQueryService.ResolvedVersionDTO result = service.resolveVersionById(
                220L, "current-owner", Map.of(1L, NamespaceRole.MEMBER), Set.of());

        assertEquals(22L, result.skillId());
        assertEquals(220L, result.versionId());
        assertEquals("team", result.namespace());
        assertEquals("shared", result.slug());
        verify(skillRepository, never()).findByNamespaceIdAndSlug(anyLong(), anyString());
    }

    @Test
    void testResolveVersionById_ShouldAllowSuperAdminToSelectPrivatePublishedSkill() throws Exception {
        Namespace namespace = new Namespace("team", "Team", "namespace-owner");
        setId(namespace, 1L);
        Skill selected = new Skill(1L, "private-member", "skill-owner", SkillVisibility.PRIVATE);
        setId(selected, 22L);
        selected.setStatus(SkillStatus.ACTIVE);
        selected.setLatestVersionId(220L);
        SkillVersion selectedVersion = new SkillVersion(22L, "1.0.0", "skill-owner");
        setId(selectedVersion, 220L);
        selectedVersion.setStatus(SkillVersionStatus.PUBLISHED);
        selectedVersion.setDownloadReady(true);
        SkillFile file = new SkillFile(220L, "SKILL.md", 10L, "text/markdown", "hash", "key");

        when(skillVersionRepository.findById(220L)).thenReturn(Optional.of(selectedVersion));
        when(skillRepository.findById(22L)).thenReturn(Optional.of(selected));
        when(namespaceRepository.findById(1L)).thenReturn(Optional.of(namespace));
        when(skillFileRepository.findByVersionId(220L)).thenReturn(List.of(file));

        SkillQueryService.ResolvedVersionDTO result = service.resolveVersionById(
                220L, "super-admin", Map.of(), Set.of("SUPER_ADMIN"));

        assertEquals(220L, result.versionId());
        assertEquals("private-member", result.slug());
    }

    @Test
    void testResolveVersion_ShouldRejectDownloadUnavailableLatestVersion() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "not-ready";

        Namespace namespace = new Namespace(namespaceSlug, "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 3L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion version = new SkillVersion(3L, "1.0.0", "owner-1");
        setId(version, 11L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(false);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(3L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of(version));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.resolveVersion(namespaceSlug, skillSlug, null, null, null, null, Map.of()));

        assertEquals("error.skill.version.notDownloadable", ex.messageCode());
        assertArrayEquals(new Object[]{"1.0.0"}, ex.messageArgs());
    }

    @Test
    void testResolveVersion_ShouldRejectSkillWithoutLatest() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "missing-latest";

        Namespace namespace = new Namespace(namespaceSlug, "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 3L);
        skill.setStatus(SkillStatus.ACTIVE);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.resolveVersion(namespaceSlug, skillSlug, null, null, null, null, Map.of()));

        assertEquals("error.skill.notFound", ex.messageCode());
        assertArrayEquals(new Object[]{skillSlug}, ex.messageArgs());
    }

    @Test
    void testResolveVersion_ShouldRejectYankedLatestVersion() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "yanked-latest";

        Namespace namespace = new Namespace(namespaceSlug, "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 3L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion version = new SkillVersion(3L, "1.0.0", "owner-1");
        setId(version, 11L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        version.setYankedAt(Instant.parse("2026-06-12T00:00:00Z"));

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(3L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of(version));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.resolveVersion(namespaceSlug, skillSlug, null, null, null, null, Map.of()));

        assertEquals("error.skill.version.notDownloadable", ex.messageCode());
        assertArrayEquals(new Object[]{"1.0.0"}, ex.messageArgs());
    }

    @Test
    void testResolveVersion_ShouldRejectDownloadUnavailableExplicitVersion() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "explicit-not-ready";

        Namespace namespace = new Namespace(namespaceSlug, "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 3L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion version = new SkillVersion(3L, "1.0.0", "owner-1");
        setId(version, 11L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(false);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(3L, "1.0.0")).thenReturn(Optional.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.resolveVersion(namespaceSlug, skillSlug, "1.0.0", null, null, null, Map.of()));

        assertEquals("error.skill.version.notDownloadable", ex.messageCode());
        assertArrayEquals(new Object[]{"1.0.0"}, ex.messageArgs());
    }

    @Test
    void testResolveVersion_ShouldRejectDownloadUnavailableTaggedVersion() throws Exception {
        String namespaceSlug = "global";
        String skillSlug = "tag-not-ready";

        Namespace namespace = new Namespace(namespaceSlug, "Global", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 3L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion version = new SkillVersion(3L, "1.0.0", "owner-1");
        setId(version, 11L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(false);
        SkillTag tag = new SkillTag(3L, "stable", 11L, "owner-1");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillTagRepository.findBySkillIdAndTagName(3L, "stable")).thenReturn(Optional.of(tag));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class, () ->
                service.resolveVersion(namespaceSlug, skillSlug, null, "stable", null, null, Map.of()));

        assertEquals("error.skill.version.notDownloadable", ex.messageCode());
        assertArrayEquals(new Object[]{"1.0.0"}, ex.messageArgs());
    }

    @Test
    void testResolveVersion_ShouldRejectAnonymousHiddenPrivateArchivedAndUnpublishedSkills() throws Exception {
        Namespace activeNamespace = new Namespace("global", "Global", "owner-1");
        setId(activeNamespace, 1L);
        Namespace archivedNamespace = new Namespace("archived", "Archived", "owner-1");
        setId(archivedNamespace, 2L);
        archivedNamespace.setStatus(NamespaceStatus.ARCHIVED);

        Skill hiddenSkill = new Skill(1L, "hidden", "owner-1", SkillVisibility.PUBLIC);
        setId(hiddenSkill, 10L);
        hiddenSkill.setStatus(SkillStatus.ACTIVE);
        hiddenSkill.setLatestVersionId(101L);
        hiddenSkill.setHidden(true);

        Skill privateSkill = new Skill(1L, "private", "owner-1", SkillVisibility.PRIVATE);
        setId(privateSkill, 11L);
        privateSkill.setStatus(SkillStatus.ACTIVE);
        privateSkill.setLatestVersionId(102L);

        Skill archivedSkill = new Skill(2L, "archived", "owner-1", SkillVisibility.PUBLIC);
        setId(archivedSkill, 12L);
        archivedSkill.setStatus(SkillStatus.ACTIVE);
        archivedSkill.setLatestVersionId(103L);

        Skill unpublishedSkill = new Skill(1L, "unpublished", "owner-1", SkillVisibility.PUBLIC);
        setId(unpublishedSkill, 13L);
        unpublishedSkill.setStatus(SkillStatus.ACTIVE);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(activeNamespace));
        when(namespaceRepository.findBySlug("archived")).thenReturn(Optional.of(archivedNamespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "hidden")).thenReturn(List.of(hiddenSkill));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "private")).thenReturn(List.of(privateSkill));
        when(skillRepository.findByNamespaceIdAndSlug(2L, "archived")).thenReturn(List.of(archivedSkill));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "unpublished")).thenReturn(List.of(unpublishedSkill));

        assertThrows(DomainBadRequestException.class, () ->
                service.resolveVersion("global", "hidden", null, null, null, null, Map.of()));
        assertThrows(DomainForbiddenException.class, () ->
                service.resolveVersion("global", "private", null, null, null, null, Map.of()));
        assertThrows(DomainForbiddenException.class, () ->
                service.resolveVersion("archived", "archived", null, null, null, null, Map.of()));
        assertThrows(DomainBadRequestException.class, () ->
                service.resolveVersion("global", "unpublished", null, null, null, null, Map.of()));
    }

    @Test
    void testResolveVersion_ShouldRejectAnonymousPrivateAndNamespaceOnlyWhenRolesAreMissing() throws Exception {
        Namespace namespace = new Namespace("global", "Global", "owner-1");
        setId(namespace, 1L);

        Skill privateSkill = new Skill(1L, "private", "owner-1", SkillVisibility.PRIVATE);
        setId(privateSkill, 11L);
        privateSkill.setStatus(SkillStatus.ACTIVE);
        privateSkill.setLatestVersionId(101L);

        Skill namespaceOnlySkill = new Skill(1L, "team-only", "owner-1", SkillVisibility.NAMESPACE_ONLY);
        setId(namespaceOnlySkill, 12L);
        namespaceOnlySkill.setStatus(SkillStatus.ACTIVE);
        namespaceOnlySkill.setLatestVersionId(102L);

        when(namespaceRepository.findBySlug("global")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "private")).thenReturn(List.of(privateSkill));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "team-only")).thenReturn(List.of(namespaceOnlySkill));

        assertThrows(DomainForbiddenException.class, () ->
                service.resolveVersion("global", "private", null, null, null, null, null));
        assertThrows(DomainForbiddenException.class, () ->
                service.resolveVersion("global", "team-only", null, null, null, null, null));
    }

    @Test
    void testGetSkillDetail_ShouldFlagLifecyclePermissionForOwner() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", userId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles);

        assertTrue(result.canManageLifecycle());
    }

    @Test
    void testGetSkillDetail_ShouldAllowPromotionForTeamOwnerOnPublishedSkill() throws Exception {
        String namespaceSlug = "team-ns";
        String skillSlug = "team-skill";
        String userId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Team NS", userId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion published = new SkillVersion(1L, "1.0.0", userId);
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(published));
        when(promotionRequestRepository.findBySourceSkillIdAndStatus(1L, ReviewTaskStatus.PENDING)).thenReturn(Optional.empty());

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles);

        assertNotNull(result.publishedVersion());
        assertEquals(11L, result.publishedVersion().id());
        assertTrue(result.canSubmitPromotion());
    }

    @Test
    void testGetSkillDetail_ShouldHidePromotionWhenPendingPromotionExists() throws Exception {
        String namespaceSlug = "team-ns";
        String skillSlug = "team-skill";
        String userId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Team NS", userId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion published = new SkillVersion(1L, "1.0.0", userId);
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(published));
        when(promotionRequestRepository.findBySourceSkillIdAndStatus(1L, ReviewTaskStatus.PENDING))
                .thenReturn(Optional.of(mock(com.iflytek.skillhub.domain.review.PromotionRequest.class)));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles);

        assertFalse(result.canSubmitPromotion());
    }

    @Test
    void testGetSkillDetail_ShouldAllowSubmittingAnotherVersionAfterInitialPromotion() throws Exception {
        String namespaceSlug = "team-ns";
        String skillSlug = "team-skill";
        String userId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Team NS", userId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion published = new SkillVersion(1L, "1.0.0", userId);
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(published));
        when(promotionRequestRepository.findBySourceSkillIdAndStatus(1L, ReviewTaskStatus.PENDING)).thenReturn(Optional.empty());

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles);

        assertTrue(result.canSubmitPromotion());
    }

    @Test
    void testGetSkillDetail_ShouldNotFlagLifecyclePermissionForRegularViewer() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "viewer-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion published = new SkillVersion(1L, "1.0.0", "owner-1");
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(published));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, userId, userNsRoles);

        assertFalse(result.canManageLifecycle());
        assertFalse(result.canSubmitPromotion());
    }

    @Test
    void testGetSkillDetail_ShouldNotGrantLifecyclePermissionToSuperAdminInPortal() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "super-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion published = new SkillVersion(1L, "1.0.0", "owner-1");
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(published));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(
                namespaceSlug, skillSlug, userId, userNsRoles, Set.of("SUPER_ADMIN"));

        assertFalse(result.canManageLifecycle());
        assertFalse(result.canSubmitPromotion());
        assertEquals("PUBLISHED", result.resolutionMode());
    }

    @Test
    void testGetSkillDetail_ShouldNotGrantPrivateVisibilityToSuperAdminInPortal() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "super-1";

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PRIVATE);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));

        assertThrows(DomainForbiddenException.class, () ->
                service.getSkillDetail(namespaceSlug, skillSlug, userId, Map.of(), Set.of("SUPER_ADMIN")));
    }

    @Test
    void testGetSkillDetail_ShouldRejectAnonymousTeamPrivateAndNamespaceOnlySkills() throws Exception {
        Namespace namespace = new Namespace("team", "Team", "owner-1");
        setId(namespace, 1L);
        Skill privateSkill = new Skill(1L, "private", "owner-1", SkillVisibility.PRIVATE);
        privateSkill.setLatestVersionId(11L);
        Skill namespaceOnlySkill = new Skill(1L, "team-only", "owner-1", SkillVisibility.NAMESPACE_ONLY);
        namespaceOnlySkill.setLatestVersionId(12L);

        when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "private")).thenReturn(List.of(privateSkill));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "team-only")).thenReturn(List.of(namespaceOnlySkill));

        assertThrows(DomainForbiddenException.class, () ->
                service.getSkillDetail("team", "private", null, Map.of()));
        assertThrows(DomainForbiddenException.class, () ->
                service.getSkillDetail("team", "team-only", null, Map.of()));
        verifyNoInteractions(skillVersionRepository);
    }

    @Test
    void testGetSkillDetail_ShouldPreferPendingVersionForOwnerPreview() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String ownerId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(12L);

        SkillVersion pending = new SkillVersion(1L, "1.1.0", ownerId);
        setId(pending, 12L);
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(12L)).thenReturn(Optional.of(pending));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED))
                .thenReturn(List.of());
        when(skillVersionRepository.findBySkillId(1L))
                .thenReturn(List.of(pending));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, ownerId, userNsRoles);

        assertNotNull(result.headlineVersion());
        assertEquals("1.1.0", result.headlineVersion().version());
        assertEquals("PENDING_REVIEW", result.headlineVersion().status());
        assertEquals("OWNER_PREVIEW", result.resolutionMode());
        assertFalse(result.canInteract());
    }

    @Test
    void testGetSkillDetail_ShouldKeepPublishedVersionWhenSkillAlreadyPublic() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String ownerId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(11L);

        SkillVersion published = new SkillVersion(1L, "1.0.0", ownerId);
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);

        SkillVersion pending = new SkillVersion(1L, "1.1.0", ownerId);
        setId(pending, 12L);
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(published));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, ownerId, userNsRoles);

        assertNotNull(result.headlineVersion());
        assertEquals("1.0.0", result.headlineVersion().version());
        assertEquals("PUBLISHED", result.headlineVersion().status());
        assertEquals("PUBLISHED", result.resolutionMode());
        assertTrue(result.canInteract());
    }

    @Test
    void testGetSkillDetail_ShouldDisableInteractionForArchivedSkill() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String ownerId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ARCHIVED);
        skill.setLatestVersionId(11L);

        SkillVersion published = new SkillVersion(1L, "1.0.0", ownerId);
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(11L)).thenReturn(Optional.of(published));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, ownerId, userNsRoles);

        assertNotNull(result.headlineVersion());
        assertEquals("PUBLISHED", result.headlineVersion().status());
        assertFalse(result.canInteract());
    }

    @Test
    void testGetSkillDetail_ShouldKeepInteractionForActiveSkillWithoutHeadlineVersion() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String ownerId = "owner-1";

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(
                namespaceSlug, skillSlug, ownerId, Map.of());

        assertNull(result.headlineVersion());
        assertTrue(result.canInteract());
    }

    @Test
    void testGetSkillDetail_ShouldIncludeRejectedOwnerPreviewComment() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String ownerId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        skill.setLatestVersionId(12L);

        SkillVersion rejected = new SkillVersion(1L, "1.1.0", ownerId);
        setId(rejected, 12L);
        rejected.setStatus(SkillVersionStatus.REJECTED);

        ReviewTask reviewTask = new ReviewTask(12L, 1L, ownerId);
        reviewTask.setStatus(ReviewTaskStatus.REJECTED);
        reviewTask.setReviewComment("metadata missing");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findById(12L)).thenReturn(Optional.of(rejected));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of());
        when(skillVersionRepository.findBySkillId(1L)).thenReturn(List.of(rejected));
        when(reviewTaskRepository.findBySkillVersionIdAndStatus(12L, ReviewTaskStatus.REJECTED))
                .thenReturn(Optional.of(reviewTask));

        SkillQueryService.SkillDetailDTO result = service.getSkillDetail(namespaceSlug, skillSlug, ownerId, userNsRoles);

        assertNotNull(result.ownerPreviewVersion());
        assertEquals("REJECTED", result.ownerPreviewVersion().status());
        assertEquals("metadata missing", result.ownerPreviewReviewComment());
    }

    @Test
    void testGetVersionDetail_ShouldAllowPendingVersionForOwnerPreview() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.1.0";
        String ownerId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        SkillVersion pending = new SkillVersion(1L, version, ownerId);
        setId(pending, 11L);
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);
        pending.setParsedMetadataJson("{\"name\":\"test-skill\"}");
        pending.setManifestJson("[{\"path\":\"SKILL.md\"}]");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(pending));

        SkillQueryService.SkillVersionDetailDTO result = service.getVersionDetail(
                namespaceSlug,
                skillSlug,
                version,
                ownerId,
                userNsRoles
        );

        assertEquals("PENDING_REVIEW", result.status());
        assertEquals("{\"name\":\"test-skill\"}", result.parsedMetadataJson());
    }

    @Test
    void testListFiles_ShouldAllowPendingVersionForOwnerPreview() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.1.0";
        String ownerId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", ownerId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, ownerId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion pending = new SkillVersion(1L, version, ownerId);
        setId(pending, 11L);
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);
        SkillFile file = new SkillFile(11L, "README.md", 12L, "text/markdown", "hash", "storage-key");

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(pending));
        when(skillFileRepository.findByVersionId(11L)).thenReturn(List.of(file));
        when(objectStorageService.exists("storage-key")).thenReturn(true);

        List<SkillFile> result = service.listFiles(namespaceSlug, skillSlug, version, ownerId, userNsRoles);

        assertEquals(1, result.size());
        assertEquals("README.md", result.get(0).getFilePath());
    }

    @Test
    void testGetVersionDetail_ShouldRejectPendingVersionForNonOwner() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String version = "1.1.0";
        String viewerId = "viewer-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        SkillVersion pending = new SkillVersion(1L, version, "owner-1");
        setId(pending, 11L);
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);
        skill.setLatestVersionId(10L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndVersion(1L, version)).thenReturn(Optional.of(pending));

        assertThrows(DomainBadRequestException.class, () ->
                service.getVersionDetail(namespaceSlug, skillSlug, version, viewerId, userNsRoles));
    }

    @Test
    void testListVersions_ShouldIncludeDraftAndRejectedForLifecycleManagers() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "owner-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of();

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", userId);
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, userId, SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        SkillVersion published = new SkillVersion(1L, "1.0.0", userId);
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);
        SkillVersion draft = new SkillVersion(1L, "1.1.0", userId);
        setId(draft, 12L);
        draft.setStatus(SkillVersionStatus.DRAFT);
        SkillVersion rejected = new SkillVersion(1L, "1.2.0", userId);
        setId(rejected, 13L);
        rejected.setStatus(SkillVersionStatus.REJECTED);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillId(1L)).thenReturn(List.of(rejected, draft, published));

        Page<SkillVersion> result = service.listVersions(
                namespaceSlug,
                skillSlug,
                userId,
                userNsRoles,
                PageRequest.of(0, 10)
        );

        assertEquals(List.of("1.0.0", "1.2.0", "1.1.0"),
                result.getContent().stream().map(SkillVersion::getVersion).toList());
    }

    @Test
    void testListVersions_ShouldOnlyReturnPublishedForRegularViewers() throws Exception {
        String namespaceSlug = "test-ns";
        String skillSlug = "test-skill";
        String userId = "viewer-1";
        Map<Long, NamespaceRole> userNsRoles = Map.of(1L, NamespaceRole.MEMBER);

        Namespace namespace = new Namespace(namespaceSlug, "Test NS", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, skillSlug, "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);

        SkillVersion published = new SkillVersion(1L, "1.0.0", "owner-1");
        setId(published, 11L);
        published.setStatus(SkillVersionStatus.PUBLISHED);
        skill.setLatestVersionId(11L);

        when(namespaceRepository.findBySlug(namespaceSlug)).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, skillSlug)).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).thenReturn(List.of(published));

        Page<SkillVersion> result = service.listVersions(
                namespaceSlug,
                skillSlug,
                userId,
                userNsRoles,
                PageRequest.of(0, 10)
        );

        assertEquals(List.of("1.0.0"),
                result.getContent().stream().map(SkillVersion::getVersion).toList());
    }

    @Test
    void downloadableVersionsShouldFilterBeforePaginationAndSortGlobally() throws Exception {
        Namespace namespace = new Namespace("team", "Team", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "demo", "owner-1", SkillVisibility.PUBLIC);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        SkillVersion oldest = downloadableVersion(10L, "1.0.0", "2026-01-01T00:00:00Z");
        SkillVersion newest = downloadableVersion(11L, "2.0.0", "2026-10-01T00:00:00Z");
        SkillVersion tied = downloadableVersion(12L, "2.0.1", "2026-10-01T00:00:00Z");
        SkillVersion unavailable = downloadableVersion(13L, "3.0.0", "2026-10-10T00:00:00Z");
        unavailable.setDownloadReady(false);
        SkillVersion yanked = downloadableVersion(14L, "4.0.0", "2026-10-11T00:00:00Z");
        yanked.setYankedAt(Instant.parse("2026-10-12T00:00:00Z"));
        SkillVersion undated = downloadableVersion(15L, "0.1.0", null);
        skill.setLatestVersionId(11L);
        when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(skill));
        when(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED))
                .thenReturn(List.of(oldest, unavailable, newest, yanked, undated, tied));

        Page<SkillVersion> first = service.listVersions("team", "demo", null, Map.of(), PageRequest.of(0, 2), true);
        Page<SkillVersion> second = service.listVersions("team", "demo", "owner-1", Map.of(), PageRequest.of(1, 2), true);
        Page<SkillVersion> empty = service.listVersions("team", "demo", null, Map.of(), PageRequest.of(2, 2), true);

        assertEquals(List.of("2.0.1", "2.0.0"), first.map(SkillVersion::getVersion).getContent());
        assertEquals(List.of("1.0.0", "0.1.0"), second.map(SkillVersion::getVersion).getContent());
        assertEquals(4, first.getTotalElements());
        assertEquals(4, second.getTotalElements());
        assertTrue(empty.isEmpty());
        assertEquals(4, empty.getTotalElements());
        verify(skillVersionRepository, never()).findBySkillId(1L);
        verifyNoInteractions(objectStorageService);
    }

    @Test
    void downloadableVersionsShouldPreservePrivateSkillAuthorization() throws Exception {
        Namespace namespace = new Namespace("team", "Team", "owner-1");
        setId(namespace, 1L);
        Skill skill = new Skill(1L, "demo", "owner-1", SkillVisibility.PRIVATE);
        setId(skill, 1L);
        skill.setStatus(SkillStatus.ACTIVE);
        when(namespaceRepository.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(List.of(skill));

        assertThrows(DomainBadRequestException.class, () -> service.listVersions(
                "team", "demo", null, Map.of(), PageRequest.of(0, 20), true));
        verifyNoInteractions(skillVersionRepository, objectStorageService);
    }

    private SkillVersion downloadableVersion(Long id, String name, String publishedAt) throws Exception {
        SkillVersion version = new SkillVersion(1L, name, "owner-1");
        setId(version, id);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setDownloadReady(true);
        version.setPublishedAt(publishedAt == null ? null : Instant.parse(publishedAt));
        return version;
    }

    private void setId(Object entity, Long id) throws Exception {
        Field idField = entity.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, id);
    }

    @Test
    void aNamespaceOwnedSkillWithoutOwnerIdStillLoadsItsDetail() throws Exception {
        Skill maintained = new Skill(1L, "maintained", "owner-1", SkillVisibility.NAMESPACE_ONLY);
        setId(maintained, 40L);
        maintained.setLatestVersionId(400L);
        maintained.convertToNamespaceOwned("maintainer-1");
        com.iflytek.skillhub.domain.namespace.Namespace namespace =
                new com.iflytek.skillhub.domain.namespace.Namespace("team", "Team", "owner-1");
        setId(namespace, 1L);
        when(namespaceRepository.findBySlug("team")).thenReturn(java.util.Optional.of(namespace));
        when(skillRepository.findByNamespaceIdAndSlug(1L, "maintained")).thenReturn(List.of(maintained));
        when(userAccountRepository.findById("maintainer-1"))
                .thenReturn(java.util.Optional.of(new UserAccount("maintainer-1", "Maintainer", null, null)));

        SkillQueryService.SkillDetailDTO detail = service.getSkillDetail(
                "team", "maintained", null, "maintainer-1",
                java.util.Map.of(1L, com.iflytek.skillhub.domain.namespace.NamespaceRole.MEMBER), java.util.Set.of());

        org.junit.jupiter.api.Assertions.assertEquals("Maintainer", detail.ownerDisplayName());
        org.junit.jupiter.api.Assertions.assertNull(detail.ownerId());
    }
}
