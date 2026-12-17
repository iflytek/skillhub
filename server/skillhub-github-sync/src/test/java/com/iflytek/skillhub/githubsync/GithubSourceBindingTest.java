package com.iflytek.skillhub.githubsync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.domain.skill.SkillVisibility;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class GithubSourceBindingTest {

    private GithubSourceBinding binding() {
        return new GithubSourceBinding(1L, 42L, "octocat", "hello-world", SkillVisibility.PUBLIC);
    }

    @Test
    void newBindingIsUntrusted() {
        GithubSourceBinding binding = binding();
        assertThat(binding.isAutoPublicationTrusted()).isFalse();
        assertThat(binding.getAutoPublishTrustGrantId()).isNull();
        assertThat(binding.getAutoPublishTrustPolicyJson()).isEmpty();
    }

    @Test
    void grantRecordsActorReasonAndUpdateOnlyPolicy() {
        GithubSourceBinding binding = binding();
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        binding.grantAutoPublication("admin-1", "trusted upstream", now);

        assertThat(binding.isAutoPublicationTrusted()).isTrue();
        assertThat(binding.getAutoPublishTrustGrantId()).isNotNull();
        assertThat(binding.getAutoPublishTrustedBy()).isEqualTo("admin-1");
        assertThat(binding.getAutoPublishTrustedAt()).isEqualTo(now);
        assertThat(binding.getAutoPublishTrustReason()).isEqualTo("trusted upstream");
        assertThat(binding.getAutoPublishTrustPolicyJson()).containsEntry("scope", "UPDATE_ONLY");
    }

    @Test
    void regrantProducesAFreshGrantIdentity() {
        GithubSourceBinding binding = binding();
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        binding.grantAutoPublication("admin-1", "first", now);
        java.util.UUID first = binding.getAutoPublishTrustGrantId();
        binding.revokeAutoPublication();
        binding.grantAutoPublication("admin-1", "second", now);

        assertThat(binding.getAutoPublishTrustGrantId()).isNotNull().isNotEqualTo(first);
    }

    @Test
    void revokeClearsEveryTrustField() {
        GithubSourceBinding binding = binding();
        binding.grantAutoPublication("admin-1", "reason", Instant.parse("2026-12-17T10:00:00Z"));
        binding.revokeAutoPublication();

        assertThat(binding.isAutoPublicationTrusted()).isFalse();
        assertThat(binding.getAutoPublishTrustGrantId()).isNull();
        assertThat(binding.getAutoPublishTrustedBy()).isNull();
        assertThat(binding.getAutoPublishTrustedAt()).isNull();
        assertThat(binding.getAutoPublishTrustReason()).isNull();
        assertThat(binding.getAutoPublishTrustPolicyJson()).isEmpty();
    }

    @Test
    void grantRejectsBlankOrOversizedReason() {
        GithubSourceBinding binding = binding();
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        assertThatThrownBy(() -> binding.grantAutoPublication("admin-1", null, now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> binding.grantAutoPublication("admin-1", "   ", now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> binding.grantAutoPublication("admin-1", "x".repeat(2001), now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(binding.isAutoPublicationTrusted()).isFalse();
    }

    @Test
    void reasonIsTrimmedOnGrantAndRefresh() {
        GithubSourceBinding binding = binding();
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        binding.grantAutoPublication("admin-1", "  trusted upstream  ", now);
        assertThat(binding.getAutoPublishTrustReason()).isEqualTo("trusted upstream");
        java.util.UUID first = binding.getAutoPublishTrustGrantId();

        binding.updateAutoPublicationTrust("admin-2", "  refreshed  ", now.plusSeconds(1));
        assertThat(binding.getAutoPublishTrustGrantId()).isEqualTo(first);
        assertThat(binding.getAutoPublishTrustedBy()).isEqualTo("admin-2");
        assertThat(binding.getAutoPublishTrustReason()).isEqualTo("refreshed");

        binding.revokeAutoPublication();
        assertThatThrownBy(() -> binding.updateAutoPublicationTrust("admin-2", "again", now))
                .isInstanceOf(IllegalStateException.class);
    }
}
