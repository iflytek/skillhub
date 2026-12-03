package com.iflytek.skillhub.service;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.review.PromotionRequest;
import com.iflytek.skillhub.domain.review.PromotionRequestRepository;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillStatus;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService;
import com.iflytek.skillhub.repository.StarredSkillQueryRepository;
import java.util.Map;
import com.iflytek.skillhub.domain.social.SkillSubscriptionRepository;
import com.iflytek.skillhub.repository.JpaMySkillQueryRepository;
import com.iflytek.skillhub.repository.HiddenSkillQueryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class MySkillAppServiceTest {

    @Mock
    private SkillRepository skillRepository;

    @Mock
    private NamespaceRepository namespaceRepository;

    @Mock
    private SkillVersionRepository skillVersionRepository;

    @Mock
    private StarredSkillQueryRepository starredSkillQueryRepository;

    @Mock
    private SkillSubscriptionRepository skillSubscriptionRepository;

    @Mock
    private PromotionRequestRepository promotionRequestRepository;

    @Mock
    private HiddenSkillQueryRepository hiddenSkillQueryRepository;

    private MySkillAppService service;
    private SkillLifecycleProjectionService skillLifecycleProjectionService;
    private JpaMySkillQueryRepository mySkillQueryRepository;

    @BeforeEach
    void setUp() {
        skillLifecycleProjectionService = new SkillLifecycleProjectionService(skillVersionRepository);
        mySkillQueryRepository = org.mockito.Mockito.spy(new JpaMySkillQueryRepository(
                namespaceRepository,
                promotionRequestRepository,
                skillLifecycleProjectionService,
                null,
                skill -> true
        ));
        var entityManager = org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class);
        var managementQuery = org.mockito.Mockito.mock(jakarta.persistence.Query.class);
        org.mockito.Mockito.lenient().when(entityManager.createNativeQuery(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(managementQuery);
        org.mockito.Mockito.lenient().when(managementQuery.setParameter(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(managementQuery);
        org.mockito.Mockito.lenient().when(managementQuery.getResultList()).thenReturn(List.of());
        ReflectionTestUtils.setField(mySkillQueryRepository, "entityManager", entityManager);
        // Owners in these tests are current members unless a test says otherwise.
        var ownerAccess = org.mockito.Mockito.mock(com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy.class);
        org.mockito.Mockito.lenient().when(ownerAccess.ownerRetainsAccess(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        var namespaceAccessService = org.mockito.Mockito.mock(
                com.iflytek.skillhub.domain.namespace.NamespaceAccessService.class);
        org.mockito.Mockito.lenient()
                .when(namespaceAccessService.rolesForUser(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.Map.of(101L, com.iflytek.skillhub.domain.namespace.NamespaceRole.MEMBER));
        service = new MySkillAppService(ownerAccess, skillRepository,
                skillVersionRepository,
                starredSkillQueryRepository,
                skillSubscriptionRepository,
                mySkillQueryRepository,
                hiddenSkillQueryRepository,
                skillLifecycleProjectionService,
                namespaceRepository,
                namespaceAccessService,
                null
        );
    }

    @Test
    void listMyStars_loadsAllPagesOfStars() {
        Skill secondSkill = new Skill(2L, "second-skill", "user-1", SkillVisibility.PUBLIC);
        secondSkill.setDisplayName("Second Skill");
        secondSkill.setSummary("second summary");
        ReflectionTestUtils.setField(secondSkill, "id", 2L);
        ReflectionTestUtils.setField(secondSkill, "starCount", 2);
        ReflectionTestUtils.setField(secondSkill, "namespaceId", 101L);
        ReflectionTestUtils.setField(secondSkill, "updatedAt", Instant.parse("2026-03-14T11:00:00Z"));

        given(starredSkillQueryRepository.findAccessible("user-1", Map.of(), Set.of(), PageRequest.of(1, 1)))
                .willReturn(new PageImpl<>(List.of(secondSkill), PageRequest.of(1, 1), 2));
        given(skillVersionRepository.findBySkillIdAndStatus(2L, SkillVersionStatus.PUBLISHED)).willReturn(List.of());
        given(skillVersionRepository.findBySkillId(2L)).willReturn(List.of());
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(new Namespace("team-ai", "Team AI", "user-1")));

        var suiteProjection = org.mockito.Mockito.mock(SkillSuiteMembershipProjectionService.class);
        ReflectionTestUtils.setField(service, "suiteMembershipProjection", suiteProjection);
        given(suiteProjection.enrich(org.mockito.ArgumentMatchers.anyList(), eq("user-1")))
                .willAnswer(invocation -> invocation.<List<com.iflytek.skillhub.dto.SkillSummaryResponse>>getArgument(0)
                        .stream().map(item -> item.withVisibleSuites(true)).toList());
        var stars = service.listMyStars("user-1", 1, 1, Map.of(), Set.of());
        assertThat(stars.items().getFirst().hasVisibleSuites()).isTrue();
        org.mockito.Mockito.verify(suiteProjection).enrich(org.mockito.ArgumentMatchers.anyList(), eq("user-1"));

        assertThat(stars.total()).isEqualTo(2);
        assertThat(stars.page()).isEqualTo(1);
        assertThat(stars.size()).isEqualTo(1);
        assertThat(stars.items()).extracting("slug").containsExactly("second-skill");
    }

    @Test
    void listMySkills_includes_pendingReviewVersionWhenNoPublishedPointerExists() {
        Skill skill = new Skill(101L, "draft-skill", "user-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Draft Skill");
        skill.setSummary("pending review");
        ReflectionTestUtils.setField(skill, "id", 1L);
        ReflectionTestUtils.setField(skill, "updatedAt", Instant.parse("2026-03-15T10:00:00Z"));

        SkillVersion pendingVersion = new SkillVersion(1L, "1.0.0", "user-1");
        pendingVersion.setStatus(SkillVersionStatus.PENDING_REVIEW);
        ReflectionTestUtils.setField(pendingVersion, "id", 11L);
        ReflectionTestUtils.setField(pendingVersion, "createdAt", Instant.parse("2026-03-15T09:30:00Z"));

        org.mockito.Mockito.doReturn(new PageImpl<>(List.of(skill), PageRequest.of(0, 10), 1))
                .when(mySkillQueryRepository).findOwnedReadableSkills(
                        "user-1", Set.of(101L), PageRequest.of(0, 10));
        given(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).willReturn(List.of());
        given(skillVersionRepository.findBySkillId(1L)).willReturn(List.of(pendingVersion));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(new Namespace("team-ai", "Team AI", "user-1")));

        var skills = service.listMySkills("user-1", 0, 10);

        assertThat(skills.items()).hasSize(1);
        assertThat(skills.items().get(0).headlineVersion()).isNotNull();
        assertThat(skills.items().get(0).headlineVersion().version()).isEqualTo("1.0.0");
        assertThat(skills.items().get(0).headlineVersion().status()).isEqualTo("PENDING_REVIEW");
        assertThat(skills.items().get(0).ownerPreviewVersion()).isNotNull();
        assertThat(skills.items().get(0).ownerPreviewVersion().id()).isEqualTo(11L);
        assertThat(skills.items().get(0).canSubmitPromotion()).isFalse();
    }

    @Test
    void listMySkills_marksTeamPublishedSkillAsPromotable() {
        Skill skill = new Skill(101L, "team-skill", "user-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Team Skill");
        skill.setSummary("published");
        ReflectionTestUtils.setField(skill, "id", 2L);
        ReflectionTestUtils.setField(skill, "updatedAt", Instant.parse("2026-03-15T11:00:00Z"));

        SkillVersion publishedVersion = new SkillVersion(2L, "1.2.0", "user-1");
        publishedVersion.setStatus(SkillVersionStatus.PUBLISHED);
        ReflectionTestUtils.setField(publishedVersion, "id", 22L);
        ReflectionTestUtils.setField(publishedVersion, "createdAt", Instant.parse("2026-03-15T10:30:00Z"));

        Namespace namespace = new Namespace("team-ai", "Team AI", "user-1");
        ReflectionTestUtils.setField(namespace, "id", 101L);

        org.mockito.Mockito.doReturn(new PageImpl<>(List.of(skill), PageRequest.of(0, 10), 1))
                .when(mySkillQueryRepository).findOwnedReadableSkills(
                        "user-1", Set.of(101L), PageRequest.of(0, 10));
        given(skillVersionRepository.findBySkillIdAndStatus(2L, SkillVersionStatus.PUBLISHED)).willReturn(List.of(publishedVersion));
        given(skillVersionRepository.findBySkillId(2L)).willReturn(List.of(publishedVersion));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace));
        given(promotionRequestRepository.findBySourceSkillIdAndStatus(2L, ReviewTaskStatus.PENDING)).willReturn(Optional.empty());

        var skills = service.listMySkills("user-1", 0, 10);

        assertThat(skills.items()).hasSize(1);
        assertThat(skills.items().get(0).publishedVersion()).isNotNull();
        assertThat(skills.items().get(0).publishedVersion().id()).isEqualTo(22L);
        assertThat(skills.items().get(0).headlineVersion()).isNotNull();
        assertThat(skills.items().get(0).headlineVersion().status()).isEqualTo("PUBLISHED");
        assertThat(skills.items().get(0).canSubmitPromotion()).isTrue();
    }

    @Test
    void listMySkills_hidesPromotionWhenPendingRequestExists() {
        Skill skill = new Skill(101L, "team-skill", "user-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Team Skill");
        ReflectionTestUtils.setField(skill, "id", 2L);

        SkillVersion publishedVersion = new SkillVersion(2L, "1.2.0", "user-1");
        publishedVersion.setStatus(SkillVersionStatus.PUBLISHED);
        ReflectionTestUtils.setField(publishedVersion, "id", 22L);
        ReflectionTestUtils.setField(publishedVersion, "createdAt", Instant.parse("2026-03-15T10:30:00Z"));

        Namespace namespace = new Namespace("team-ai", "Team AI", "user-1");
        ReflectionTestUtils.setField(namespace, "id", 101L);

        org.mockito.Mockito.doReturn(new PageImpl<>(List.of(skill), PageRequest.of(0, 10), 1))
                .when(mySkillQueryRepository).findOwnedReadableSkills(
                        "user-1", Set.of(101L), PageRequest.of(0, 10));
        given(skillVersionRepository.findBySkillIdAndStatus(2L, SkillVersionStatus.PUBLISHED)).willReturn(List.of(publishedVersion));
        given(skillVersionRepository.findBySkillId(2L)).willReturn(List.of(publishedVersion));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace));
        given(promotionRequestRepository.findBySourceSkillIdAndStatus(2L, ReviewTaskStatus.PENDING))
                .willReturn(Optional.of(new PromotionRequest(2L, 22L, 999L, "user-1")));

        var skills = service.listMySkills("user-1", 0, 10);

        assertThat(skills.items()).hasSize(1);
        assertThat(skills.items().get(0).canSubmitPromotion()).isFalse();
    }

    @Test
    void listMySkills_filtersPendingReviewForRegularUsers() {
        Skill pendingSkill = createSkill(1L, 101L, "pending-skill", "user-1");
        SkillVersion pendingVersion = createVersion(1L, 11L, "1.0.0", SkillVersionStatus.PENDING_REVIEW, "2026-03-15T09:30:00Z");

        org.mockito.Mockito.doReturn(new PageImpl<>(List.of(pendingSkill), PageRequest.of(0, 10), 1))
                .when(mySkillQueryRepository).findPendingSkills(
                        "user-1", null, null, Set.of(101L), PageRequest.of(0, 10));
        given(skillVersionRepository.findBySkillId(1L)).willReturn(List.of(pendingVersion));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace(101L, "team-ai")));

        var result = service.listMySkills("user-1", 0, 10, "PENDING_REVIEW", Set.of("USER"));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items()).extracting("slug").containsExactly("pending-skill");
    }

    @Test
    void listMySkills_listsHiddenSkillsAcrossOwnersOnlyForSuperAdmins() {
        Skill hiddenSkill = createSkill(3L, 101L, "hidden-skill", "publisher");
        hiddenSkill.setHidden(true);

        given(hiddenSkillQueryRepository.search(null, null, PageRequest.of(0, 10)))
                .willReturn(new PageImpl<>(List.of(hiddenSkill), PageRequest.of(0, 10), 1));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace(101L, "team-ai")));

        var regularUserResult = service.listMySkills("user-1", 0, 10, "HIDDEN", Set.of("USER"));
        var superAdminResult = service.listMySkills("user-1", 0, 10, "HIDDEN", Set.of("SUPER_ADMIN"));

        assertThat(regularUserResult.total()).isZero();
        assertThat(superAdminResult.total()).isEqualTo(1);
        assertThat(superAdminResult.items()).extracting("slug").containsExactly("hidden-skill");
    }

    @Test
    void listMySkills_doesNotExposeHiddenSkillsToSkillAdmins() {
        var result = service.listMySkills("skill-admin", 0, 10, "HIDDEN", Set.of("SKILL_ADMIN"));

        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
    }

    @Test
    void listMySkills_delegatesHiddenFilteringAndPaginationToQueryRepository() {
        Skill hiddenSkill = createSkill(7L, 101L, "hidden-agent", "publisher");
        hiddenSkill.setHidden(true);
        Namespace namespace = namespace(101L, "team-ai");
        PageRequest pageRequest = PageRequest.of(1, 5);

        given(namespaceRepository.findBySlug("team-ai")).willReturn(Optional.of(namespace));
        given(hiddenSkillQueryRepository.search("agent", 101L, pageRequest))
                .willReturn(new PageImpl<>(List.of(hiddenSkill), pageRequest, 6));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace));

        var result = service.listMySkills(
                "super-admin", 1, 5, "HIDDEN", " Agent ", "team-ai", Set.of("SUPER_ADMIN"));

        assertThat(result.total()).isEqualTo(6);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(5);
        assertThat(result.items()).extracting("slug").containsExactly("hidden-agent");
    }

    @Test
    void listMySkills_exposesRejectedOwnerPreviewInSummary() {
        Skill skill = createSkill(5L, 101L, "rejected-skill", "user-1");
        SkillVersion rejectedVersion = createVersion(5L, 55L, "1.1.0", SkillVersionStatus.REJECTED, "2026-03-15T09:30:00Z");

        org.mockito.Mockito.doReturn(new PageImpl<>(List.of(skill), PageRequest.of(0, 10), 1))
                .when(mySkillQueryRepository).findOwnedReadableSkills(
                        "user-1", Set.of(101L), PageRequest.of(0, 10));
        given(skillVersionRepository.findBySkillId(5L)).willReturn(List.of(rejectedVersion));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace(101L, "team-ai")));

        var result = service.listMySkills("user-1", 0, 10);

        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).ownerPreviewVersion()).isNotNull();
        assertThat(result.items().get(0).ownerPreviewVersion().status()).isEqualTo("REJECTED");
        assertThat(result.items().get(0).headlineVersion().status()).isEqualTo("REJECTED");
    }

    @Test
    void listMySkills_hidesStaleRejectedVersionOlderThanPublished() {
        Skill skill = createSkill(6L, 101L, "recovered-skill", "user-1");
        SkillVersion rejectedVersion = createVersion(6L, 60L, "1.0.0", SkillVersionStatus.REJECTED, "2026-03-15T09:30:00Z");
        SkillVersion publishedVersion = createVersion(6L, 61L, "2.0.0", SkillVersionStatus.PUBLISHED, "2026-03-16T09:30:00Z");

        org.mockito.Mockito.doReturn(new PageImpl<>(List.of(skill), PageRequest.of(0, 10), 1))
                .when(mySkillQueryRepository).findOwnedReadableSkills(
                        "user-1", Set.of(101L), PageRequest.of(0, 10));
        given(skillVersionRepository.findBySkillIdAndStatus(6L, SkillVersionStatus.PUBLISHED)).willReturn(List.of(publishedVersion));
        given(skillVersionRepository.findBySkillId(6L)).willReturn(List.of(rejectedVersion, publishedVersion));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace(101L, "team-ai")));

        var result = service.listMySkills("user-1", 0, 10);

        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).headlineVersion().status()).isEqualTo("PUBLISHED");
        assertThat(result.items().get(0).headlineVersion().version()).isEqualTo("2.0.0");
        assertThat(result.items().get(0).ownerPreviewVersion()).isNull();
    }

    @Test
    void listMySkills_filtersByKeywordAcrossDisplayNameSlugAndSummary() {
        Skill alpha = createSkill(1L, 101L, "alpha-tool", "user-1");
        alpha.setDisplayName("Alpha Assistant");
        Skill beta = createSkill(2L, 101L, "beta-tool", "user-1");
        beta.setDisplayName("Beta Tool");
        beta.setSummary("This tool helps with alpha testing");
        Skill gamma = createSkill(3L, 101L, "gamma-tool", "user-1");
        gamma.setDisplayName("Gamma Service");
        SkillVersion publishedVersion = createVersion(1L, 10L, "1.0.0", SkillVersionStatus.PUBLISHED, "2026-03-15T09:30:00Z");

        given(skillRepository.findByOwnerId("user-1")).willReturn(List.of(alpha, beta, gamma));
        given(skillVersionRepository.findBySkillId(1L)).willReturn(List.of(publishedVersion));
        given(skillVersionRepository.findBySkillId(2L)).willReturn(List.of());
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace(101L, "team-ai")));

        var result = service.listMySkills("user-1", 0, 10, null, "alpha", null, Set.of("USER"));

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.items()).extracting("slug")
                .containsExactlyInAnyOrder("alpha-tool", "beta-tool");
    }

    @Test
    void listMySkills_filtersByNamespaceSlug() {
        Skill aiSkill = createSkill(1L, 101L, "ai-tool", "user-1");
        Skill mlSkill = createSkill(2L, 102L, "ml-tool", "user-1");
        SkillVersion v1 = createVersion(1L, 10L, "1.0.0", SkillVersionStatus.PUBLISHED, "2026-03-15T09:30:00Z");

        given(skillRepository.findByOwnerId("user-1")).willReturn(List.of(aiSkill, mlSkill));
        given(skillVersionRepository.findBySkillId(1L)).willReturn(List.of(v1));
        given(namespaceRepository.findBySlug("team-ai")).willReturn(java.util.Optional.of(namespace(101L, "team-ai")));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace(101L, "team-ai")));

        var result = service.listMySkills("user-1", 0, 10, null, null, "team-ai", Set.of("USER"));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items()).extracting("slug").containsExactly("ai-tool");
    }

    @Test
    void listMySkills_returnsEmptyWhenNamespaceSlugNotFound() {
        Skill skill = createSkill(1L, 101L, "ai-tool", "user-1");

        given(skillRepository.findByOwnerId("user-1")).willReturn(List.of(skill));
        given(namespaceRepository.findBySlug("missing-namespace")).willReturn(java.util.Optional.empty());

        var result = service.listMySkills("user-1", 0, 10, null, null, "missing-namespace", Set.of("USER"));

        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
    }

    @Test
    void listMySkills_combinesKeywordNamespaceAndStatusFilters() {
        Skill aiAlpha = createSkill(1L, 101L, "ai-alpha", "user-1");
        aiAlpha.setDisplayName("AI Alpha");
        Skill aiBeta = createSkill(2L, 101L, "ai-beta", "user-1");
        aiBeta.setDisplayName("AI Beta");
        Skill mlAlpha = createSkill(3L, 102L, "ml-alpha", "user-1");
        mlAlpha.setDisplayName("ML Alpha");
        SkillVersion v1 = createVersion(1L, 10L, "1.0.0", SkillVersionStatus.PUBLISHED, "2026-03-15T09:30:00Z");
        SkillVersion v2 = createVersion(2L, 20L, "1.0.0", SkillVersionStatus.REJECTED, "2026-03-15T09:30:00Z");
        SkillVersion v3 = createVersion(3L, 30L, "1.0.0", SkillVersionStatus.PUBLISHED, "2026-03-15T09:30:00Z");

        given(skillRepository.findByOwnerId("user-1")).willReturn(List.of(aiAlpha, aiBeta, mlAlpha));
        given(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED)).willReturn(List.of(v1));
        given(skillVersionRepository.findBySkillId(1L)).willReturn(List.of(v1));
        given(namespaceRepository.findBySlug("team-ai")).willReturn(java.util.Optional.of(namespace(101L, "team-ai")));
        given(namespaceRepository.findByIdIn(List.of(101L))).willReturn(List.of(namespace(101L, "team-ai")));

        var result = service.listMySkills("user-1", 0, 10, "PUBLISHED", "alpha", "team-ai", Set.of("USER"));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items()).extracting("slug").containsExactly("ai-alpha");
    }


    private Skill createSkill(Long id, Long namespaceId, String slug, String ownerId) {
        Skill skill = new Skill(namespaceId, slug, ownerId, SkillVisibility.PUBLIC);
        skill.setDisplayName(slug);
        ReflectionTestUtils.setField(skill, "id", id);
        ReflectionTestUtils.setField(skill, "namespaceId", namespaceId);
        ReflectionTestUtils.setField(skill, "updatedAt", Instant.parse("2026-03-15T11:00:00Z"));
        ReflectionTestUtils.setField(skill, "ratingAvg", BigDecimal.ZERO);
        ReflectionTestUtils.setField(skill, "ratingCount", 0);
        ReflectionTestUtils.setField(skill, "downloadCount", 0L);
        ReflectionTestUtils.setField(skill, "starCount", 0);
        skill.setStatus(SkillStatus.ACTIVE);
        return skill;
    }

    private SkillVersion createVersion(Long skillId, Long id, String version, SkillVersionStatus status, String createdAt) {
        SkillVersion skillVersion = new SkillVersion(skillId, version, "user-1");
        skillVersion.setStatus(status);
        ReflectionTestUtils.setField(skillVersion, "id", id);
        ReflectionTestUtils.setField(skillVersion, "createdAt", Instant.parse(createdAt));
        return skillVersion;
    }

    private Namespace namespace(Long id, String slug) {
        Namespace namespace = new Namespace(slug, slug, "user-1");
        ReflectionTestUtils.setField(namespace, "id", id);
        return namespace;
    }
}
