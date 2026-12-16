package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DingTalkLoginAuditTest {
    private final AuditLogService audit = org.mockito.Mockito.mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = org.mockito.Mockito.mock(RequestIdAccessor.class);
    private final DingTalkLoginAudit service = new DingTalkLoginAudit(audit, requestIds);

    @BeforeEach
    void setUp() {
        when(requestIds.current()).thenReturn("req-1");
    }

    @Test
    void recordsLoginAndBindingEventsWithoutFullSubjectOrSecrets() {
        service.loginSucceeded("user-1", "org-1", "conn-1", "rev-1", "union-12345678", true);
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit).recordOrganizationLoginConnection(eq("user-1"), eq("DINGTALK_FIRST_LOGIN_BOUND"),
                eq("org-1"), eq("conn-1"), eq("req-1"), eq(true), detail.capture());
        assertThat(detail.getValue()).contains("revisionId", "accountCreated", "unio…5678")
                .doesNotContain("union-12345678", "secret", "token");

        service.linkRejected("user-1", "org-1", "conn-1", "rev-1", "CORRELATION_CONFLICT");
        ArgumentCaptor<String> rejected = ArgumentCaptor.forClass(String.class);
        verify(audit).recordOrganizationLoginConnection(eq("user-1"), eq("DINGTALK_IDENTITY_LINK_REJECTED"),
                eq("org-1"), eq("conn-1"), eq("req-1"), eq(false), rejected.capture());
        assertThat(rejected.getValue()).contains("CORRELATION_CONFLICT").doesNotContain("secret");
    }

    @Test
    void mapsProtocolFailuresToSafeCategories() {
        assertThat(DingTalkLoginAudit.failureCategory(
                new com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolException(
                        "dingtalk_not_enterprise_member")))
                .isEqualTo("dingtalk_not_enterprise_member");
        assertThat(DingTalkLoginAudit.failureCategory(new IllegalStateException("arbitrary")))
                .isEqualTo("unavailable");
    }

    @Test
    void usesUnavailableForEmptyCategoriesAndRejectsRawMatchers() {
        service.trialCompleted("user-1", "org-1", "conn-1", "rev-1", false, null, null);
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit).recordOrganizationLoginConnection(eq("user-1"), eq("DINGTALK_TRIAL_FAILED"),
                eq("org-1"), eq("conn-1"), eq("req-1"), eq(false), detail.capture());
        assertThat(detail.getValue()).contains("unavailable", "revisionId");
    }
}
