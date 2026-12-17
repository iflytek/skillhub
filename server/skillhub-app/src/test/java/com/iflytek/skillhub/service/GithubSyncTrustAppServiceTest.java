package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.GithubSyncTrustResponse;
import com.iflytek.skillhub.githubsync.GithubSourceBinding;
import com.iflytek.skillhub.githubsync.GithubSourceRepository;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.GithubSyncManagementQueryRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class GithubSyncTrustAppServiceTest {

    private static final long CATALOG_NS = 1L;
    private static final long TEAM_NS = 2L;

    @Mock private GithubSourceRepository sources;
    @Mock private GithubSyncManagementQueryRepository management;
    @Mock private ReviewAutoPublicationHandoff handoff;
    @Mock private AuditLogService audits;
    @Mock private RequestIdAccessor requestIds;

    private GithubSyncTrustAppService service;
    private GithubSourceBinding catalogBinding;
    private GithubSourceBinding teamBinding;

    @BeforeEach
    void setUp() {
        service = new GithubSyncTrustAppService(sources, management, handoff, audits, requestIds);
        catalogBinding = new GithubSourceBinding(CATALOG_NS, 42L, "octocat", "hello-world",
                com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        teamBinding = new GithubSourceBinding(TEAM_NS, 42L, "octocat", "hello-world",
                com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        when(management.platformNamespaceId()).thenReturn(CATALOG_NS);
    }

    @Test
    void teamSourceIsRejectedAsNotFound() {
        when(sources.findById(9L)).thenReturn(Optional.of(teamBinding));
        assertThatThrownBy(() -> service.get(9L)).isInstanceOf(DomainNotFoundException.class);

        when(sources.findLockedById(9L)).thenReturn(Optional.of(teamBinding));
        assertThatThrownBy(() -> service.update(9L, true, "reason", "admin",
                new AuditRequestContext(null, null))).isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    void blankOrOversizedReasonIsRejected() {
        when(sources.findLockedById(7L)).thenReturn(Optional.of(catalogBinding));
        assertThatThrownBy(() -> service.update(7L, true, null, "admin", new AuditRequestContext(null, null)))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.update(7L, true, "   ", "admin", new AuditRequestContext(null, null)))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.update(7L, true, "x".repeat(2001), "admin", new AuditRequestContext(null, null)))
                .isInstanceOf(DomainBadRequestException.class);
        verify(sources, never()).save(any());
    }

    @Test
    void regrantKeepsGrantIdentityAndRevokeWhenUntrustedIsIdempotent() {
        when(sources.findLockedById(7L)).thenReturn(Optional.of(catalogBinding));
        when(sources.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.update(7L, true, "first reason", "admin-1", new AuditRequestContext(null, null));
        UUID first = catalogBinding.getAutoPublishTrustGrantId();

        service.update(7L, true, "second reason", "admin-2", new AuditRequestContext(null, null));
        assertThat(catalogBinding.getAutoPublishTrustGrantId()).isEqualTo(first);
        assertThat(catalogBinding.getAutoPublishTrustedBy()).isEqualTo("admin-2");
        assertThat(catalogBinding.getAutoPublishTrustReason()).isEqualTo("second reason");

        // Revoke hands off the in-flight work under the (still-single) grant identity.
        service.update(7L, false, null, "admin-2", new AuditRequestContext(null, null));
        verify(handoff).handOffSource(first);
        assertThat(catalogBinding.isAutoPublicationTrusted()).isFalse();

        // Revoking an already untrusted source is a no-op (no further handoff query).
        org.mockito.Mockito.clearInvocations(handoff);
        service.update(7L, false, null, "admin-2", new AuditRequestContext(null, null));
        verify(handoff, never()).handOffSource(any());
    }

    @Test
    void getReturnsTrustStateForCatalogSource() {
        catalogBinding.grantAutoPublication("admin", "trusted", Instant.parse("2026-12-17T10:00:00Z"));
        when(sources.findById(7L)).thenReturn(Optional.of(catalogBinding));

        GithubSyncTrustResponse response = service.get(7L);

        assertThat(response.trusted()).isTrue();
        assertThat(response.grantId()).isEqualTo(catalogBinding.getAutoPublishTrustGrantId());
        assertThat(response.policy()).containsEntry("scope", "UPDATE_ONLY");
    }

    @Test
    void auditLogRecordsTrimmedReasonOnGrantAndNullOnRevoke() {
        when(sources.findLockedById(7L)).thenReturn(Optional.of(catalogBinding));
        when(sources.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.update(7L, true, "  padded reason  ", "admin-1", new AuditRequestContext(null, null));

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audits).record(anyString(), eq("GITHUB_SYNC_TRUST_GRANT"), anyString(), any(),
                any(), any(), any(), detail.capture());
        assertThat(detail.getValue()).contains("\"reason\":\"padded reason\"");

        org.mockito.Mockito.clearInvocations(audits);
        service.update(7L, false, "  ignored  ", "admin-1", new AuditRequestContext(null, null));
        verify(audits).record(anyString(), eq("GITHUB_SYNC_TRUST_REVOKE"), anyString(), any(),
                any(), any(), any(), detail.capture());
        assertThat(detail.getValue()).doesNotContain("reason");
    }
}
