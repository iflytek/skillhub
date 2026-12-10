package com.iflytek.skillhub.domain.namespace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NamespaceAccessServiceTest {

    private static final Long NAMESPACE_ID = 9L;
    private static final String USER_ID = "source-member";

    @Test
    void sourceGrantParticipatesInEffectiveMembershipAndOutranksManualMember() {
        NamespaceMemberRepository members = org.mockito.Mockito.mock(NamespaceMemberRepository.class);
        NamespaceAccessGrantRepository grants =
                org.mockito.Mockito.mock(NamespaceAccessGrantRepository.class);
        NamespaceAccessService access = NamespaceAccessTestSupport.of(members, grants);

        org.mockito.Mockito.when(members.findByNamespaceIdAndUserId(NAMESPACE_ID, USER_ID))
                .thenReturn(Optional.of(new NamespaceMember(
                        NAMESPACE_ID, USER_ID, NamespaceRole.MEMBER)));
        org.mockito.Mockito.when(grants.findActiveRoleGrant(NAMESPACE_ID, USER_ID))
                .thenReturn(Optional.of(NamespaceRole.ADMIN));

        assertThat(access.isMember(NAMESPACE_ID, USER_ID)).isTrue();
        assertThat(access.isAdminOrOwner(NAMESPACE_ID, USER_ID)).isTrue();
        assertThat(access.findRole(NAMESPACE_ID, USER_ID)).contains(NamespaceRole.ADMIN);
    }

    @Test
    void manualMembershipRemainsWhenSourceGrantIsAbsent() {
        NamespaceMemberRepository members = org.mockito.Mockito.mock(NamespaceMemberRepository.class);
        NamespaceAccessGrantRepository grants =
                org.mockito.Mockito.mock(NamespaceAccessGrantRepository.class);
        NamespaceAccessService access = NamespaceAccessTestSupport.of(members, grants);

        org.mockito.Mockito.when(members.findByNamespaceIdAndUserId(NAMESPACE_ID, USER_ID))
                .thenReturn(Optional.of(new NamespaceMember(
                        NAMESPACE_ID, USER_ID, NamespaceRole.MEMBER)));
        org.mockito.Mockito.when(grants.findActiveRoleGrant(NAMESPACE_ID, USER_ID))
                .thenReturn(Optional.empty());

        assertThat(access.findRole(NAMESPACE_ID, USER_ID)).contains(NamespaceRole.MEMBER);
    }

    @Test
    void bulkRoleResolutionUnionsAndDeduplicatesManualAndSourceUsers() {
        NamespaceMemberRepository members = org.mockito.Mockito.mock(NamespaceMemberRepository.class);
        NamespaceAccessGrantRepository grants =
                org.mockito.Mockito.mock(NamespaceAccessGrantRepository.class);
        NamespaceAccessService access = NamespaceAccessTestSupport.of(members, grants);

        org.mockito.Mockito.when(members.findByNamespaceIdAndUserIdIn(
                        NAMESPACE_ID, List.of("manual-admin", "both", "manual-member")))
                .thenReturn(List.of(
                        new NamespaceMember(NAMESPACE_ID, "manual-admin", NamespaceRole.ADMIN),
                        new NamespaceMember(NAMESPACE_ID, "both", NamespaceRole.MEMBER),
                        new NamespaceMember(NAMESPACE_ID, "manual-member", NamespaceRole.MEMBER)));
        org.mockito.Mockito.when(grants.findActiveRoleGrantsForUsers(
                        NAMESPACE_ID, List.of("manual-admin", "both", "manual-member")))
                .thenReturn(Map.of("both", NamespaceRole.ADMIN));
        org.mockito.Mockito.when(members.findByNamespaceIdAndRoleIn(
                        NAMESPACE_ID, Set.of(NamespaceRole.OWNER, NamespaceRole.ADMIN)))
                .thenReturn(List.of(
                        new NamespaceMember(NAMESPACE_ID, "manual-admin", NamespaceRole.ADMIN)));
        org.mockito.Mockito.when(grants.findActiveRoleGrantsForNamespace(NAMESPACE_ID))
                .thenReturn(Map.of("both", NamespaceRole.ADMIN));

        assertThat(access.rolesForUsers(
                        NAMESPACE_ID, List.of("manual-admin", "both", "manual-member")))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "manual-admin", NamespaceRole.ADMIN,
                        "both", NamespaceRole.ADMIN,
                        "manual-member", NamespaceRole.MEMBER));
        assertThat(access.usersWithRoleIn(
                        NAMESPACE_ID, Set.of(NamespaceRole.OWNER, NamespaceRole.ADMIN)))
                .containsExactly("both", "manual-admin");
    }
}
