package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.ProbeOutcome;

/** DingTalk connections require a successful live trial, not only an app-credential probe. */
public final class DingTalkLiveTrialGate {
    private DingTalkLiveTrialGate() {
    }

    public static void require(LoginConnection connection, String revisionId,
                               LoginConnectionProbeRepository probes) {
        var probe = probes.find(connection.getOrganizationId(), connection.getId(), revisionId)
                .filter(ProbeOutcome::succeeded);
        if (!revisionId.equals(connection.getLastTestedRevisionId()) || probe.isEmpty()) {
            throw new DomainConflictException("error.loginConnection.revision.notTested");
        }
        if (connection.isDingtalk()
                && (probe.get().maskedSubject() == null || probe.get().maskedSubject().isBlank())) {
            throw new DomainConflictException("error.loginConnection.dingtalk.trialRequired");
        }
    }
}