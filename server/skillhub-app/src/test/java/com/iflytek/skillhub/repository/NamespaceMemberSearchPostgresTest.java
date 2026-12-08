package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserStatus;
import com.iflytek.skillhub.infra.jpa.NamespaceJpaRepository;
import com.iflytek.skillhub.infra.jpa.NamespaceMemberJpaRepository;
import com.iflytek.skillhub.infra.jpa.UserAccountJpaRepository;
import com.iflytek.skillhub.support.PostgresTestImage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the handover recipient query against real PostgreSQL (REQ-HO-02). */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
class NamespaceMemberSearchPostgresTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private NamespaceJpaRepository namespaces;
    @Autowired private NamespaceMemberJpaRepository members;
    @Autowired private UserAccountJpaRepository users;

    @Test
    void searchKeepsOnlyActiveNonSystemMembersOtherThanTheExcludedUser() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String owner = "owner-" + suffix;
        String active = "active-" + suffix;
        String inactive = "inactive-" + suffix;
        String system = "system-" + suffix;

        users.saveAndFlush(new UserAccount(owner, "Owner " + suffix, null, null));
        users.saveAndFlush(new UserAccount(active, "Active Member " + suffix, null, null));
        UserAccount disabled = new UserAccount(inactive, "Disabled Member " + suffix, null, null);
        disabled.setStatus(UserStatus.DISABLED);
        users.saveAndFlush(disabled);
        users.saveAndFlush(UserAccount.systemAccount(system, "System " + suffix, null, null));

        Namespace namespace = namespaces.saveAndFlush(new Namespace("hs-" + suffix, "Handover search", owner));
        members.saveAndFlush(new NamespaceMember(namespace.getId(), owner, NamespaceRole.OWNER));
        members.saveAndFlush(new NamespaceMember(namespace.getId(), active, NamespaceRole.MEMBER));
        members.saveAndFlush(new NamespaceMember(namespace.getId(), inactive, NamespaceRole.MEMBER));
        members.saveAndFlush(new NamespaceMember(namespace.getId(), system, NamespaceRole.MEMBER));

        Page<NamespaceMember> unfiltered = members.searchEligibleMembers(
                namespace.getId(), owner, PageRequest.of(0, 20));
        assertThat(unfiltered.getContent()).extracting(NamespaceMember::getUserId)
                .containsExactly(active);

        assertThat(members.searchEligibleMembersByKeyword(namespace.getId(), "member " + suffix, owner,
                PageRequest.of(0, 20)).getContent()).extracting(NamespaceMember::getUserId)
                .containsExactly(active);

        assertThat(members.searchEligibleMembersByKeyword(namespace.getId(), "Nomatch " + suffix, owner,
                PageRequest.of(0, 20)).getContent()).isEmpty();
    }
}
