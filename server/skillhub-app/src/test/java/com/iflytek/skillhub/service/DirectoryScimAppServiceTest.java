package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.domain.organization.DirectoryConnection;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberService;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.ScimUserRequest;
import com.iflytek.skillhub.dto.ScimUserResource;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DirectoryScimAppServiceTest {

    private final DirectoryConnectionAppService connections = mock(DirectoryConnectionAppService.class);
    private final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final NamespaceMemberService namespaceMembers = mock(NamespaceMemberService.class);
    private final DirectoryScimAppService service = new DirectoryScimAppService(
            connections, memberships, audit, requestIds,
            Clock.fixed(Instant.parse("2026-11-26T00:00:02Z"), ZoneOffset.UTC),
            new DirectoryProvisioningProperties(), new ObjectMapper(), mock(DirectoryGroupRepository.class),
            namespaceMembers);

    private DirectoryConnection connection;

    @BeforeEach
    void setUp() {
        connection = DirectoryConnection.create(
                "org-1", "admin", "a".repeat(64), "token1234",
                Instant.parse("2026-11-26T00:00:00Z"));
        connection.activate(Instant.parse("2026-11-26T00:00:01Z"));
        when(connections.requireActiveScimConnection("org-1", connection.getId())).thenReturn(connection);
        when(connections.lockActiveScimConnection("org-1", connection.getId())).thenReturn(connection);
        when(requestIds.current()).thenReturn("request-1");
    }

    @Test
    void createIsIdempotentForSameExternalResource() {
        when(memberships.findByOrganizationIdAndSource(
                eq("org-1"), eq(MembershipSourceType.DIRECTORY), any(String.class)))
                .thenReturn(Optional.empty());
        when(memberships.save(any(OrganizationMembership.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        var first = service.create("org-1", connection.getId(), request("external-1", "alice"));

        assertThat(first.externalId()).isEqualTo("external-1");
        assertThat(first.userName()).isEqualTo("alice");
        verify(connections).lockActiveScimConnection("org-1", connection.getId());
        verify(memberships).save(any(OrganizationMembership.class));
    }

    @Test
    void createUpsertFromActiveToInactiveFlushesBeforeSourceAccessRecheck() {
        OrganizationMembership membership = OrganizationMembership.directoryProvisioned(
                "org-1", connection.getId() + ":external-1", "alice", "Alice", "alice@example.com",
                null, null, Instant.parse("2026-11-26T00:00:00Z"));
        membership.activate("usr_alice", Instant.parse("2026-11-26T00:00:01Z"));
        ScimUserRequest inactive = new ScimUserRequest(
                null, "external-1", "alice", "Alice", false, null,
                java.util.List.of(new ScimUserResource.ScimEmail(
                        "alice@example.com", "work", true)), null);
        when(memberships.findByOrganizationIdAndSource(
                eq("org-1"), eq(MembershipSourceType.DIRECTORY), any(String.class)))
                .thenReturn(Optional.of(membership));
        when(memberships.save(any(OrganizationMembership.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(namespaceMembers.lockUserThenFindEffectiveSourceGrantedNamespaceIds("usr_alice"))
                .thenReturn(java.util.List.of(7L));

        service.create("org-1", connection.getId(), inactive);

        var order = org.mockito.Mockito.inOrder(memberships, namespaceMembers);
        order.verify(memberships).flush();
        order.verify(namespaceMembers).recordSourceAccessLossForUser(
                "usr_alice", java.util.List.of(7L), "scim:" + connection.getId(),
                NamespaceMemberService.REASON_ORGANIZATION_MEMBERSHIP_INACTIVE);
    }

    @Test
    void deleteDeprovisionsDirectoryMembership() {
        OrganizationMembership membership = OrganizationMembership.directoryProvisioned(
                "org-1", connection.getId() + ":external-1", "alice", "Alice", "alice@example.com",
                null, null, Instant.parse("2026-11-26T00:00:00Z"));
        membership.activate("usr_alice", Instant.parse("2026-11-26T00:00:01Z"));
        when(memberships.findByOrganizationIdAndId("org-1", membership.getId()))
                .thenReturn(Optional.of(membership));
        when(memberships.save(any(OrganizationMembership.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(namespaceMembers.lockUserThenFindEffectiveSourceGrantedNamespaceIds("usr_alice"))
                .thenReturn(java.util.List.of(7L));

        service.delete("org-1", connection.getId(), membership.getId());

        assertThat(membership.getStatus().name()).isEqualTo("DEPROVISIONED");
        verify(connections).lockActiveScimConnection("org-1", connection.getId());
        verify(namespaceMembers).recordSourceAccessLossForUser(
                "usr_alice", java.util.List.of(7L), "scim:" + connection.getId(),
                com.iflytek.skillhub.domain.namespace.NamespaceMemberService
                        .REASON_ORGANIZATION_MEMBERSHIP_INACTIVE);
        verify(audit).recordOrganizationAdministration(
                eq(null), eq("DIRECTORY_USER_DEPROVISIONED"), eq("org-1"), eq(membership.getId()),
                eq("request-1"), eq("{\"actorType\":\"SCIM\",\"connectionId\":\"" + connection.getId() + "\"}"));
    }

    @Test
    void rejectsStaleIfMatchBeforeSaving() {
        OrganizationMembership membership = OrganizationMembership.directoryProvisioned(
                "org-1", connection.getId() + ":external-1", "alice", "Alice", "alice@example.com",
                null, null, Instant.parse("2026-11-26T00:00:00Z"));
        when(memberships.findByOrganizationIdAndId("org-1", membership.getId()))
                .thenReturn(Optional.of(membership));

        org.junit.jupiter.api.Assertions.assertThrows(
                com.iflytek.skillhub.exception.ScimProtocolException.class,
                () -> service.replace("org-1", connection.getId(), membership.getId(), request("external-1", "alice"),
                        "\"stale-version\""));
        org.mockito.Mockito.verify(memberships, org.mockito.Mockito.never())
                .save(any(OrganizationMembership.class));
        verify(connections).lockActiveScimConnection("org-1", connection.getId());
    }

    @Test
    void patchLocksTheSourceConnectionBeforeMutation() throws Exception {
        OrganizationMembership membership = OrganizationMembership.directoryProvisioned(
                "org-1", connection.getId() + ":external-1", "alice", "Alice", "alice@example.com",
                null, null, Instant.parse("2026-11-26T00:00:00Z"));
        membership.activate("usr_alice", Instant.parse("2026-11-26T00:00:01Z"));
        when(memberships.findByOrganizationIdAndId("org-1", membership.getId()))
                .thenReturn(Optional.of(membership));
        when(memberships.save(any(OrganizationMembership.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        var body = new ObjectMapper().readTree("""
                {"Operations":[{"op":"replace","path":"active","value":false}]}
                """);

        service.patch("org-1", connection.getId(), membership.getId(), body);

        assertThat(membership.getStatus().name()).isEqualTo("SUSPENDED");
        verify(connections).lockActiveScimConnection("org-1", connection.getId());
    }

    @Test
    void rejectsOversizedProfileField() {
        when(memberships.findByOrganizationIdAndSource(
                eq("org-1"), eq(MembershipSourceType.DIRECTORY), any(String.class)))
                .thenReturn(Optional.empty());
        var oversized = new com.iflytek.skillhub.dto.ScimUserRequest(
                null, "external-1", "a".repeat(257), "Alice", true, null, null, null);

        org.junit.jupiter.api.Assertions.assertThrows(
                com.iflytek.skillhub.exception.ScimProtocolException.class,
                () -> service.create("org-1", connection.getId(), oversized));
        org.mockito.Mockito.verify(memberships, org.mockito.Mockito.never())
                .save(any(OrganizationMembership.class));
    }

    @Test
    void rejectsOversizedRequestBodyBeforeWrite() {
        var failure = org.junit.jupiter.api.Assertions.assertThrows(
                com.iflytek.skillhub.exception.ScimProtocolException.class,
                () -> service.validateRequestSize(65_537));

        assertThat(failure.getStatus()).isEqualTo(org.springframework.http.HttpStatus.REQUEST_ENTITY_TOO_LARGE);
    }

    @Test
    void repeatedDeleteIsIdempotent() {
        OrganizationMembership membership = OrganizationMembership.directoryProvisioned(
                "org-1", connection.getId() + ":external-1", "alice", "Alice", "alice@example.com",
                null, null, Instant.parse("2026-11-26T00:00:00Z"));
        membership.deprovision(Instant.parse("2026-11-26T00:00:01Z"));
        when(memberships.findByOrganizationIdAndId("org-1", membership.getId()))
                .thenReturn(Optional.of(membership));

        service.delete("org-1", connection.getId(), membership.getId());

        assertThat(membership.getStatus().name()).isEqualTo("DEPROVISIONED");
        org.mockito.Mockito.verify(memberships, org.mockito.Mockito.never())
                .save(any(OrganizationMembership.class));
    }

    @Test
    void databaseFailureWhileLockingTheConnectionIsNotMaskedAsForbidden() {
        when(connections.lockActiveScimConnection("org-1", connection.getId()))
                .thenThrow(new IllegalStateException("database unavailable"));

        assertThatThrownBy(() -> service.create(
                "org-1", connection.getId(), request("external-1", "alice")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database unavailable");
    }

    @Test
    void missingConnectionStillMapsToScimForbidden() {
        when(connections.lockActiveScimConnection("org-1", connection.getId()))
                .thenThrow(new DomainNotFoundException("error.directory.connection.not-found"));

        assertThatThrownBy(() -> service.create(
                "org-1", connection.getId(), request("external-1", "alice")))
                .isInstanceOf(com.iflytek.skillhub.exception.ScimProtocolException.class)
                .satisfies(failure -> assertThat(
                        ((com.iflytek.skillhub.exception.ScimProtocolException) failure).getStatus())
                        .isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN));
    }

    private com.iflytek.skillhub.dto.ScimUserRequest request(String externalId, String userName) {
        return new com.iflytek.skillhub.dto.ScimUserRequest(
                null, externalId, userName, "Alice", true, null,
                java.util.List.of(new com.iflytek.skillhub.dto.ScimUserResource.ScimEmail(
                        "alice@example.com", "work", true)), null);
    }
}
