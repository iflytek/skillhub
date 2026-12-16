package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_AUDIT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.SamlConnectionAuditItemResponse;
import com.iflytek.skillhub.repository.SamlConnectionAuditQueryRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SamlConnectionAuditQueryServiceTest {
    private LoginConnectionRepository connections;
    private OrganizationAuthorizationService authorization;
    private SamlConnectionAuditQueryRepository audits;
    private SamlConnectionAuditQueryService service;

    @BeforeEach
    void setUp() {
        connections = mock(LoginConnectionRepository.class);
        authorization = mock(OrganizationAuthorizationService.class);
        audits = mock(SamlConnectionAuditQueryRepository.class);
        service = new SamlConnectionAuditQueryService(connections, authorization, audits);
    }

    @Test
    void tenantConnectionIdIsDeniedBeforeAuthorizationAndQuery() {
        when(connections.findByOrganizationIdAndId("org-a", "connection-b")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.list("org-a", "connection-b", "actor", 0, 20,
                null, null, null, null, null, null))
                .isInstanceOf(DomainNotFoundException.class);
        verifyNoInteractions(authorization, audits);
    }

    @Test
    void unsupportedConnectionIsNotAnAuditTarget() {
        LoginConnection connection = mock(LoginConnection.class);
        when(connection.isSaml()).thenReturn(false);
        when(connections.findByOrganizationIdAndId("org", "connection")).thenReturn(Optional.of(connection));

        assertThatThrownBy(() -> service.list("org", "connection", "actor", 0, 20,
                null, null, null, null, null, null))
                .isInstanceOf(DomainNotFoundException.class);
        verifyNoInteractions(authorization, audits);
    }

    @Test
    void requiresViewAuditAfterSamlVerificationAndReturnsProjection() {
        LoginConnection connection = mock(LoginConnection.class);
        when(connection.isSaml()).thenReturn(true);
        when(connection.getId()).thenReturn("connection");
        when(connections.findByOrganizationIdAndId("org", "connection")).thenReturn(Optional.of(connection));
        PageResponse<SamlConnectionAuditItemResponse> expected = new PageResponse<>(List.of(
                new SamlConnectionAuditItemResponse(1L, "SAML_TRIAL_COMPLETED", "TRIAL", "SUCCESS",
                        "revision-1", "request-1", "actor", null)), 1, 0, 20);
        when(audits.list("org", "connection", 0, 20, "revision-1", "TRIAL", "SUCCESS", "request-1",
                null, null)).thenReturn(expected);

        var result = service.list("org", "connection", "actor", 0, 20,
                " revision-1 ", " trial ", "success", " request-1 ", null, null);

        assertThat(result).isSameAs(expected);
        verify(authorization).requireAllowed("org", "actor", VIEW_AUDIT);
        verify(audits).list("org", "connection", 0, 20, "revision-1", "TRIAL", "SUCCESS", "request-1",
                null, null);
    }
}
