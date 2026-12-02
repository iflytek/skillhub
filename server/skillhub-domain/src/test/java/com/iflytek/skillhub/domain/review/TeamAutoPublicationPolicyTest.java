package com.iflytek.skillhub.domain.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TeamAutoPublicationPolicyTest {

    @Test
    void sourceProjectedAccessCannotSupplyTheManualAutoPublicationGrant() {
        NamespaceMemberRepository members = mock(NamespaceMemberRepository.class);
        TeamAutoPublicationPolicy policy = new TeamAutoPublicationPolicy(members, skill -> true);
        when(members.findByNamespaceIdAndUserId(9L, "directory-member"))
                .thenReturn(Optional.empty());

        assertThat(policy.activeGrant(9L, "directory-member")).isEmpty();
    }
}
