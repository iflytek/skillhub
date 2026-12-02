package com.iflytek.skillhub.domain.skill;

import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class VisibilityCheckerTest {

    private VisibilityChecker checker;
    private Skill publicSkill;
    private Skill namespaceOnlySkill;
    private Skill privateSkill;
    private Skill unpublishedPublicSkill;
    private Skill hiddenPublicSkill;

    private static final Long NAMESPACE_ID = 1L;
    private static final String OWNER_ID = "user-100";
    private static final String OTHER_USER_ID = "user-200";
    private static final String ADMIN_USER_ID = "user-300";
    private static final String NAMESPACE_OWNER_ID = "user-400";

    @BeforeEach
    void setUp() {
        checker = new VisibilityChecker(skill -> true);

        publicSkill = new Skill(NAMESPACE_ID, "public-skill", OWNER_ID, SkillVisibility.PUBLIC);
        publicSkill.setLatestVersionId(10L);
        namespaceOnlySkill = new Skill(NAMESPACE_ID, "namespace-skill", OWNER_ID, SkillVisibility.NAMESPACE_ONLY);
        namespaceOnlySkill.setLatestVersionId(11L);
        privateSkill = new Skill(NAMESPACE_ID, "private-skill", OWNER_ID, SkillVisibility.PRIVATE);
        privateSkill.setLatestVersionId(12L);
        unpublishedPublicSkill = new Skill(NAMESPACE_ID, "draft-public-skill", OWNER_ID, SkillVisibility.PUBLIC);
        hiddenPublicSkill = new Skill(NAMESPACE_ID, "hidden-public-skill", OWNER_ID, SkillVisibility.PUBLIC);
        hiddenPublicSkill.setLatestVersionId(13L);
        hiddenPublicSkill.setHidden(true);
    }

    @Test
    void testPublicSkillAccessibleByAnonymous() {
        boolean canAccess = checker.canAccess(publicSkill, null, Map.of());
        assertTrue(canAccess);
    }

    @Test
    void testPublicSkillAccessibleByAnyUser() {
        boolean canAccess = checker.canAccess(publicSkill, OTHER_USER_ID, Map.of());
        assertTrue(canAccess);
    }

    @Test
    void testNamespaceOnlySkillNotAccessibleByAnonymous() {
        boolean canAccess = checker.canAccess(namespaceOnlySkill, null, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void testNamespaceOnlySkillNotAccessibleByNonMember() {
        boolean canAccess = checker.canAccess(namespaceOnlySkill, OTHER_USER_ID, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void namespaceOnlySkillRemainsReadableByCurrentOwnerAfterMembershipRemoval() {
        assertTrue(checker.canAccess(namespaceOnlySkill, OWNER_ID, Map.of()));
        assertFalse(checker.canAccess(namespaceOnlySkill, OTHER_USER_ID, Map.of()));
    }

    @Test
    void testNamespaceOnlySkillAccessibleByMember() {
        Map<Long, NamespaceRole> roles = Map.of(NAMESPACE_ID, NamespaceRole.MEMBER);
        boolean canAccess = checker.canAccess(namespaceOnlySkill, OTHER_USER_ID, roles);
        assertTrue(canAccess);
    }

    @Test
    void testPrivateSkillNotAccessibleByAnonymous() {
        boolean canAccess = checker.canAccess(privateSkill, null, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void testPrivateSkillAccessibleByOwner() {
        boolean canAccess = checker.canAccess(privateSkill, OWNER_ID, Map.of());
        assertTrue(canAccess);
    }

    @Test
    void testPrivateSkillAccessibleByAdmin() {
        Map<Long, NamespaceRole> roles = Map.of(NAMESPACE_ID, NamespaceRole.ADMIN);
        boolean canAccess = checker.canAccess(privateSkill, ADMIN_USER_ID, roles);
        assertTrue(canAccess);
    }

    @Test
    void testPrivateSkillAccessibleByNamespaceOwner() {
        Map<Long, NamespaceRole> roles = Map.of(NAMESPACE_ID, NamespaceRole.OWNER);
        boolean canAccess = checker.canAccess(privateSkill, NAMESPACE_OWNER_ID, roles);
        assertTrue(canAccess);
    }

    @Test
    void testPrivateSkillNotAccessibleByRegularMember() {
        Map<Long, NamespaceRole> roles = Map.of(NAMESPACE_ID, NamespaceRole.MEMBER);
        boolean canAccess = checker.canAccess(privateSkill, OTHER_USER_ID, roles);
        assertFalse(canAccess);
    }

    @Test
    void testPrivateSkillNotAccessibleByNonMember() {
        boolean canAccess = checker.canAccess(privateSkill, OTHER_USER_ID, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void testUnpublishedSkillNotAccessibleByAnonymousEvenWhenPublic() {
        boolean canAccess = checker.canAccess(unpublishedPublicSkill, null, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void testUnpublishedSkillNotAccessibleByOtherUserEvenWhenPublic() {
        boolean canAccess = checker.canAccess(unpublishedPublicSkill, OTHER_USER_ID, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void testUnpublishedSkillNotAccessibleByAdmin() {
        Map<Long, NamespaceRole> roles = Map.of(NAMESPACE_ID, NamespaceRole.ADMIN);
        boolean canAccess = checker.canAccess(unpublishedPublicSkill, ADMIN_USER_ID, roles);
        assertFalse(canAccess);
    }

    @Test
    void testUnpublishedSkillAccessibleByOwner() {
        boolean canAccess = checker.canAccess(unpublishedPublicSkill, OWNER_ID, Map.of());
        assertTrue(canAccess);
    }

    @Test
    void testHiddenSkillNotAccessibleByAnonymous() {
        boolean canAccess = checker.canAccess(hiddenPublicSkill, null, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void testHiddenSkillNotAccessibleByOtherUser() {
        boolean canAccess = checker.canAccess(hiddenPublicSkill, OTHER_USER_ID, Map.of());
        assertFalse(canAccess);
    }

    @Test
    void testHiddenSkillAccessibleByOwner() {
        boolean canAccess = checker.canAccess(hiddenPublicSkill, OWNER_ID, Map.of());
        assertTrue(canAccess);
    }

    @Test
    void testHiddenSkillAccessibleByItsRecordedMaintainer() {
        // REQ-HO-12: after handover a hidden Skill is namespace-owned with a maintainer, and that
        // maintainer must keep exactly the access the responsible user has while it stays hidden.
        Skill hiddenHandedOver = Skill.namespaceOwned(NAMESPACE_ID, "hidden-handed-over", SkillVisibility.PRIVATE);
        hiddenHandedOver.assignMaintainer(OTHER_USER_ID);
        hiddenHandedOver.setLatestVersionId(14L);
        hiddenHandedOver.setHidden(true);

        VisibilityChecker responsibleAware = new VisibilityChecker(new SkillOwnerAccess() {
            @Override
            public boolean ownerRetainsAccess(Skill skill) {
                return true;
            }

            @Override
            public boolean isResponsible(Skill skill, String userId) {
                return skill.isNamespaceOwned()
                        ? userId != null && userId.equals(skill.getMaintainerId())
                        : userId != null && userId.equals(skill.getOwnerId());
            }
        });

        assertTrue(responsibleAware.canAccess(hiddenHandedOver, OTHER_USER_ID, Map.of()));
        // Still hidden from everyone else, including a plain member of the namespace.
        assertFalse(responsibleAware.canAccess(hiddenHandedOver, ADMIN_USER_ID,
                Map.of(NAMESPACE_ID, NamespaceRole.MEMBER)));
        assertFalse(responsibleAware.canAccess(hiddenHandedOver, null, Map.of()));
    }

    @Test
    void testHiddenSkillAccessibleByNamespaceAdmin() {
        Map<Long, NamespaceRole> roles = Map.of(NAMESPACE_ID, NamespaceRole.ADMIN);
        boolean canAccess = checker.canAccess(hiddenPublicSkill, ADMIN_USER_ID, roles);
        assertTrue(canAccess);
    }

    @Test
    void testSuperAdminCanAccessPrivateSkill() {
        boolean canAccess = checker.canAccess(privateSkill, OTHER_USER_ID, Map.of(), Set.of("SUPER_ADMIN"));
        assertTrue(canAccess);
    }

    @Test
    void testSuperAdminCanAccessHiddenSkill() {
        boolean canAccess = checker.canAccess(hiddenPublicSkill, OTHER_USER_ID, Map.of(), Set.of("SUPER_ADMIN"));
        assertTrue(canAccess);
    }

    @Test
    void testSuperAdminCanAccessUnpublishedSkill() {
        boolean canAccess = checker.canAccess(unpublishedPublicSkill, OTHER_USER_ID, Map.of(), Set.of("SUPER_ADMIN"));
        assertTrue(canAccess);
    }

    @Test
    void testNonSuperAdminPlatformRolesDoNotGrantAccess() {
        boolean canAccess = checker.canAccess(privateSkill, OTHER_USER_ID, Map.of(), Set.of("REVIEWER"));
        assertFalse(canAccess);
    }

    @Test
    void testEmptyPlatformRolesDoNotGrantAccess() {
        boolean canAccess = checker.canAccess(privateSkill, OTHER_USER_ID, Map.of(), Set.of());
        assertFalse(canAccess);
    }

    @Test
    void ownerWhoLeftTheTeamNamespaceReadsOnlyWhatAnyoneCanRead() {
        VisibilityChecker departed = new VisibilityChecker(skill -> false);

        assertFalse(departed.canAccess(namespaceOnlySkill, OWNER_ID, Map.of()));
        assertFalse(departed.canAccess(privateSkill, OWNER_ID, Map.of()));
        assertFalse(departed.canAccess(unpublishedPublicSkill, OWNER_ID, Map.of()));
        assertFalse(departed.canAccess(hiddenPublicSkill, OWNER_ID, Map.of()));
        assertTrue(departed.canAccess(publicSkill, OWNER_ID, Map.of()));
        assertTrue(departed.isDepartedOwner(privateSkill, OWNER_ID));
        assertEquals("error.skill.owner.membershipEnded",
                VisibilityChecker.readDenied(privateSkill, departed.isDepartedOwner(privateSkill, OWNER_ID)).messageCode());
    }

    @Test
    void aNamespaceOwnedMaintainerReadsPrivateAndUnpublishedContent() {
        Skill namespaceOwned = new Skill(NAMESPACE_ID, "maintained", OWNER_ID, SkillVisibility.PRIVATE);
        namespaceOwned.setLatestVersionId(20L);
        namespaceOwned.convertToNamespaceOwned(OTHER_USER_ID);
        SkillOwnerAccess responsible = new SkillOwnerAccess() {
            @Override
            public boolean ownerRetainsAccess(Skill skill) { return true; }

            @Override
            public boolean isResponsible(Skill skill, String userId) {
                return userId != null && userId.equals(skill.getMaintainerId());
            }
        };
        VisibilityChecker maintained = new VisibilityChecker(responsible);

        assertTrue(maintained.canAccess(namespaceOwned, OTHER_USER_ID, Map.of()));
        assertFalse(maintained.canAccess(namespaceOwned, OWNER_ID, Map.of()));
        assertFalse(maintained.isDepartedOwner(namespaceOwned, OTHER_USER_ID));
    }

    @Test
    void aMaintainerWhoLeftTheTeamNamespaceLosesInternalReads() {
        Skill namespaceOwned = new Skill(NAMESPACE_ID, "maintained", OWNER_ID, SkillVisibility.PRIVATE);
        namespaceOwned.setLatestVersionId(21L);
        namespaceOwned.convertToNamespaceOwned(OTHER_USER_ID);
        SkillOwnerAccess departed = new SkillOwnerAccess() {
            @Override
            public boolean ownerRetainsAccess(Skill skill) { return false; }

            @Override
            public boolean isResponsible(Skill skill, String userId) { return false; }
        };
        VisibilityChecker maintained = new VisibilityChecker(departed);

        assertFalse(maintained.canAccess(namespaceOwned, OTHER_USER_ID, Map.of()));
        assertTrue(maintained.isDepartedOwner(namespaceOwned, OTHER_USER_ID));
    }

    @Test
    void ownerMembershipDoesNotChangeOtherUsersOrAdministrators() {
        VisibilityChecker departed = new VisibilityChecker(skill -> false);

        assertTrue(departed.canAccess(privateSkill, ADMIN_USER_ID, Map.of(NAMESPACE_ID, NamespaceRole.ADMIN)));
        assertTrue(departed.canAccess(hiddenPublicSkill, NAMESPACE_OWNER_ID, Map.of(NAMESPACE_ID, NamespaceRole.OWNER)));
        assertTrue(departed.canAccess(namespaceOnlySkill, OTHER_USER_ID, Map.of(NAMESPACE_ID, NamespaceRole.MEMBER)));
        assertTrue(departed.canAccess(privateSkill, OTHER_USER_ID, Map.of(), Set.of("SUPER_ADMIN")));
        assertFalse(departed.isDepartedOwner(privateSkill, OTHER_USER_ID));
        assertEquals("error.skill.access.denied",
                VisibilityChecker.readDenied(privateSkill, departed.isDepartedOwner(privateSkill, OTHER_USER_ID)).messageCode());
    }
}
