package com.iflytek.skillhub.domain.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class OrganizationMembershipDirectoryTest {

    private static final Instant NOW = Instant.parse("2026-11-26T00:00:00Z");

    @Test
    void directoryProfileChangesDoNotCreatePlatformIdentity() {
        OrganizationMembership membership = OrganizationMembership.directoryProvisioned(
                "org-1", "connection-1:user-1", "alice", "Alice", "alice@example.com",
                "Engineering", "E-1", NOW);

        assertThat(membership.getSourceType()).isEqualTo(MembershipSourceType.DIRECTORY);
        assertThat(membership.getUserId()).isNull();
        assertThat(membership.getStatus()).isEqualTo(OrganizationMembershipStatus.PROVISIONED);

        membership.updateDirectoryProfile(
                "alice", "Alice Chen", "alice.chen@example.com", "Platform", "E-1", NOW.plusSeconds(1));

        assertThat(membership.getDisplayName()).isEqualTo("Alice Chen");
        assertThat(membership.getPrimaryEmail()).isEqualTo("alice.chen@example.com");
        assertThat(membership.getUserId()).isNull();
    }

    @Test
    void resumeRequiresFirstLoginOnlyForAnUnboundMember() {
        var member = OrganizationMembership.directoryProvisioned(
                "org-1", "connection-1:user-1", "alice", "Alice", null, null, null, NOW);
        member.applyDirectoryActive(false, NOW.plusSeconds(1));
        member.applyDirectoryActive(true, NOW.plusSeconds(2));
        assertThat(member.getStatus()).isEqualTo(OrganizationMembershipStatus.PROVISIONED);
        assertThat(member.getUserId()).isNull();

        member.activate("usr-alice", NOW.plusSeconds(3));
        member.applyDirectoryActive(false, NOW.plusSeconds(4));
        long suspendedVersion = member.getAuthorityVersion();
        member.applyDirectoryActive(true, NOW.plusSeconds(5));
        member.applyDirectoryActive(true, NOW.plusSeconds(6));
        assertThat(member.getStatus()).isEqualTo(OrganizationMembershipStatus.ACTIVE);
        assertThat(member.getUserId()).isEqualTo("usr-alice");
        assertThat(member.getAuthorityVersion()).isEqualTo(suspendedVersion + 1);
    }

    @Test
    void replayOfActiveDirectoryStateRecoversAPreviouslyBoundProvisionedMember() {
        var member = OrganizationMembership.directoryProvisioned(
                "org-1", "connection-1:user-1", "alice", "Alice", null, null, null, NOW);
        member.activate("usr-alice", NOW.plusSeconds(1));
        member.deprovision(NOW.plusSeconds(2));
        member.applyDirectoryActive(true, NOW.plusSeconds(3));
        assertThat(member.getStatus()).isEqualTo(OrganizationMembershipStatus.DEPROVISIONED);
        member.restoreDirectory(NOW.plusSeconds(4));
        member.applyDirectoryActive(true, NOW.plusSeconds(4));
        assertThat(member.getUserId()).isEqualTo("usr-alice");
        assertThat(member.getStatus()).isEqualTo(OrganizationMembershipStatus.ACTIVE);
    }

    @Test
    void directoryDeprovisionCanBeRestoredWithoutChangingSource() {
        OrganizationMembership membership = OrganizationMembership.directoryProvisioned(
                "org-1", "connection-1:user-1", "alice", "Alice", "alice@example.com",
                null, null, NOW);

        membership.deprovision(NOW.plusSeconds(1));
        membership.restoreDirectory(NOW.plusSeconds(2));

        assertThat(membership.getStatus()).isEqualTo(OrganizationMembershipStatus.PROVISIONED);
        assertThat(membership.getSourceId()).isEqualTo("connection-1:user-1");
    }
}
