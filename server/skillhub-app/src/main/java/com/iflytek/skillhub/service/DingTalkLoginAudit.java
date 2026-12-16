package com.iflytek.skillhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolException;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Records redacted DingTalk login, binding, rejection and live-trial audit events. */
@Component
public class DingTalkLoginAudit {
    private static final Logger log = LoggerFactory.getLogger(DingTalkLoginAudit.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;

    public DingTalkLoginAudit(AuditLogService audit, RequestIdAccessor requestIds) {
        this.audit = audit;
        this.requestIds = requestIds;
    }

    void loginSucceeded(String actorUserId, String organizationId, String connectionId, String revisionId,
                        String subject, boolean accountCreated) {
        record(actorUserId, accountCreated ? "DINGTALK_FIRST_LOGIN_BOUND" : "DINGTALK_LOGIN_SUCCEEDED",
                organizationId, connectionId, revisionId, "success", subject, true, accountCreated);
    }

    void loginRejected(String actorUserId, String organizationId, String connectionId, String revisionId,
                       String category) {
        record(actorUserId, "DINGTALK_LOGIN_REJECTED", organizationId, connectionId, revisionId,
                safeCategory(category), null, false, null);
    }

    void linkSucceeded(String actorUserId, String organizationId, String connectionId, String revisionId,
                       String subject) {
        record(actorUserId, "DINGTALK_IDENTITY_LINKED", organizationId, connectionId, revisionId,
                "success", subject, true, null);
    }

    void linkRejected(String actorUserId, String organizationId, String connectionId, String revisionId,
                      String category) {
        record(actorUserId, "DINGTALK_IDENTITY_LINK_REJECTED", organizationId, connectionId, revisionId,
                safeCategory(category), null, false, null);
    }

    void trialCompleted(String actorUserId, String organizationId, String connectionId, String revisionId,
                        boolean success, String category, String subject) {
        record(actorUserId, success ? "DINGTALK_TRIAL_COMPLETED" : "DINGTALK_TRIAL_FAILED",
                organizationId, connectionId, revisionId, safeCategory(category), subject, success, null);
    }

    private void record(String actorUserId, String action, String organizationId, String connectionId,
                        String revisionId, String category, String subject, boolean success, Boolean accountCreated) {
        var detail = MAPPER.createObjectNode();
        if (revisionId != null) {
            detail.put("revisionId", revisionId);
        }
        detail.put("category", safeCategory(category));
        if (subject != null && !subject.isBlank()) {
            detail.put("maskedSubject", mask(subject));
        }
        if (accountCreated != null) {
            detail.put("accountCreated", accountCreated);
        }
        try {
            audit.recordOrganizationLoginConnection(actorUserId, action, organizationId, connectionId,
                    requestIds.current(), success, detail.toString());
        } catch (RuntimeException auditFailure) {
            log.warn("Failed to record DingTalk audit action {}", action, auditFailure);
        }
    }

    static String failureCategory(RuntimeException failure) {
        if (failure instanceof DingTalkProtocolException
                && failure.getMessage() != null
                && failure.getMessage().matches("dingtalk_[a-z0-9_]{1,63}")) {
            return failure.getMessage();
        }
        return "unavailable";
    }

    private static String safeCategory(String category) {
        if (category == null || category.isBlank()) {
            return "unavailable";
        }
        String normalized = category.replaceAll("[^A-Za-z0-9._-]", "_");
        return normalized.substring(0, Math.min(64, normalized.length()));
    }

    private static String mask(String subject) {
        return subject.length() <= 8 ? "DingTalk user"
                : subject.substring(0, 4) + "…" + subject.substring(subject.length() - 4);
    }
}