package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRecipient;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import com.iflytek.skillhub.dto.handover.HandoverRequestItemResponse;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.repository.HandoverRequestQueryRepository;
import com.iflytek.skillhub.exception.GlobalExceptionHandler;
import com.iflytek.skillhub.metrics.SkillHubMetrics;
import com.iflytek.skillhub.security.SensitiveLogSanitizer;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SkillHandoverControllerTest {

    private final SkillHandoverService service = mock(SkillHandoverService.class);
    private final HandoverRequestQueryRepository queryRepository = mock(HandoverRequestQueryRepository.class);
    private final ApiResponseFactory responseFactory = new ApiResponseFactory(
            new StaticMessageSource(), Clock.systemUTC(), mock(RequestIdAccessor.class));

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void hidesTheSurfaceWhileTheFeatureIsOff() throws Exception {
        authenticate(session("owner-1"));
        MockMvc mvc = mvc(false);

        mvc.perform(post("/api/web/skills/10/handover-requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"VOLUNTARY\",\"toUserId\":\"recipient-1\"}"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(service);
    }

    @Test
    void refusesTokenPrincipals() throws Exception {
        authenticate(token("owner-1"));
        MockMvc mvc = mvc(true);

        mvc.perform(post("/api/web/handover-requests/1/accept"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void startsARequestForASession() throws Exception {
        authenticate(session("owner-1"));
        when(service.start(10L, SkillHandoverKind.VOLUNTARY, "recipient-1", "owner-1", "please take over"))
                .thenReturn(request(1L, SkillHandoverStatus.PENDING));

        mvc(true).perform(post("/api/web/skills/10/handover-requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"VOLUNTARY\",\"toUserId\":\"recipient-1\",\"reason\":\"please take over\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.status").value("PENDING"));

        verify(service).start(10L, SkillHandoverKind.VOLUNTARY, "recipient-1", "owner-1", "please take over");
    }

    @Test
    void acceptsRejectsAndCancelsByRequestId() throws Exception {
        authenticate(session("recipient-1"));
        when(service.accept(1L, "recipient-1")).thenReturn(request(1L, SkillHandoverStatus.ACCEPTED));
        when(service.reject(1L, "recipient-1", "no")).thenReturn(request(1L, SkillHandoverStatus.REJECTED));
        when(service.cancel(1L, "recipient-1")).thenReturn(request(1L, SkillHandoverStatus.CANCELLED));
        MockMvc mvc = mvc(true);

        mvc.perform(post("/api/web/handover-requests/1/accept"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"));
        mvc.perform(post("/api/web/handover-requests/1/reject")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"no\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        mvc.perform(post("/api/web/handover-requests/1/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
    }

    @Test
    void searchesRecipientsForASessionWithBoundedPaging() throws Exception {
        authenticate(session("owner-1"));
        when(service.searchRecipients(10L, "owner-1", "rec", PageRequest.of(0, 100)))
                .thenReturn(new PageImpl<>(List.of(
                        new SkillHandoverRecipient("recipient-1", "Recipient One", null, NamespaceRole.MEMBER))));

        mvc(true).perform(get("/api/web/skills/10/handover-recipients")
                        .param("q", "rec")
                        .param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].userId").value("recipient-1"))
                .andExpect(jsonPath("$.data.items[0].displayName").value("Recipient One"))
                .andExpect(jsonPath("$.data.items[0].role").value("MEMBER"))
                .andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    void listsReceivedAndSentRequestsForASession() throws Exception {
        authenticate(session("recipient-1"));
        when(service.listReceived("recipient-1", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(request(1L, SkillHandoverStatus.PENDING))));
        when(service.listInitiated("recipient-1", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(request(2L, SkillHandoverStatus.CANCELLED))));
        when(queryRepository.toItems(any(), eq("recipient-1"))).thenAnswer(invocation -> {
            Page<SkillHandoverRequest> page = invocation.getArgument(0);
            return page.map(item -> new HandoverRequestItemResponse(item.getId(), item.getSkillId(),
                    "Demo", "demo", "team", item.getKind(), item.getStatus(), null, item.getInitiatedBy(),
                    "Initiator", item.getToUserId(), "Recipient", item.getExpiresAt(), item.getCreatedAt(),
                    item.getDecidedAt(), "PRIVATE", "ACTIVE", false, null, null, false, false));
        });

        MockMvc mvc = mvc(true);
        mvc.perform(get("/api/web/handover-requests/received"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(1))
                .andExpect(jsonPath("$.data.items[0].skillName").value("Demo"));
        mvc.perform(get("/api/web/handover-requests/sent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value("CANCELLED"));
    }

    @Test
    void exposesWhichKindsTheViewerMayStart() throws Exception {
        authenticate(session("owner-1"));
        when(service.eligibleKinds(10L, "owner-1"))
                .thenReturn(List.of(com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind.VOLUNTARY));
        when(service.pendingForSkill(10L)).thenReturn(Optional.empty());

        mvc(true).perform(get("/api/web/skills/10/handover-capabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kinds[0]").value("VOLUNTARY"));
    }

    @Test
    void returnsNoPendingRequestWhenTheSkillHasNone() throws Exception {
        authenticate(session("owner-1"));
        when(service.pendingForSkill(10L)).thenReturn(Optional.empty());

        mvc(true).perform(get("/api/web/skills/10/handover-request"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void recipientSearchIsHiddenWhileTheFeatureIsOff() throws Exception {
        authenticate(session("owner-1"));

        mvc(false).perform(get("/api/web/skills/10/handover-recipients"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(service);
    }

    private MockMvc mvc(boolean enabled) {
        RequestIdAccessor requestIdAccessor = mock(RequestIdAccessor.class);
        return MockMvcBuilders.standaloneSetup(new SkillHandoverController(service, queryRepository, responseFactory, enabled))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler(responseFactory,
                        mock(SensitiveLogSanitizer.class), mock(SkillHubMetrics.class), requestIdAccessor))
                .build();
    }

    private void authenticate(PlatformPrincipal principal) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private static PlatformPrincipal session(String userId) {
        return new PlatformPrincipal(userId, userId, null, null, "local", Set.of());
    }

    private static PlatformPrincipal token(String userId) {
        return new PlatformPrincipal(userId, userId, null, null, "api_token", Set.of(), Set.of());
    }

    private static SkillHandoverRequest request(Long id, SkillHandoverStatus status) {
        SkillHandoverRequest request = SkillHandoverRequest.start(
                10L, 20L, SkillHandoverKind.VOLUNTARY, SkillOwnershipType.USER,
                "owner-1", null, 0, "recipient-1", "owner-1", null,
                Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-15T00:00:00Z"));
        if (status == SkillHandoverStatus.ACCEPTED) {
            request.accept("recipient-1", Instant.parse("2026-12-01T00:01:00Z"));
        } else if (status == SkillHandoverStatus.REJECTED) {
            request.reject("recipient-1", "no", Instant.parse("2026-12-01T00:01:00Z"));
        } else if (status == SkillHandoverStatus.CANCELLED) {
            request.cancel("owner-1", Instant.parse("2026-12-01T00:01:00Z"));
        }
        try {
            var field = SkillHandoverRequest.class.getDeclaredField("id");
            field.setAccessible(true);
            field.set(request, id);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
        return request;
    }
}
