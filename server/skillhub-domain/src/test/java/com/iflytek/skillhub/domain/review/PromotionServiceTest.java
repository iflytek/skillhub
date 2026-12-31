package com.iflytek.skillhub.domain.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.event.SkillPublishedEvent;
import com.iflytek.skillhub.domain.governance.GovernanceNotificationService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.skill.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PromotionServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-18T11:00:00Z"), ZoneOffset.UTC);

    @Mock private PromotionRequestRepository promotionRequestRepository;
    @Mock private SkillRepository skillRepository;
    @Mock private SkillVersionRepository skillVersionRepository;
    @Mock private SkillFileRepository skillFileRepository;
    @Mock private NamespaceRepository namespaceRepository;
    @Mock private NamespaceMemberRepository namespaceMemberRepository;
    @Mock private ReviewPermissionChecker permissionChecker;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private GovernanceNotificationService governanceNotificationService;
    @Mock private EntityManager entityManager;
    @Mock private com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy ownerAccess;

    private PromotionService promotionService;

    private static final Long SOURCE_SKILL_ID = 10L;
    private static final Long SOURCE_VERSION_ID = 20L;
    private static final Long TARGET_NAMESPACE_ID = 30L;
    private static final String USER_ID = "user-100";
    private static final String REVIEWER_ID = "user-200";
    private static final Long PROMOTION_ID = 1L;
    private static final Long NEW_SKILL_ID = 50L;
    private static final Long NEW_VERSION_ID = 60L;

    @BeforeEach
    void setUp() {
        promotionService = new PromotionService(ownerAccess, promotionRequestRepository, skillRepository, skillVersionRepository,
                skillFileRepository, namespaceRepository,
                com.iflytek.skillhub.domain.namespace.NamespaceAccessTestSupport.manual(namespaceMemberRepository),
                permissionChecker,
                eventPublisher, governanceNotificationService, entityManager, CLOCK, new ObjectMapper());
        lenient().when(namespaceRepository.findById(5L)).thenReturn(Optional.of(createSourceNamespace()));
    }

    private static void setField(Object target, String fieldName, Object value) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private Skill createSourceSkill() {
        Skill skill = new Skill(5L, "my-skill", USER_ID, SkillVisibility.NAMESPACE_ONLY);
        setField(skill, "id", SOURCE_SKILL_ID);
        skill.setDisplayName("My Skill");
        skill.setSummary("A test skill");
        return skill;
    }

    private SkillVersion createPublishedVersion() {
        SkillVersion sv = new SkillVersion(SOURCE_SKILL_ID, "1.0.0", USER_ID);
        setField(sv, "id", SOURCE_VERSION_ID);
        sv.setStatus(SkillVersionStatus.PUBLISHED);
        sv.setChangelog("Initial release");
        sv.setParsedMetadataJson("{\"name\":\"test\"}");
        sv.setManifestJson("{\"version\":\"1.0.0\"}");
        sv.setFileCount(3);
        sv.setTotalSize(1024L);
        sv.setBundleReady(true);
        sv.setDownloadReady(true);
        return sv;
    }

    private String selectedVersionMetadata(boolean hasDisplayName) {
        return """
                {"name":"old-package-name","description":"Old version summary",
                 "frontmatter":{"metadata":{"display-name":"包内标题"}},"displayNameOverride":"%s"}
                """.formatted(hasDisplayName ? " 旧版标题 " : " ");
    }

    private Namespace createGlobalNamespace() {
        Namespace ns = new Namespace("global", "Global", "user-1");
        setField(ns, "id", TARGET_NAMESPACE_ID);
        ns.setType(NamespaceType.GLOBAL);
        return ns;
    }

    private Namespace createTeamNamespace() {
        Namespace ns = new Namespace("team-a", "Team A", "user-1");
        setField(ns, "id", TARGET_NAMESPACE_ID);
        // default type is TEAM
        return ns;
    }

    private Namespace createSourceNamespace() {
        Namespace ns = new Namespace("team-a", "Team A", "user-1");
        setField(ns, "id", 5L);
        return ns;
    }

    private PromotionRequest createPendingPromotion() {
        PromotionRequest pr = new PromotionRequest(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID);
        setField(pr, "id", PROMOTION_ID);
        return pr;
    }

    private void allowCurrentSubmitter() {
        lenient().when(permissionChecker.canSubmitPromotion(any(Skill.class), eq(USER_ID), anyMap(), anySet()))
                .thenReturn(true);
    }

    private PromotionRequest approvedPromotion(PromotionRequest original, String comment) {
        PromotionRequest approved = createPendingPromotion();
        approved.setStatus(ReviewTaskStatus.APPROVED);
        approved.setReviewedBy(REVIEWER_ID);
        approved.setReviewComment(comment);
        approved.setReviewedAt(Instant.now(CLOCK));
        setField(approved, "version", original.getVersion() + 1);
        return approved;
    }

    private List<SkillFile> createSourceFiles() {
        return List.of(
                new SkillFile(SOURCE_VERSION_ID, "main.py", 500L, "text/x-python", "sha1", "storage/key1"),
                new SkillFile(SOURCE_VERSION_ID, "config.json", 200L, "application/json", "sha2", "storage/key2")
        );
    }

    @Nested
    class SubmitPromotion {

        @Test
        void shouldSubmitPromotionSuccessfully() {
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();
            Namespace globalNs = createGlobalNamespace();

            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));

            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(createSourceNamespace()));
            when(permissionChecker.canSubmitPromotion(sourceSkill, USER_ID, Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID)).thenReturn(Optional.of(globalNs));
            when(promotionRequestRepository.findBySourceSkillIdAndStatus(SOURCE_SKILL_ID, ReviewTaskStatus.PENDING))
                    .thenReturn(Optional.empty());
            when(promotionRequestRepository.save(any(PromotionRequest.class)))
                    .thenAnswer(inv -> {
                        PromotionRequest pr = inv.getArgument(0);
                        setField(pr, "id", PROMOTION_ID);
                        return pr;
                    });

            PromotionRequest result = promotionService.submitPromotion(
                    SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of());

            assertNotNull(result);
            assertEquals(SOURCE_SKILL_ID, result.getSourceSkillId());
            assertEquals(SOURCE_VERSION_ID, result.getSourceVersionId());
            assertEquals(TARGET_NAMESPACE_ID, result.getTargetNamespaceId());
            assertEquals(USER_ID, result.getSubmittedBy());
            verify(promotionRequestRepository).save(any(PromotionRequest.class));
        }

        @Test
        void shouldThrowWhenSourceSkillNotFound() {
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.empty());
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.empty());

            assertThrows(DomainNotFoundException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }

        @Test
        void shouldThrowWhenSourceVersionNotFound() {
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.empty());

            assertThrows(DomainNotFoundException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }

        @Test
        void shouldThrowWhenVersionDoesNotBelongToSkill() {
            Skill sourceSkill = createSourceSkill();
            SkillVersion sv = createPublishedVersion();
            setField(sv, "skillId", 999L); // different skill

            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));

            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sv));

            assertThrows(DomainBadRequestException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }

        @Test
        void shouldThrowWhenVersionNotPublished() {
            Skill sourceSkill = createSourceSkill();
            SkillVersion sv = createPublishedVersion();

            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));

            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sv));

            for (SkillVersionStatus status : List.of(SkillVersionStatus.DRAFT,
                    SkillVersionStatus.PENDING_REVIEW, SkillVersionStatus.REJECTED, SkillVersionStatus.YANKED)) {
                sv.setStatus(status);
                assertThrows(DomainBadRequestException.class,
                        () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID,
                                TARGET_NAMESPACE_ID, USER_ID, Map.of()));
            }
        }

        @Test
        void shouldThrowWhenTargetNamespaceNotFound() {
            Skill sourceSkill = createSourceSkill();
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(createPublishedVersion()));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(createSourceNamespace()));
            when(permissionChecker.canSubmitPromotion(sourceSkill, USER_ID, Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID)).thenReturn(Optional.empty());

            assertThrows(DomainNotFoundException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }

        @Test
        void shouldThrowWhenTargetNamespaceNotGlobal() {
            Skill sourceSkill = createSourceSkill();
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(createPublishedVersion()));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(createSourceNamespace()));
            when(permissionChecker.canSubmitPromotion(sourceSkill, USER_ID, Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID)).thenReturn(Optional.of(createTeamNamespace()));

            assertThrows(DomainBadRequestException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }

        @Test
        void shouldThrowWhenDuplicatePendingExists() {
            Skill sourceSkill = createSourceSkill();
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(createPublishedVersion()));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(createSourceNamespace()));
            when(permissionChecker.canSubmitPromotion(sourceSkill, USER_ID, Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID)).thenReturn(Optional.of(createGlobalNamespace()));
            when(promotionRequestRepository.findBySourceSkillIdAndStatus(SOURCE_SKILL_ID, ReviewTaskStatus.PENDING))
                    .thenReturn(Optional.of(createPendingPromotion()));

            assertThrows(DomainBadRequestException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }

        @Test
        void shouldThrowWhenSkillAlreadyPromoted() {
            Skill sourceSkill = createSourceSkill();
            PromotionRequest approvedPromotion = createPendingPromotion();
            setField(approvedPromotion, "status", ReviewTaskStatus.APPROVED);

            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));

            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(createPublishedVersion()));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(createSourceNamespace()));
            when(permissionChecker.canSubmitPromotion(sourceSkill, USER_ID, Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID)).thenReturn(Optional.of(createGlobalNamespace()));
            when(promotionRequestRepository.findBySourceSkillIdAndStatus(SOURCE_SKILL_ID, ReviewTaskStatus.PENDING))
                    .thenReturn(Optional.empty());
            approvedPromotion.setTargetSkillId(NEW_SKILL_ID);
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(approvedPromotion));
            Skill target = new Skill(TARGET_NAMESPACE_ID, sourceSkill.getSlug(), USER_ID, SkillVisibility.PUBLIC);
            setField(target, "id", NEW_SKILL_ID);
            target.setSourceSkillId(SOURCE_SKILL_ID);
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));
            when(skillVersionRepository.findBySkillIdAndVersion(NEW_SKILL_ID, "1.0.0"))
                    .thenReturn(Optional.of(createPublishedVersion()));

            assertThrows(DomainBadRequestException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }

        @Test
        void shouldThrowWhenSubmitterIsNotOwnerOrNamespaceAdmin() {
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();

            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));

            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(createSourceNamespace()));
            when(permissionChecker.canSubmitPromotion(
                    sourceSkill,
                    "user-999",
                    Map.of(sourceSkill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.MEMBER)))
                    .thenReturn(false);

            assertThrows(DomainForbiddenException.class,
                    () -> promotionService.submitPromotion(
                            SOURCE_SKILL_ID,
                            SOURCE_VERSION_ID,
                            TARGET_NAMESPACE_ID,
                            "user-999",
                            Map.of(sourceSkill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.MEMBER)
                    ));
            verify(promotionRequestRepository, never()).save(any(PromotionRequest.class));
        }

        @Test
        void shouldAllowNamespaceAdminToSubmitPromotionForForeignSkill() {
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();
            Namespace globalNs = createGlobalNamespace();

            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));

            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(createSourceNamespace()));
            when(permissionChecker.canSubmitPromotion(
                    sourceSkill,
                    "user-999",
                    Map.of(sourceSkill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.ADMIN)))
                    .thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID)).thenReturn(Optional.of(globalNs));
            when(promotionRequestRepository.findBySourceSkillIdAndStatus(SOURCE_SKILL_ID, ReviewTaskStatus.PENDING))
                    .thenReturn(Optional.empty());
            when(promotionRequestRepository.save(any(PromotionRequest.class)))
                    .thenAnswer(inv -> inv.getArgument(0));

            PromotionRequest result = promotionService.submitPromotion(
                    SOURCE_SKILL_ID,
                    SOURCE_VERSION_ID,
                    TARGET_NAMESPACE_ID,
                    "user-999",
                    Map.of(sourceSkill.getNamespaceId(), com.iflytek.skillhub.domain.namespace.NamespaceRole.ADMIN)
            );

            assertNotNull(result);
        }

        @Test
        void shouldRejectSubmitWhenSourceNamespaceFrozen() {
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();
            Namespace sourceNamespace = new Namespace("team-a", "Team A", "user-1");
            setField(sourceNamespace, "id", sourceSkill.getNamespaceId());
            sourceNamespace.setStatus(NamespaceStatus.FROZEN);

            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));

            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(namespaceRepository.findById(sourceSkill.getNamespaceId())).thenReturn(Optional.of(sourceNamespace));

            assertThrows(DomainBadRequestException.class,
                    () -> promotionService.submitPromotion(SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
        }
    }

    @Nested
    class ReviewPromotion {

        @BeforeEach
        void allowSubmitter() {
            allowCurrentSubmitter();
        }

        @Test
        void shouldNotifySubmitterWhenPromotionApproved() {
            PromotionRequest request = createPendingPromotion();
            PromotionRequest approvedRequest = approvedPromotion(request, "ok");
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();
            Skill newSkill = new Skill(TARGET_NAMESPACE_ID, "my-skill", REVIEWER_ID, SkillVisibility.PUBLIC);
            setField(newSkill, "id", NEW_SKILL_ID);
            SkillVersion newVersion = new SkillVersion(NEW_SKILL_ID, sourceVersion.getVersion(), REVIEWER_ID);
            setField(newVersion, "id", NEW_VERSION_ID);

            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(request), Optional.of(approvedRequest));
            when(permissionChecker.canReviewPromotion(request, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "ok", null, request.getVersion()))
                    .thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(skillRepository.save(any(Skill.class))).thenReturn(newSkill);
            when(skillVersionRepository.save(any(SkillVersion.class))).thenReturn(newVersion);
            when(skillFileRepository.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of());
            when(promotionRequestRepository.save(approvedRequest)).thenReturn(approvedRequest);

            promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "ok", Set.of("SKILL_ADMIN"), Set.of());

            verify(governanceNotificationService).notifyUser(eq(USER_ID), eq("PROMOTION"), eq("PROMOTION_REQUEST"), eq(PROMOTION_ID), eq("Promotion approved"), any());
        }

        @Test
        void shouldNotifySubmitterWhenPromotionRejected() {
            PromotionRequest request = createPendingPromotion();

            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(request));
            when(permissionChecker.canReviewPromotion(request, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.REJECTED, REVIEWER_ID, "no", null, request.getVersion()))
                    .thenReturn(1);
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(request));

            promotionService.rejectPromotion(PROMOTION_ID, REVIEWER_ID, "no", Set.of("SKILL_ADMIN"));

            verify(governanceNotificationService).notifyUser(eq(USER_ID), eq("PROMOTION"), eq("PROMOTION_REQUEST"), eq(PROMOTION_ID), eq("Promotion rejected"), any());
        }

        @Test
        void shouldNotifySubmitterWhenSuperAdminApprovesOwnPromotion() {
            PromotionRequest request = createPendingPromotion();
            PromotionRequest approvedRequest = approvedPromotion(request, "self approve");
            approvedRequest.setReviewedBy(USER_ID);
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();
            Skill newSkill = new Skill(TARGET_NAMESPACE_ID, "my-skill", USER_ID, SkillVisibility.PUBLIC);
            setField(newSkill, "id", NEW_SKILL_ID);
            SkillVersion newVersion = new SkillVersion(NEW_SKILL_ID, sourceVersion.getVersion(), USER_ID);
            setField(newVersion, "id", NEW_VERSION_ID);

            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(request), Optional.of(approvedRequest));
            when(permissionChecker.canReviewPromotion(request, USER_ID, Set.of("SUPER_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, USER_ID, "self approve", null, request.getVersion()))
                    .thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(skillRepository.save(any(Skill.class))).thenReturn(newSkill);
            when(skillVersionRepository.save(any(SkillVersion.class))).thenReturn(newVersion);
            when(skillFileRepository.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of());
            when(promotionRequestRepository.save(approvedRequest)).thenReturn(approvedRequest);

            promotionService.approvePromotion(PROMOTION_ID, USER_ID, "self approve", Set.of("SUPER_ADMIN"), Set.of());

            verify(governanceNotificationService).notifyUser(eq(USER_ID), eq("PROMOTION"), eq("PROMOTION_REQUEST"), eq(PROMOTION_ID), eq("Promotion approved"), any());
        }

        @Test
        void shouldNotifySubmitterWhenSuperAdminRejectsOwnPromotion() {
            PromotionRequest request = createPendingPromotion();

            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(request));
            when(permissionChecker.canReviewPromotion(request, USER_ID, Set.of("SUPER_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.REJECTED, USER_ID, "self reject", null, request.getVersion()))
                    .thenReturn(1);

            promotionService.rejectPromotion(PROMOTION_ID, USER_ID, "self reject", Set.of("SUPER_ADMIN"));

            verify(governanceNotificationService).notifyUser(eq(USER_ID), eq("PROMOTION"), eq("PROMOTION_REQUEST"), eq(PROMOTION_ID), eq("Promotion rejected"), any());
        }
    }

    @Nested
    class ApprovePromotion {

        @BeforeEach
        void allowSubmitter() {
            allowCurrentSubmitter();
        }

        private void assertRevokedSubmitterCannotBeApproved(PromotionRequestKind kind) {
            PromotionRequest pending = createPendingPromotion();
            pending.setRequestKind(kind);
            Skill source = new Skill(5L, "my-skill", "other-owner", SkillVisibility.NAMESPACE_ONLY);
            setField(source, "id", SOURCE_SKILL_ID);
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pending));
            when(permissionChecker.canReviewPromotion(pending, REVIEWER_ID, Set.of("SKILL_ADMIN")))
                    .thenReturn(true);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(permissionChecker.canSubmitPromotion(eq(source), eq(USER_ID), eq(Map.of()), eq(Set.of())))
                    .thenReturn(false);

            assertThrows(DomainForbiddenException.class, () -> promotionService.approvePromotion(
                    PROMOTION_ID, REVIEWER_ID, "approved", Set.of("SKILL_ADMIN"), Set.of()));
            verify(promotionRequestRepository, never()).updateStatusWithVersion(
                    anyLong(), any(), anyString(), any(), any(), any());
        }

        @Test
        void rejectsInitialApprovalAfterTeamAdminWasRemoved() {
            assertRevokedSubmitterCannotBeApproved(PromotionRequestKind.INITIAL);
        }

        @Test
        void rejectsUpdateApprovalAfterTeamAdminWasRemoved() {
            assertRevokedSubmitterCannotBeApproved(PromotionRequestKind.UPDATE);
        }

        @Test
        void shouldApprovePromotionSuccessfully() {
            PromotionRequest pr = createPendingPromotion();
            PromotionRequest approvedRequest = approvedPromotion(pr, "LGTM");
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();
            List<SkillFile> sourceFiles = createSourceFiles();

            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(pr), Optional.of(approvedRequest));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "LGTM", null, pr.getVersion()))
                    .thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(skillRepository.save(any(Skill.class))).thenAnswer(inv -> {
                Skill s = inv.getArgument(0);
                setField(s, "id", NEW_SKILL_ID);
                return s;
            });
            when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(inv -> {
                SkillVersion v = inv.getArgument(0);
                setField(v, "id", NEW_VERSION_ID);
                return v;
            });
            when(skillFileRepository.findByVersionId(SOURCE_VERSION_ID)).thenReturn(sourceFiles);
            when(skillFileRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
            when(promotionRequestRepository.save(approvedRequest)).thenReturn(approvedRequest);

            PromotionRequest result = promotionService.approvePromotion(
                    PROMOTION_ID, REVIEWER_ID, "LGTM", Set.of("SKILL_ADMIN"), Set.of());

            assertNotNull(result);
            assertEquals(ReviewTaskStatus.APPROVED, result.getStatus());
            assertEquals(REVIEWER_ID, result.getReviewedBy());
            assertEquals("LGTM", result.getReviewComment());
            assertEquals(Instant.now(CLOCK), result.getReviewedAt());

            // Verify new skill created in global namespace
            ArgumentCaptor<Skill> skillCaptor = ArgumentCaptor.forClass(Skill.class);
            verify(skillRepository, times(2)).save(skillCaptor.capture());
            List<Skill> savedSkills = skillCaptor.getAllValues();
            Skill newSkill = savedSkills.get(0);
            assertEquals(TARGET_NAMESPACE_ID, newSkill.getNamespaceId());
            assertEquals("my-skill", newSkill.getSlug());
            assertEquals(USER_ID, newSkill.getOwnerId());
            assertEquals(SkillVisibility.PUBLIC, newSkill.getVisibility());
            assertEquals(SOURCE_SKILL_ID, newSkill.getSourceSkillId());

            // Verify new version created
            ArgumentCaptor<SkillVersion> versionCaptor = ArgumentCaptor.forClass(SkillVersion.class);
            verify(skillVersionRepository).save(versionCaptor.capture());
            SkillVersion newVersion = versionCaptor.getValue();
            assertEquals("1.0.0", newVersion.getVersion());
            assertEquals(SkillVersionStatus.PUBLISHED, newVersion.getStatus());
            assertEquals("Initial release", newVersion.getChangelog());
            assertEquals("{\"name\":\"test\"}", newVersion.getParsedMetadataJson());
            assertEquals("{\"version\":\"1.0.0\"}", newVersion.getManifestJson());
            assertEquals(3, newVersion.getFileCount());
            assertEquals(1024L, newVersion.getTotalSize());
            assertEquals(Instant.now(CLOCK), newVersion.getPublishedAt());
            assertTrue(newVersion.isBundleReady());
            assertTrue(newVersion.isDownloadReady());

            // Verify files copied
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<SkillFile>> filesCaptor = ArgumentCaptor.forClass(List.class);
            verify(skillFileRepository).saveAll(filesCaptor.capture());
            List<SkillFile> copiedFiles = filesCaptor.getValue();
            assertEquals(2, copiedFiles.size());

            // Verify event published
            ArgumentCaptor<SkillPublishedEvent> eventCaptor = ArgumentCaptor.forClass(SkillPublishedEvent.class);
            verify(eventPublisher).publishEvent(eventCaptor.capture());
            SkillPublishedEvent event = eventCaptor.getValue();
            assertEquals(NEW_SKILL_ID, event.skillId());
            assertEquals(NEW_VERSION_ID, event.versionId());
            assertEquals(REVIEWER_ID, event.publisherId());
            assertEquals(TARGET_NAMESPACE_ID, event.snapshot().namespaceId());
            assertEquals(REVIEWER_ID, event.snapshot().actorId());
            assertEquals("promotion", event.snapshot().source());
            ArgumentCaptor<com.iflytek.skillhub.domain.event.PromotionApprovedEvent> approved =
                    ArgumentCaptor.forClass(com.iflytek.skillhub.domain.event.PromotionApprovedEvent.class);
            verify(eventPublisher).publishEvent(approved.capture());
            assertEquals(5L, approved.getValue().snapshot().namespaceId());
            assertEquals(REVIEWER_ID, approved.getValue().snapshot().actorId());

            // Verify targetSkillId updated on promotion request
            verify(promotionRequestRepository).save(approvedRequest);
            assertEquals(NEW_SKILL_ID, approvedRequest.getTargetSkillId());
        }

        @Test
        void shouldThrowWhenPromotionNotFound() {
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.empty());

            assertThrows(DomainNotFoundException.class,
                    () -> promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "ok", Set.of("SKILL_ADMIN"), Set.of()));
        }

        @Test
        void shouldThrowWhenNotPending() {
            PromotionRequest pr = createPendingPromotion();
            setField(pr, "status", ReviewTaskStatus.APPROVED);
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pr));

            assertThrows(DomainBadRequestException.class,
                    () -> promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "ok", Set.of("SKILL_ADMIN"), Set.of()));
        }

        @Test
        void shouldThrowWhenNoPermission() {
            PromotionRequest pr = createPendingPromotion();
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pr));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of())).thenReturn(false);

            assertThrows(DomainForbiddenException.class,
                    () -> promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "ok", Set.of(), Set.of()));
        }

        @Test
        void shouldThrowOnConcurrentModification() {
            PromotionRequest pr = createPendingPromotion();
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pr));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            when(promotionRequestRepository.updateStatusWithVersion(
                    any(), any(), any(), any(), any(), any())).thenReturn(0);

            assertThrows(ConcurrentModificationException.class,
                    () -> promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "ok", Set.of("SKILL_ADMIN"), Set.of()));
        }

        @Test
        void shouldTranslateDuplicateTargetSkillIntoBadRequest() {
            PromotionRequest pr = createPendingPromotion();
            PromotionRequest approvedRequest = approvedPromotion(pr, "ok");
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();

            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(pr), Optional.of(approvedRequest));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "ok", null, pr.getVersion()))
                    .thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(skillRepository.save(any(Skill.class)))
                    .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint"));

            DomainBadRequestException ex = assertThrows(DomainBadRequestException.class,
                    () -> promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "ok", Set.of("SKILL_ADMIN"), Set.of()));

            assertEquals("promotion.target_skill_conflict", ex.messageCode());
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        void shouldCopySelectedVersionMetadataToNewSkill(boolean hasDisplayName) {
            PromotionRequest pr = createPendingPromotion();
            PromotionRequest approvedRequest = approvedPromotion(pr, "ok");
            Skill sourceSkill = createSourceSkill();
            SkillVersion sourceVersion = createPublishedVersion();
            sourceSkill.setLatestVersionId(999L);
            sourceVersion.setParsedMetadataJson(selectedVersionMetadata(hasDisplayName)
                    .replace("\"description\":\"Old version summary\"",
                            "\"description\":\"Old version summary\",\"shortDescriptionOverride\":\"Selected custom summary\",\"overviewOverride\":\"# Selected overview\""));

            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(pr), Optional.of(approvedRequest));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(any(), any(), any(), any(), any(), any())).thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(skillRepository.save(any(Skill.class))).thenAnswer(inv -> {
                Skill s = inv.getArgument(0);
                setField(s, "id", NEW_SKILL_ID);
                return s;
            });
            when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(inv -> {
                SkillVersion v = inv.getArgument(0);
                setField(v, "id", NEW_VERSION_ID);
                return v;
            });
            when(skillFileRepository.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of());
            when(skillFileRepository.saveAll(anyList())).thenReturn(List.of());

            promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "ok", Set.of("SKILL_ADMIN"), Set.of());

            ArgumentCaptor<Skill> skillCaptor = ArgumentCaptor.forClass(Skill.class);
            verify(skillRepository, times(2)).save(skillCaptor.capture());
            Skill newSkill = skillCaptor.getAllValues().get(0);
            assertEquals(hasDisplayName ? "旧版标题" : "包内标题", newSkill.getDisplayName());
            assertEquals("Selected custom summary", newSkill.getSummary());
            ArgumentCaptor<SkillVersion> versionCaptor = ArgumentCaptor.forClass(SkillVersion.class);
            verify(skillVersionRepository).save(versionCaptor.capture());
            assertEquals(sourceVersion.getParsedMetadataJson(), versionCaptor.getValue().getParsedMetadataJson());
            assertEquals(NEW_VERSION_ID, newSkill.getLatestVersionId());
        }

    }

    @Nested
    class UpdatePromotion {

        @BeforeEach
        void allowSubmitter() {
            allowCurrentSubmitter();
        }
        private Skill linkedTarget() {
            Skill target = new Skill(TARGET_NAMESPACE_ID, "my-skill", USER_ID, SkillVisibility.PUBLIC);
            setField(target, "id", NEW_SKILL_ID);
            target.setSourceSkillId(SOURCE_SKILL_ID);
            return target;
        }

        private PromotionRequest initialLink() {
            PromotionRequest initial = approvedPromotion(createPendingPromotion(), "approved");
            initial.setTargetSkillId(NEW_SKILL_ID);
            return initial;
        }

        @Test
        void submitsUpdateToExistingGlobalSkill() {
            Skill source = createSourceSkill();
            SkillVersion version = createPublishedVersion();
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(version));
            when(permissionChecker.canSubmitPromotion(source, USER_ID, Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID))
                    .thenReturn(Optional.of(createGlobalNamespace()));
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(linkedTarget()));
            when(promotionRequestRepository.save(any(PromotionRequest.class)))
                    .thenAnswer(inv -> inv.getArgument(0));

            PromotionRequest result = promotionService.submitPromotion(
                    SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of());

            assertEquals(PromotionRequestKind.UPDATE, result.getRequestKind());
            assertEquals(NEW_SKILL_ID, result.getTargetSkillId());
        }

        @Test
        void rejectsUpdateWhenGlobalAlreadyHasTheSourceVersionNumber() {
            Skill source = createSourceSkill();
            SkillVersion version = createPublishedVersion();
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(version));
            when(permissionChecker.canSubmitPromotion(source, USER_ID, Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID))
                    .thenReturn(Optional.of(createGlobalNamespace()));
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(linkedTarget()));
            SkillVersion occupied = new SkillVersion(NEW_SKILL_ID, version.getVersion(), USER_ID);
            when(skillVersionRepository.findBySkillIdAndVersion(NEW_SKILL_ID, version.getVersion()))
                    .thenReturn(Optional.of(occupied));

            for (SkillVersionStatus status : List.of(SkillVersionStatus.DRAFT,
                    SkillVersionStatus.PENDING_REVIEW, SkillVersionStatus.PUBLISHED)) {
                occupied.setStatus(status);
                assertThrows(DomainBadRequestException.class, () -> promotionService.submitPromotion(
                        SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, USER_ID, Map.of()));
            }
            verify(promotionRequestRepository, never()).save(any(PromotionRequest.class));
        }

        @Test
        void sourceStateAllowsTheMaintainerOfAHandedOverSkill() {
            Skill source = createSourceSkill();
            source.convertToNamespaceOwned(USER_ID);
            when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(ownerAccess.isResponsible(source, USER_ID, Set.of())).thenReturn(true);

            PromotionState state = promotionService.getSourceState(SOURCE_SKILL_ID, USER_ID,
                    Map.of(), Set.of());

            assertEquals("INITIAL", state.requestKind());
            verify(permissionChecker, never()).canSubmitPromotion(any(), any(), any(), any());
        }

        @Test
        void sourceStateAllowsNamespaceOwnedSourceWithHistoricalTargetOwner() {
            Skill source = createSourceSkill();
            source.convertToNamespaceOwned("maintainer-b");
            Skill target = linkedTarget();
            when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(ownerAccess.isResponsible(source, "maintainer-b", Set.of())).thenReturn(true);
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));

            PromotionState state = promotionService.getSourceState(SOURCE_SKILL_ID, "maintainer-b",
                    Map.of(), Set.of());

            assertEquals("UPDATE", state.requestKind());
            assertEquals(NEW_SKILL_ID, state.targetSkillId());
        }

        @Test
        void sourceStateStillRejectsUserOwnedSourceWithDifferentTargetOwner() {
            Skill source = createSourceSkill();
            Skill target = new Skill(TARGET_NAMESPACE_ID, "my-skill", "other-owner", SkillVisibility.PUBLIC);
            setField(target, "id", NEW_SKILL_ID);
            target.setSourceSkillId(SOURCE_SKILL_ID);
            when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(ownerAccess.isResponsible(source, USER_ID, Set.of())).thenReturn(true);
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));

            DomainBadRequestException error = assertThrows(DomainBadRequestException.class,
                    () -> promotionService.getSourceState(SOURCE_SKILL_ID, USER_ID, Map.of(), Set.of()));

            assertEquals("promotion.target_inactive", error.messageCode());
        }

        @Test
        void submitUpdateAllowsNamespaceOwnedSourceWithHistoricalTargetOwner() {
            Skill source = createSourceSkill();
            source.convertToNamespaceOwned("maintainer-b");
            Skill target = linkedTarget();
            SkillVersion version = createPublishedVersion();
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(version));
            when(permissionChecker.canSubmitPromotion(source, "maintainer-b", Map.of())).thenReturn(true);
            when(namespaceRepository.findById(TARGET_NAMESPACE_ID))
                    .thenReturn(Optional.of(createGlobalNamespace()));
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));
            when(promotionRequestRepository.save(any(PromotionRequest.class)))
                    .thenAnswer(inv -> inv.getArgument(0));

            PromotionRequest result = promotionService.submitPromotion(
                    SOURCE_SKILL_ID, SOURCE_VERSION_ID, TARGET_NAMESPACE_ID, "maintainer-b", Map.of());

            assertEquals(PromotionRequestKind.UPDATE, result.getRequestKind());
            assertEquals(NEW_SKILL_ID, result.getTargetSkillId());
        }

        @Test
        void sourceStateKeepsLinkedTargetVisibleWhenArchivedAndHidden() {
            Skill source = createSourceSkill();
            Skill target = linkedTarget();
            target.setStatus(SkillStatus.ARCHIVED);
            target.setHidden(true);
            target.setLatestVersionId(NEW_VERSION_ID);
            SkillVersion latest = new SkillVersion(NEW_SKILL_ID, "2.0.0", USER_ID);
            setField(latest, "id", NEW_VERSION_ID);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(permissionChecker.canSubmitPromotion(source, USER_ID, Map.of(), Set.of()))
                    .thenReturn(true);
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));
            when(skillVersionRepository.findById(NEW_VERSION_ID)).thenReturn(Optional.of(latest));

            PromotionState state = promotionService.getSourceState(SOURCE_SKILL_ID, USER_ID,
                    Map.of(), Set.of());

            assertEquals("UPDATE", state.requestKind());
            assertEquals(NEW_SKILL_ID, state.targetSkillId());
            assertEquals("2.0.0", state.targetCurrentVersion());
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        void approvesUpdateUsingSelectedVersionMetadata(boolean hasDisplayName) {
            PromotionRequest pending = createPendingPromotion();
            pending.setRequestKind(PromotionRequestKind.UPDATE);
            pending.setTargetSkillId(NEW_SKILL_ID);
            PromotionRequest approved = approvedPromotion(pending, "approved");
            approved.setRequestKind(PromotionRequestKind.UPDATE);
            approved.setTargetSkillId(NEW_SKILL_ID);
            Skill target = linkedTarget();
            target.setDisplayName("Independently updated global name");
            target.setSummary("Independently updated global summary");
            // The global skill may have advanced independently. Publication order, not
            // numeric version order, determines the latest version after approval.
            target.setLatestVersionId(999L);
            SkillVersion created = new SkillVersion(NEW_SKILL_ID, "1.0.0", USER_ID);
            setField(created, "id", NEW_VERSION_ID);
            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(pending), Optional.of(approved));
            when(permissionChecker.canReviewPromotion(pending, REVIEWER_ID, Set.of("SKILL_ADMIN")))
                    .thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "approved",
                    NEW_SKILL_ID, pending.getVersion()))
                    .thenReturn(1);
            Skill source = createSourceSkill();
            source.setLatestVersionId(998L);
            SkillVersion sourceVersion = createPublishedVersion();
            sourceVersion.setParsedMetadataJson(selectedVersionMetadata(hasDisplayName));
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));
            when(skillVersionRepository.save(any(SkillVersion.class))).thenReturn(created);
            when(skillFileRepository.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of());
            when(promotionRequestRepository.save(approved)).thenReturn(approved);

            PromotionRequest result = promotionService.approvePromotion(
                    PROMOTION_ID, REVIEWER_ID, "approved", Set.of("SKILL_ADMIN"), Set.of());

            assertEquals(NEW_SKILL_ID, result.getTargetSkillId());
            assertEquals(NEW_VERSION_ID, result.getTargetVersionId());
            assertEquals(NEW_VERSION_ID, target.getLatestVersionId());
            assertEquals(hasDisplayName ? "旧版标题" : "包内标题", target.getDisplayName());
            assertEquals("Old version summary", target.getSummary());
            verify(promotionRequestRepository).updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "approved",
                    NEW_SKILL_ID, pending.getVersion());
            verify(skillRepository, times(1)).save(target);
            verify(entityManager).lock(target, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        }

        @Test
        void approvesUpdateAfterSourceWasHandedOver() {
            PromotionRequest pending = createPendingPromotion();
            pending.setRequestKind(PromotionRequestKind.UPDATE);
            pending.setTargetSkillId(NEW_SKILL_ID);
            PromotionRequest approved = approvedPromotion(pending, "approved");
            approved.setRequestKind(PromotionRequestKind.UPDATE);
            approved.setTargetSkillId(NEW_SKILL_ID);
            Skill source = createSourceSkill();
            source.convertToNamespaceOwned("maintainer-b");
            Skill target = linkedTarget();
            SkillVersion sourceVersion = createPublishedVersion();
            SkillVersion created = new SkillVersion(NEW_SKILL_ID, "1.0.0", USER_ID);
            setField(created, "id", NEW_VERSION_ID);
            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(pending), Optional.of(approved));
            when(permissionChecker.canReviewPromotion(pending, REVIEWER_ID, Set.of("SKILL_ADMIN")))
                    .thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "approved",
                    NEW_SKILL_ID, pending.getVersion())).thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(source));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));
            when(skillVersionRepository.findBySkillIdAndVersion(NEW_SKILL_ID, sourceVersion.getVersion()))
                    .thenReturn(Optional.empty());
            when(skillVersionRepository.save(any(SkillVersion.class))).thenReturn(created);
            when(skillFileRepository.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of());
            when(promotionRequestRepository.save(approved)).thenReturn(approved);

            PromotionRequest result = promotionService.approvePromotion(
                    PROMOTION_ID, REVIEWER_ID, "approved", Set.of("SKILL_ADMIN"), Set.of());

            assertEquals(NEW_SKILL_ID, result.getTargetSkillId());
            assertEquals(NEW_VERSION_ID, target.getLatestVersionId());
        }

        @Test
        void initialApprovalOfNamespaceOwnedSourceCreatesNamespaceOwnedCopy() {
            PromotionRequest pr = createPendingPromotion();
            PromotionRequest approvedRequest = approvedPromotion(pr, "LGTM");
            Skill sourceSkill = createSourceSkill();
            sourceSkill.convertToNamespaceOwned("maintainer-b");
            SkillVersion sourceVersion = createPublishedVersion();
            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(pr), Optional.of(approvedRequest));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "LGTM", null, pr.getVersion()))
                    .thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(sourceSkill));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(skillRepository.save(any(Skill.class))).thenAnswer(inv -> {
                Skill s = inv.getArgument(0);
                setField(s, "id", NEW_SKILL_ID);
                return s;
            });
            when(skillVersionRepository.save(any(SkillVersion.class))).thenAnswer(inv -> {
                SkillVersion v = inv.getArgument(0);
                setField(v, "id", NEW_VERSION_ID);
                return v;
            });
            when(skillFileRepository.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of());
            when(skillFileRepository.saveAll(anyList())).thenReturn(List.of());
            when(promotionRequestRepository.save(approvedRequest)).thenReturn(approvedRequest);

            promotionService.approvePromotion(
                    PROMOTION_ID, REVIEWER_ID, "LGTM", Set.of("SKILL_ADMIN"), Set.of());

            ArgumentCaptor<Skill> skillCaptor = ArgumentCaptor.forClass(Skill.class);
            verify(skillRepository, times(2)).save(skillCaptor.capture());
            Skill newSkill = skillCaptor.getAllValues().get(0);
            assertTrue(newSkill.isNamespaceOwned());
            assertNull(newSkill.getOwnerId());
            assertNull(newSkill.getMaintainerId());
            assertEquals(SOURCE_SKILL_ID, newSkill.getSourceSkillId());
        }

        @Test
        void rejectsUpdateApprovalWhenGlobalVersionWasOccupiedAfterSubmission() {
            PromotionRequest pending = createPendingPromotion();
            pending.setRequestKind(PromotionRequestKind.UPDATE);
            pending.setTargetSkillId(NEW_SKILL_ID);
            PromotionRequest approved = approvedPromotion(pending, "approved");
            approved.setRequestKind(PromotionRequestKind.UPDATE);
            approved.setTargetSkillId(NEW_SKILL_ID);
            Skill target = linkedTarget();
            SkillVersion sourceVersion = createPublishedVersion();
            when(promotionRequestRepository.findById(PROMOTION_ID))
                    .thenReturn(Optional.of(pending), Optional.of(approved));
            when(permissionChecker.canReviewPromotion(pending, REVIEWER_ID, Set.of("SKILL_ADMIN")))
                    .thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "approved",
                    NEW_SKILL_ID, pending.getVersion())).thenReturn(1);
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(sourceVersion));
            when(promotionRequestRepository.findActiveInitialBySourceSkillId(SOURCE_SKILL_ID))
                    .thenReturn(Optional.of(initialLink()));
            when(skillRepository.findById(NEW_SKILL_ID)).thenReturn(Optional.of(target));
            when(skillVersionRepository.findBySkillIdAndVersion(NEW_SKILL_ID, sourceVersion.getVersion()))
                    .thenReturn(Optional.of(new SkillVersion(NEW_SKILL_ID, sourceVersion.getVersion(), USER_ID)));

            DomainBadRequestException error = assertThrows(DomainBadRequestException.class,
                    () -> promotionService.approvePromotion(PROMOTION_ID, REVIEWER_ID, "approved",
                            Set.of("SKILL_ADMIN"), Set.of()));
            assertEquals("promotion.target_version_conflict", error.messageCode());
            verify(entityManager).lock(target, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
            verify(skillVersionRepository, never()).save(any(SkillVersion.class));
        }
    }

    @Test
    void initialApprovalRejectsArchivedPublishedSlugOwnedByAnotherUser() {
        allowCurrentSubmitter();
        PromotionRequest pending = createPendingPromotion();
        PromotionRequest approved = approvedPromotion(pending, "approved");
        Skill occupied = new Skill(TARGET_NAMESPACE_ID, "my-skill", "another-owner", SkillVisibility.PUBLIC);
        setField(occupied, "id", 99L);
        occupied.setStatus(SkillStatus.ARCHIVED);
        occupied.setHidden(true);
        when(promotionRequestRepository.findById(PROMOTION_ID))
                .thenReturn(Optional.of(pending), Optional.of(approved));
        when(permissionChecker.canReviewPromotion(pending, REVIEWER_ID, Set.of("SKILL_ADMIN")))
                .thenReturn(true);
        when(promotionRequestRepository.updateStatusWithVersion(
                PROMOTION_ID, ReviewTaskStatus.APPROVED, REVIEWER_ID, "approved", null, pending.getVersion()))
                .thenReturn(1);
        org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
        org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
        when(skillVersionRepository.findById(SOURCE_VERSION_ID)).thenReturn(Optional.of(createPublishedVersion()));
        when(skillRepository.findByNamespaceIdAndSlug(TARGET_NAMESPACE_ID, "my-skill"))
                .thenReturn(List.of(occupied));
        when(skillVersionRepository.findBySkillIdAndStatus(99L, SkillVersionStatus.PUBLISHED))
                .thenReturn(List.of(new SkillVersion(99L, "1.0.0", "another-owner")));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class,
                () -> promotionService.approvePromotion(
                        PROMOTION_ID, REVIEWER_ID, "approved", Set.of("SKILL_ADMIN"), Set.of()));
        assertEquals("promotion.target_skill_conflict", ex.messageCode());
        verify(skillRepository, never()).save(any(Skill.class));
    }

    @Nested
    class RejectPromotion {

        @Test
        void shouldRejectPromotionSuccessfully() {
            PromotionRequest pr = createPendingPromotion();
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pr));
            org.mockito.Mockito.lenient().when(skillRepository.findById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            org.mockito.Mockito.lenient().when(skillRepository.findLockedById(SOURCE_SKILL_ID)).thenReturn(Optional.of(createSourceSkill()));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.REJECTED, REVIEWER_ID, "Not ready", null, pr.getVersion()))
                    .thenReturn(1);
            PromotionRequest result = promotionService.rejectPromotion(
                    PROMOTION_ID, REVIEWER_ID, "Not ready", Set.of("SKILL_ADMIN"));

            assertNotNull(result);
            assertEquals(ReviewTaskStatus.REJECTED, result.getStatus());
            assertEquals(REVIEWER_ID, result.getReviewedBy());
            assertEquals("Not ready", result.getReviewComment());
            assertEquals(Instant.now(CLOCK), result.getReviewedAt());
            verify(promotionRequestRepository).updateStatusWithVersion(
                    PROMOTION_ID, ReviewTaskStatus.REJECTED, REVIEWER_ID, "Not ready", null, pr.getVersion());
            var rejected = ArgumentCaptor.forClass(com.iflytek.skillhub.domain.event.PromotionRejectedEvent.class);
            verify(eventPublisher).publishEvent(rejected.capture());
            assertEquals(SOURCE_SKILL_ID, rejected.getValue().skillId());
            assertEquals(5L, rejected.getValue().snapshot().namespaceId());
            assertEquals(REVIEWER_ID, rejected.getValue().snapshot().actorId());
        }

        @Test
        void shouldThrowWhenPromotionNotFound() {
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.empty());

            assertThrows(DomainNotFoundException.class,
                    () -> promotionService.rejectPromotion(PROMOTION_ID, REVIEWER_ID, "no", Set.of("SKILL_ADMIN")));
        }

        @Test
        void shouldThrowWhenNotPending() {
            PromotionRequest pr = createPendingPromotion();
            setField(pr, "status", ReviewTaskStatus.REJECTED);
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pr));

            assertThrows(DomainBadRequestException.class,
                    () -> promotionService.rejectPromotion(PROMOTION_ID, REVIEWER_ID, "no", Set.of("SKILL_ADMIN")));
        }

        @Test
        void shouldThrowWhenNoPermission() {
            PromotionRequest pr = createPendingPromotion();
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pr));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of())).thenReturn(false);

            assertThrows(DomainForbiddenException.class,
                    () -> promotionService.rejectPromotion(PROMOTION_ID, REVIEWER_ID, "no", Set.of()));
        }

        @Test
        void shouldThrowOnConcurrentModification() {
            PromotionRequest pr = createPendingPromotion();
            when(promotionRequestRepository.findById(PROMOTION_ID)).thenReturn(Optional.of(pr));
            when(permissionChecker.canReviewPromotion(pr, REVIEWER_ID, Set.of("SKILL_ADMIN"))).thenReturn(true);
            when(promotionRequestRepository.updateStatusWithVersion(any(), any(), any(), any(), any(), any()))
                    .thenReturn(0);

            assertThrows(ConcurrentModificationException.class,
                    () -> promotionService.rejectPromotion(PROMOTION_ID, REVIEWER_ID, "no", Set.of("SKILL_ADMIN")));
        }
    }
}
