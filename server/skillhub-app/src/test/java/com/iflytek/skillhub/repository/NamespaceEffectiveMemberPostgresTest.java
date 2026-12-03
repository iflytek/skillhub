package com.iflytek.skillhub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceEffectiveMember;
import com.iflytek.skillhub.domain.namespace.NamespaceEffectiveMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserStatus;
import com.iflytek.skillhub.infra.jpa.JdbcNamespaceEffectiveMemberRepository;
import com.iflytek.skillhub.infra.jpa.NamespaceJpaRepository;
import com.iflytek.skillhub.infra.jpa.NamespaceMemberJpaRepository;
import com.iflytek.skillhub.infra.jpa.UserAccountJpaRepository;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Verifies the effective-member SQL used by responsibility handover recipients. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import(JdbcNamespaceEffectiveMemberRepository.class)
class NamespaceEffectiveMemberPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired NamespaceJpaRepository namespaces;
    @Autowired NamespaceMemberJpaRepository members;
    @Autowired UserAccountJpaRepository users;
    @Autowired NamespaceEffectiveMemberRepository effectiveMembers;
    @Autowired JdbcTemplate jdbc;

    @Test
    void unionsManualAndSourceAccessWithHighestRoleAndExcludesInactiveAuthorities() {
        Fixture fixture = fixture();
        Namespace otherNamespace = namespaces.saveAndFlush(
                new Namespace("other-" + fixture.suffix(), "Other", fixture.owner()));

        members.saveAndFlush(new NamespaceMember(
                fixture.namespaceId(), fixture.manual(), NamespaceRole.MEMBER));
        members.saveAndFlush(new NamespaceMember(
                fixture.namespaceId(), fixture.duplicate(), NamespaceRole.MEMBER));
        members.saveAndFlush(new NamespaceMember(
                fixture.namespaceId(), fixture.system(), NamespaceRole.MEMBER));
        members.saveAndFlush(new NamespaceMember(
                fixture.namespaceId(), fixture.inactiveAccount(), NamespaceRole.MEMBER));

        grant(fixture, fixture.duplicate(), NamespaceRole.ADMIN, fixture.organization(),
                fixture.connection(), fixture.namespaceId(), "duplicate");
        grant(fixture, fixture.sourceOwner(), NamespaceRole.OWNER, fixture.organization(),
                fixture.connection(), fixture.namespaceId(), "source-owner");
        grant(fixture, fixture.sourceMember(), NamespaceRole.MEMBER, fixture.organization(),
                fixture.connection(), fixture.namespaceId(), "source-member");
        grant(fixture, fixture.fifth(), NamespaceRole.MEMBER, fixture.organization(),
                fixture.connection(), fixture.namespaceId(), "fifth");
        grant(fixture, fixture.inactiveMembership(), NamespaceRole.MEMBER, fixture.organization(),
                fixture.connection(), fixture.namespaceId(), "inactive-membership");
        grant(fixture, fixture.inactiveAccount(), NamespaceRole.MEMBER, fixture.organization(),
                fixture.connection(), fixture.namespaceId(), "inactive-account");
        grant(fixture, fixture.otherNamespace(), NamespaceRole.MEMBER, fixture.organization(),
                fixture.connection(), otherNamespace.getId(), "other-namespace");
        grant(fixture, fixture.inactiveOrganization(), NamespaceRole.MEMBER,
                fixture.inactiveOrganizationId(), fixture.inactiveConnection(),
                fixture.namespaceId(), "inactive-organization");

        Page<NamespaceEffectiveMember> first = effectiveMembers.searchEligibleMembers(
                fixture.namespaceId(), fixture.owner(), null, PageRequest.of(0, 2));
        Page<NamespaceEffectiveMember> second = effectiveMembers.searchEligibleMembers(
                fixture.namespaceId(), fixture.owner(), null, PageRequest.of(1, 2));
        Page<NamespaceEffectiveMember> third = effectiveMembers.searchEligibleMembers(
                fixture.namespaceId(), fixture.owner(), null, PageRequest.of(2, 2));

        assertThat(first.getTotalElements()).isEqualTo(5);
        assertThat(first.getContent()).extracting(NamespaceEffectiveMember::userId)
                .containsExactly(fixture.duplicate(), fixture.manual());
        assertThat(first.getContent()).extracting(NamespaceEffectiveMember::role)
                .containsExactly(NamespaceRole.ADMIN, NamespaceRole.MEMBER);
        assertThat(second.getContent()).extracting(NamespaceEffectiveMember::userId)
                .containsExactly(fixture.sourceOwner(), fixture.sourceMember());
        assertThat(second.getContent()).extracting(NamespaceEffectiveMember::role)
                .containsExactly(NamespaceRole.OWNER, NamespaceRole.MEMBER);
        assertThat(third.getContent()).extracting(NamespaceEffectiveMember::userId)
                .containsExactly(fixture.fifth());

        Set<String> paged = new HashSet<>();
        first.getContent().forEach(member -> paged.add(member.userId()));
        second.getContent().forEach(member -> paged.add(member.userId()));
        third.getContent().forEach(member -> paged.add(member.userId()));
        assertThat(paged).containsExactlyInAnyOrder(
                fixture.duplicate(),
                fixture.manual(),
                fixture.sourceOwner(),
                fixture.sourceMember(),
                fixture.fifth());
    }

    private Fixture fixture() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String owner = "owner-" + suffix;
        String manual = "manual-" + suffix;
        String duplicate = "duplicate-" + suffix;
        String sourceOwner = "source-owner-" + suffix;
        String sourceMember = "source-member-" + suffix;
        String fifth = "echo-" + suffix;
        String inactiveMembership = "inactive-membership-" + suffix;
        String inactiveAccount = "inactive-account-" + suffix;
        String otherNamespace = "other-namespace-" + suffix;
        String system = "system-" + suffix;
        String inactiveOrganization = "inactive-org-user-" + suffix;

        List<String> activeUsers = List.of(
                owner, manual, duplicate, sourceOwner, sourceMember, fifth,
                inactiveMembership, otherNamespace);
        activeUsers.forEach(user -> users.saveAndFlush(
                new UserAccount(user, displayName(user), user + "@example.test", null)));
        UserAccount disabled = new UserAccount(
                inactiveAccount, "Disabled " + suffix, inactiveAccount + "@example.test", null);
        disabled.setStatus(UserStatus.DISABLED);
        users.saveAndFlush(disabled);
        users.saveAndFlush(UserAccount.systemAccount(
                system, "System " + suffix, system + "@example.test", null));
        users.saveAndFlush(new UserAccount(
                inactiveOrganization, "Inactive Organization " + suffix,
                inactiveOrganization + "@example.test", null));

        Namespace namespace = namespaces.saveAndFlush(
                new Namespace("effective-" + suffix, "Effective members", owner));
        members.saveAndFlush(new NamespaceMember(
                namespace.getId(), owner, NamespaceRole.OWNER));

        String organization = "org-" + suffix;
        String connection = "connection-" + suffix;
        insertOrganization(organization, "org-" + suffix, "ACTIVE", owner);
        insertConnection(connection, organization, owner, "ACTIVE");
        insertMembership(organization, owner, "ACTIVE", "manual-owner");
        insertMembership(organization, manual, "ACTIVE", "manual-member");
        insertMembership(organization, duplicate, "ACTIVE", "duplicate");
        insertMembership(organization, sourceOwner, "ACTIVE", "source-owner");
        insertMembership(organization, sourceMember, "ACTIVE", "source-member");
        insertMembership(organization, fifth, "ACTIVE", "fifth");
        insertMembership(organization, inactiveMembership, "SUSPENDED", "inactive-membership");
        insertMembership(organization, inactiveAccount, "ACTIVE", "inactive-account");
        insertMembership(organization, otherNamespace, "ACTIVE", "other-namespace");
        insertMembership(organization, system, "ACTIVE", "system");

        String inactiveOrganizationId = "inactive-org-" + suffix;
        String inactiveConnection = "inactive-connection-" + suffix;
        insertOrganization(
                inactiveOrganizationId, "inactive-org-" + suffix, "SUSPENDED", owner);
        insertConnection(inactiveConnection, inactiveOrganizationId, owner, "ACTIVE");
        insertMembership(
                inactiveOrganizationId, inactiveOrganization, "ACTIVE", "inactive-organization");

        return new Fixture(
                suffix,
                organization,
                connection,
                namespace.getId(),
                owner,
                manual,
                duplicate,
                sourceOwner,
                sourceMember,
                fifth,
                inactiveMembership,
                inactiveAccount,
                otherNamespace,
                system,
                inactiveOrganizationId,
                inactiveConnection,
                inactiveOrganization);
    }

    private void grant(
            Fixture fixture,
            String userId,
            NamespaceRole role,
            String organization,
            String connection,
            Long namespaceId,
            String group
    ) {
        String mappingId = "mapping-" + UUID.randomUUID();
        String grantId = "grant-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id,
                     namespace_id, namespace_role, status, revision, created_by, updated_by,
                     created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', 0, ?, ?, now(), now())
                """, mappingId, organization, connection, group, namespaceId, role.name(),
                fixture.owner(), fixture.owner());
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id,
                     namespace_id, user_id, namespace_role, status, revision, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 0, now(), now())
                """, grantId, organization, mappingId, connection, group, namespaceId,
                userId, role.name());
    }

    private void insertOrganization(
            String id,
            String slug,
            String status,
            String owner
    ) {
        jdbc.update("""
                INSERT INTO organization
                    (id, slug, display_name, status, authority_version, created_by,
                     created_at, updated_at, version)
                VALUES (?, ?, ?, ?, 0, ?, now(), now(), 0)
                """, id, slug, slug, status, owner);
    }

    private void insertConnection(
            String id,
            String organization,
            String owner,
            String status
    ) {
        jdbc.update("""
                INSERT INTO directory_connection
                    (id, organization_id, protocol, status, secret_hash, secret_version,
                     token_hint, authority_version, created_by, created_at, updated_at, version)
                VALUES (?, ?, 'SCIM_2_0', ?, ?, 1, '1234', 0, ?, now(), now(), 0)
                """, id, organization, status, "a".repeat(64), owner);
    }

    private void insertMembership(
            String organization,
            String userId,
            String status,
            String source
    ) {
        jdbc.update("""
                INSERT INTO organization_membership
                    (id, organization_id, user_id, status, source_type, source_id,
                     authority_version, created_at, updated_at, version)
                VALUES (?, ?, ?, ?, 'MANUAL', ?, 0, now(), now(), 0)
                """, "membership-" + UUID.randomUUID(), organization, userId, status, source);
    }

    private String displayName(String userId) {
        if (userId.startsWith("duplicate-")) {
            return "Alpha " + userId.substring(userId.indexOf('-') + 1);
        }
        if (userId.startsWith("manual-")) {
            return "Bravo " + userId.substring(userId.indexOf('-') + 1);
        }
        if (userId.startsWith("source-owner-")) {
            return "Charlie " + userId.substring(userId.lastIndexOf('-') + 1);
        }
        if (userId.startsWith("source-member-")) {
            return "Delta " + userId.substring(userId.lastIndexOf('-') + 1);
        }
        if (userId.startsWith("echo-")) {
            return "Echo " + userId.substring(userId.indexOf('-') + 1);
        }
        return "Inactive " + userId;
    }

    private record Fixture(
            String suffix,
            String organization,
            String connection,
            Long namespaceId,
            String owner,
            String manual,
            String duplicate,
            String sourceOwner,
            String sourceMember,
            String fifth,
            String inactiveMembership,
            String inactiveAccount,
            String otherNamespace,
            String system,
            String inactiveOrganizationId,
            String inactiveConnection,
            String inactiveOrganization
    ) {
    }
}
