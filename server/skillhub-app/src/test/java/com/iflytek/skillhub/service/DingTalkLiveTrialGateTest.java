package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.ProbeOutcome;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DingTalkLiveTrialGateTest {
    @Test
    void requiresSuccessfulLiveTrialBeforeDingTalkActivation() {
        LoginConnection connection = mock(LoginConnection.class);
        LoginConnectionProbeRepository probes = mock(LoginConnectionProbeRepository.class);
        when(connection.isDingtalk()).thenReturn(true);
        when(connection.getOrganizationId()).thenReturn("org-1");
        when(connection.getId()).thenReturn("conn-1");
        when(connection.getLastTestedRevisionId()).thenReturn("rev-1");
        when(probes.find(anyString(), anyString(), anyString())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> DingTalkLiveTrialGate.require(connection, "rev-1", probes))
                .isInstanceOf(DomainConflictException.class)
                .hasMessage("error.loginConnection.revision.notTested");

        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        when(probes.find(eq("org-1"), eq("conn-1"), eq("rev-1"))).thenReturn(
                Optional.of(new ProbeOutcome("SUCCEEDED", null, now, null, "req-1")));
        assertThatThrownBy(() -> DingTalkLiveTrialGate.require(connection, "rev-1", probes))
                .isInstanceOf(DomainConflictException.class)
                .hasMessage("error.loginConnection.dingtalk.trialRequired");

        when(probes.find(eq("org-1"), eq("conn-1"), eq("rev-1"))).thenReturn(
                Optional.of(new ProbeOutcome("SUCCEEDED", null, now, "unio…5678", "req-1")));
        assertThatCode(() -> DingTalkLiveTrialGate.require(connection, "rev-1", probes))
                .doesNotThrowAnyException();
    }
}
