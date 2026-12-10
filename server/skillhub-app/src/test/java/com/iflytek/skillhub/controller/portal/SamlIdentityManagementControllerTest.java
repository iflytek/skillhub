package com.iflytek.skillhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.SamlConnectionAuditItemResponse;
import com.iflytek.skillhub.service.SamlConnectionAuditQueryService;
import com.iflytek.skillhub.service.SamlRegistrationService;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class SamlIdentityManagementControllerTest {
    private SamlRegistrationService registrations;
    private SamlConnectionAuditQueryService audits;
    private ApiResponseFactory responses;
    private SamlIdentityManagementController controller;

    @BeforeEach
    void setUp() {
        registrations = mock(SamlRegistrationService.class);
        audits = mock(SamlConnectionAuditQueryService.class);
        responses = mock(ApiResponseFactory.class);
        controller = new SamlIdentityManagementController(registrations, audits, responses);
    }

    @Test
    void auditEndpointDelegatesFiltersAndReturnsSafeProjection() {
        var page = new PageResponse<>(List.of(new SamlConnectionAuditItemResponse(1L, "SAML_TRIAL_COMPLETED",
                "TRIAL", "SUCCESS", "revision-1", "request-1", "actor", Instant.EPOCH)), 1, 0, 20);
        when(audits.list(eq("org"), eq("connection"), eq("actor"), eq(0), eq(20), eq("revision-1"),
                eq("TRIAL"), eq("SUCCESS"), eq("request-1"), eq(null), eq(null))).thenReturn(page);
        ApiResponse<PageResponse<SamlConnectionAuditItemResponse>> body = new ApiResponse<>(0, "ok", page,
                Instant.EPOCH, "request-1");
        when(responses.ok("response.success.read", page)).thenReturn(body);

        ResponseEntity<ApiResponse<PageResponse<SamlConnectionAuditItemResponse>>> result = controller.listSamlAudit(
                "org", "connection", new PlatformPrincipal("actor", "Actor", "actor@example.test", null,
                        "local", Set.of()), 0, 20, "revision-1", "TRIAL", "SUCCESS", "request-1", null, null);

        assertThat(result.getStatusCode().value()).isEqualTo(200);
        assertThat(result.getBody().data()).isSameAs(page);
        verify(audits).list("org", "connection", "actor", 0, 20, "revision-1", "TRIAL", "SUCCESS",
                "request-1", null, null);
        assertThat(result.getBody().data().items().getFirst()).extracting(SamlConnectionAuditItemResponse::revisionId)
                .isEqualTo("revision-1");
    }
}
