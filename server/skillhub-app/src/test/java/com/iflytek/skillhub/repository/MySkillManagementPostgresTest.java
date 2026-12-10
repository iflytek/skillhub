package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.support.PostgresTestImage;
import com.iflytek.skillhub.support.NamespaceAccessTestSupport;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.iflytek.skillhub.domain.namespace.*;
import com.iflytek.skillhub.domain.review.*;
import com.iflytek.skillhub.domain.skill.*;
import com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.infra.jpa.NamespaceMemberJpaRepository;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
class MySkillManagementPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }
    @Autowired EntityManager entities;
    @Autowired NamespaceMemberJpaRepository members;
    JpaMySkillQueryRepository query;
    NamespaceAccessService access;
    Namespace team;
    Namespace global;
    @BeforeEach void setup() {
        query = new JpaMySkillQueryRepository(mock(NamespaceRepository.class), mock(PromotionRequestRepository.class),
                mock(SkillLifecycleProjectionService.class), null, skill -> true);
        access = NamespaceAccessTestSupport.manual(members);
        ReflectionTestUtils.setField(query, "entityManager", entities);
        entities.persist(new UserAccount("owner", "Owner", "owner@example.test", null));
        entities.persist(new UserAccount("other", "Other", "other@example.test", null));
        team = new Namespace("management-team", "Team", "owner");
        entities.persist(team);
        global = new Namespace("management-global", "Global", "owner");
        global.setType(NamespaceType.GLOBAL);
        entities.persist(global);
    }
    Skill skill(Namespace namespace, String slug) {
        Skill skill = new Skill(namespace.getId(), slug, "owner", SkillVisibility.PRIVATE);
        skill.setDisplayName(slug);
        entities.persist(skill);
        return skill;
    }
    java.util.Set<Long> roles(String userId) {
        return access.rolesForUser(userId).keySet();
    }
    org.springframework.data.domain.Page<Skill> pending(
            String userId, String keyword, Long namespaceId, org.springframework.data.domain.PageRequest page) {
        return query.findPendingSkills(userId, keyword, namespaceId, roles(userId), page);
    }
    org.springframework.data.domain.Page<Skill> readable(
            String userId, org.springframework.data.domain.PageRequest page) {
        return query.findOwnedReadableSkills(userId, roles(userId), page);
    }
    java.util.Map<Long, com.iflytek.skillhub.dto.SkillSummaryResponse.ManagementState> states(
            List<Skill> skills, String userId) {
        return query.getManagementStates(skills, userId, roles(userId));
    }
    @Test
    void personalUploadListRequiresMembershipAndCountsOnlyTheAuthorsSkillsInThisNamespace() {
        entities.persist(new com.iflytek.skillhub.domain.namespace.NamespaceMember(team.getId(), "owner", NamespaceRole.MEMBER));
        Skill owned = skill(team, "owned");
        Skill foreign = skill(team, "foreign");
        ReflectionTestUtils.setField(foreign, "ownerId", "other");
        skill(global, "other-space");
        entities.flush();
        var page = org.springframework.data.domain.PageRequest.of(0, 1);
        var ownedPage = query.findOwnedNamespaceSkills(
                "owner", team.getSlug(), roles("owner"), "", page);
        assertThat(ownedPage.getTotalElements()).isOne();
        assertThat(ownedPage.getContent()).containsExactly(owned);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> query.findOwnedNamespaceSkills(
                        "other", team.getSlug(), roles("other"), "", page))
                .isInstanceOf(com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException.class);
    }

    /**
     * A member who rejoins keeps no rights over the Skills a removal recorded, while the restriction
     * is pending (REQ-DEP-09). The list must agree with the resolver, which it now does in SQL.
     */
    @Test void rejoinedOwnerDoesNotListARecordedSkillWhileTheConversionIsPending() {
        entities.persist(new com.iflytek.skillhub.domain.namespace.NamespaceMember(team.getId(), "owner", NamespaceRole.MEMBER));
        Skill restricted = skill(team, "restricted");
        Skill plain = skill(team, "plain");
        entities.flush();

        var event = new com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversion(
                team.getId(), "owner", "owner", "MEMBER_REMOVED");
        entities.persist(event);
        entities.flush();
        var item = new com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionItem(
                event.getId(), restricted.getId(), team.getId(),
                com.iflytek.skillhub.domain.skill.conversion.SkillConversionResponsibility.OWNER,
                restricted.getOwnershipRevision());
        entities.persist(item);
        entities.flush();

        var pageable = org.springframework.data.domain.PageRequest.of(0, 10);
        var listed = readable("owner", pageable);
        assertThat(listed.getContent()).containsExactly(plain);

        // Once the item is no longer pending, the restriction ends and the Skill lists again.
        item.markSkippedChanged(java.time.Instant.now());
        entities.flush();
        assertThat(readable("owner", pageable).getContent())
                .containsExactlyInAnyOrder(restricted, plain);
    }

    @Test void pendingProjectionIsPageBoundedSingleQueryAndClearsForAllFinishedStatuses() {
        Skill first = skill(team, "first");
        Skill second = skill(team, "second");
        Skill outside = skill(team, "outside-page");
        ReviewTask task = ReviewTask.forVisibility(first, SkillVisibility.PUBLIC, "owner");
        entities.persist(task);
        entities.persist(ReviewTask.forVisibility(outside, SkillVisibility.PUBLIC, "owner"));
        entities.flush();
        var statistics = entities.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        var accessible = roles("owner");
        long before = statistics.getPrepareStatementCount();
        var states = query.getManagementStates(List.of(first, second), "owner", accessible);
        assertThat(statistics.getPrepareStatementCount() - before).isEqualTo(1);
        assertThat(states.keySet()).containsExactlyInAnyOrder(first.getId(), second.getId());
        assertThat(states.get(first.getId()).requestedVisibility()).isEqualTo("PUBLIC");
        assertThat(states.get(first.getId()).reviewTaskId()).isEqualTo(task.getId());
        assertThat(states.get(second.getId()).requestedVisibility()).isNull();
        assertThat(states(List.of(first), "other")).isEmpty();
        for (ReviewTaskStatus status : List.of(ReviewTaskStatus.APPROVED, ReviewTaskStatus.REJECTED)) {
            task.setStatus(status);
            entities.flush();
            assertThat(states(List.of(first), "owner")
                    .get(first.getId()).requestedVisibility()).isNull();
        }
        entities.remove(task);
        entities.flush();
        assertThat(states(List.of(first), "owner")
                .get(first.getId()).reviewTaskId()).isNull();
    }
    @Test void actualSourceIdentityDrivesLinksAndNeverSameSlugOrForeignOwner() {
        Skill source = skill(team, "original");
        Skill unrelated = skill(team, "same-name");
        Skill copy = skill(global, "same-name");
        copy.setVisibility(SkillVisibility.PUBLIC);
        copy.setSourceSkillId(source.getId());
        entities.flush();
        var states = states(List.of(source, copy, unrelated), "owner");
        assertThat(states.get(source.getId()).promotionRole()).isEqualTo("TEAM_SOURCE");
        assertThat(states.get(source.getId()).relatedNamespace()).isEqualTo(global.getSlug());
        assertThat(states.get(copy.getId()).promotionRole()).isEqualTo("GLOBAL_COPY");
        assertThat(states.get(copy.getId()).relatedSlug()).isEqualTo(source.getSlug());
        assertThat(states.get(unrelated.getId()).promotionRole()).isNull();
        ReflectionTestUtils.setField(source, "ownerId", "other");
        entities.flush();
        var hidden = states(List.of(copy), "owner").get(copy.getId());
        assertThat(hidden.promotionRole()).isEqualTo("GLOBAL_COPY");
        assertThat(hidden.relatedNamespace()).isNull();
        assertThat(hidden.relatedSlug()).isNull();
    }
    @Test void pendingFilterPagesAndCountsScopeAndContentOnceAndRespectsOwnership() {
        entities.persist(new NamespaceMember(team.getId(), "owner", NamespaceRole.OWNER));
        Skill scope = skill(team, "scope-only");
        Skill content = skill(team, "content-only");
        Skill both = skill(team, "both-pending");
        Skill foreign = skill(team, "foreign-pending");
        ReflectionTestUtils.setField(foreign, "ownerId", "other");
        Skill settled = skill(team, "settled");
        Namespace elsewhere = new Namespace("elsewhere", "Elsewhere", "owner");
        entities.persist(elsewhere);
        entities.persist(new NamespaceMember(elsewhere.getId(), "owner", NamespaceRole.OWNER));
        Skill outside = skill(elsewhere, "outside-namespace");
        for (Skill skill : List.of(scope, content, both, foreign, settled, outside)) {
            ReflectionTestUtils.setField(skill, "updatedAt", java.time.Instant.parse("2026-10-15T00:00:00Z"));
        }
        var scopeTask = ReviewTask.forVisibility(scope, SkillVisibility.PUBLIC, "owner");
        var bothTask = ReviewTask.forVisibility(both, SkillVisibility.PUBLIC, "owner");
        entities.persist(scopeTask);
        entities.persist(bothTask);
        entities.persist(ReviewTask.forVisibility(foreign, SkillVisibility.PUBLIC, "other"));
        entities.persist(ReviewTask.forVisibility(outside, SkillVisibility.PUBLIC, "owner"));
        var contentWork = new SkillVersion(content.getId(), "1.0.0", "owner");
        contentWork.setStatus(SkillVersionStatus.PENDING_REVIEW);
        entities.persist(contentWork);
        var bothWork = new SkillVersion(both.getId(), "1.0.0", "owner");
        bothWork.setStatus(SkillVersionStatus.PENDING_REVIEW);
        entities.persist(bothWork);
        entities.flush();
        var first = pending("owner", null, team.getId(), org.springframework.data.domain.PageRequest.of(0, 2));
        var second = pending("owner", null, team.getId(), org.springframework.data.domain.PageRequest.of(1, 2));
        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(second.getTotalElements()).isEqualTo(3);
        assertThat(first.getContent()).extracting(Skill::getId).containsExactly(both.getId(), content.getId());
        assertThat(second.getContent()).extracting(Skill::getId).containsExactly(scope.getId());
        assertThat(pending("owner", "content", team.getId(), org.springframework.data.domain.PageRequest.of(0, 1)).getTotalElements()).isEqualTo(1);
        assertThat(pending("owner", null, -1L, org.springframework.data.domain.PageRequest.of(0, 2)).getTotalElements()).isZero();
        assertThat(pending("owner", null, null, org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements()).isEqualTo(4);
        for (ReviewTaskStatus status : List.of(ReviewTaskStatus.APPROVED, ReviewTaskStatus.REJECTED)) {
            scopeTask.setStatus(status);
            bothTask.setStatus(status);
            entities.flush();
            var remaining = pending("owner", null, team.getId(), org.springframework.data.domain.PageRequest.of(0, 10));
            assertThat(remaining.getTotalElements()).isEqualTo(2);
            assertThat(remaining.getContent()).extracting(Skill::getId).containsExactly(both.getId(), content.getId());
        }
        entities.remove(scopeTask);
        entities.remove(bothTask);
        entities.flush();
        assertThat(pending("owner", null, team.getId(), org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements()).isEqualTo(2);
    }
    @Test void ownerWhoLeftATeamListsOnlyItsPublicPublishedSkillsAndNoPendingWork() {
        Namespace left = new Namespace("management-left", "Left", "other");
        entities.persist(left);
        Skill privateSkill = published(skill(left, "left-private"));
        Skill publicSkill = published(skill(left, "left-public"));
        publicSkill.setVisibility(SkillVisibility.PUBLIC);
        Skill publicWithoutRelease = skill(left, "left-public-unreleased");
        publicWithoutRelease.setVisibility(SkillVisibility.PUBLIC);
        SkillVersion pending = new SkillVersion(publicSkill.getId(), "2.0.0", "owner");
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);
        entities.persist(pending);
        entities.persist(ReviewTask.forVisibility(privateSkill, SkillVisibility.PUBLIC, "owner"));
        entities.persist(new NamespaceMember(team.getId(), "owner", NamespaceRole.OWNER));
        Skill stillMember = skill(team, "member-private");
        Skill globalSkill = skill(global, "global-private");
        entities.flush();
        var page = org.springframework.data.domain.PageRequest.of(0, 20);

        assertThat(readable("owner", page).getContent()).extracting(Skill::getId)
                .containsExactlyInAnyOrder(publicSkill.getId(), stillMember.getId(), globalSkill.getId());
        assertThat(readable("owner", page).getTotalElements()).isEqualTo(3);
        assertThat(pending("owner", null, left.getId(), page).getTotalElements()).isZero();

        entities.persist(new NamespaceMember(left.getId(), "owner", NamespaceRole.MEMBER));
        entities.flush();
        assertThat(readable("owner", page).getContent()).extracting(Skill::getId)
                .containsExactlyInAnyOrder(privateSkill.getId(), publicSkill.getId(), publicWithoutRelease.getId(),
                        stillMember.getId(), globalSkill.getId());
        assertThat(pending("owner", null, left.getId(), page).getTotalElements()).isEqualTo(2);
    }
    @Test void sourceGrantKeepsOwnerWorkReadableWithoutAManualMembership() {
        Skill published = published(skill(team, "source-granted"));
        Skill pending = skill(team, "source-pending");
        entities.persist(ReviewTask.forVisibility(pending, SkillVisibility.PUBLIC, "owner"));
        entities.flush();
        NamespaceAccessGrantRepository sourceGrant = new NamespaceAccessGrantRepository() {
            @Override
            public Optional<NamespaceRole> findActiveRoleGrant(Long namespaceId, String userId) {
                return namespaceId.equals(team.getId()) && userId.equals("owner")
                        ? Optional.of(NamespaceRole.MEMBER)
                        : Optional.empty();
            }

            @Override
            public Map<Long, NamespaceRole> findActiveRoleGrantsForUser(String userId) {
                return userId.equals("owner") ? Map.of(team.getId(), NamespaceRole.MEMBER) : Map.of();
            }

            @Override
            public Map<String, NamespaceRole> findActiveRoleGrantsForUsers(
                    Long namespaceId, Collection<String> userIds) {
                return Map.of();
            }

            @Override
            public Map<String, NamespaceRole> findActiveRoleGrantsForNamespace(Long namespaceId) {
                return Map.of();
            }

            @Override
            public org.springframework.data.domain.Page<com.iflytek.skillhub.domain.namespace.EffectiveNamespaceMember>
                    searchMembers(Long namespaceId, String excludedUserId, String keyword,
                                  org.springframework.data.domain.Pageable pageable) {
                return org.springframework.data.domain.Page.empty(pageable);
            }

            @Override
            public boolean hasConfiguredMappingForNamespace(Long namespaceId) {
                return true;
            }
        };
        var effective = NamespaceAccessTestSupport.of(members, sourceGrant);
        var accessible = effective.rolesForUser("owner").keySet();
        var page = org.springframework.data.domain.PageRequest.of(0, 20);

        assertThat(query.findOwnedNamespaceSkills(
                "owner", team.getSlug(), accessible, "", page).getContent())
                .extracting(Skill::getId)
                .containsExactlyInAnyOrder(published.getId(), pending.getId());
        assertThat(query.findOwnedReadableSkills("owner", accessible, page).getContent())
                .extracting(Skill::getId)
                .contains(published.getId());
        assertThat(query.findPendingSkills("owner", null, team.getId(), accessible, page).getContent())
                .extracting(Skill::getId)
                .containsExactly(pending.getId());
        assertThat(query.getManagementStates(List.of(published), "owner", accessible))
                .containsKey(published.getId());
    }
    Skill published(Skill skill) {
        SkillVersion version = new SkillVersion(skill.getId(), "1.0.0", "owner");
        version.setStatus(SkillVersionStatus.PUBLISHED);
        ReflectionTestUtils.setField(version, "createdAt", java.time.Instant.parse("2026-10-01T00:00:00Z"));
        entities.persist(version);
        skill.setLatestVersionId(version.getId());
        return skill;
    }
    @Test void pendingContentFilterPreservesOwnerPreviewRecencyRules() {
        entities.persist(new NamespaceMember(team.getId(), "owner", NamespaceRole.OWNER));
        Skill skill = skill(team, "version-recency");
        SkillVersion oldPending = new SkillVersion(skill.getId(), "1.0.0", "owner");
        oldPending.setStatus(SkillVersionStatus.PENDING_REVIEW);
        ReflectionTestUtils.setField(oldPending, "createdAt", java.time.Instant.parse("2026-10-01T00:00:00Z"));
        entities.persist(oldPending);
        SkillVersion published = new SkillVersion(skill.getId(), "2.0.0", "owner");
        published.setStatus(SkillVersionStatus.PUBLISHED);
        ReflectionTestUtils.setField(published, "createdAt", java.time.Instant.parse("2026-10-02T00:00:00Z"));
        entities.persist(published);
        skill.setLatestVersionId(published.getId());
        entities.flush();
        assertThat(pending("owner", null, null, org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements()).isZero();
        SkillVersion pending = new SkillVersion(skill.getId(), "3.0.0", "owner");
        pending.setStatus(SkillVersionStatus.PENDING_REVIEW);
        ReflectionTestUtils.setField(pending, "createdAt", java.time.Instant.parse("2026-10-03T00:00:00Z"));
        entities.persist(pending);
        entities.flush();
        assertThat(pending("owner", null, null, org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
        SkillVersion newerWork = new SkillVersion(skill.getId(), "4.0.0", "owner");
        newerWork.setStatus(SkillVersionStatus.UPLOADED);
        ReflectionTestUtils.setField(newerWork, "createdAt", java.time.Instant.parse("2026-10-04T00:00:00Z"));
        entities.persist(newerWork);
        entities.flush();
        assertThat(pending("owner", null, null, org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements()).isZero();
    }
    @Test void normalSummarySerializationDoesNotExposeOwnerManagementState() throws Exception {
        var summary = new com.iflytek.skillhub.dto.SkillSummaryResponse(1L, "foo", "Foo", null,
                "PUBLIC", "ACTIVE", 0L, 0, null, 0, "global", null, false,
                null, null, null, null, null);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(mapper.readTree(mapper.writeValueAsString(summary)).has("managementState")).isFalse();
        var managed = summary.withManagementState(new com.iflytek.skillhub.dto.SkillSummaryResponse.ManagementState(
                "PUBLIC", 42L, null, null, null));
        assertThat(mapper.readTree(mapper.writeValueAsString(managed)).path("managementState")
                .path("requestedVisibility").asText()).isEqualTo("PUBLIC");
    }
    @Test void privateGlobalCopyKeepsSourceRelationshipAndNamespaceOnlyCopyRequiresMembership() {
        Skill source = skill(team, "source-to-global");
        Skill copy = skill(global, "global-copy");
        copy.setVisibility(SkillVisibility.PRIVATE);
        copy.setSourceSkillId(source.getId());
        entities.flush();
        var privateState = states(List.of(source), "owner").get(source.getId());
        assertThat(privateState.promotionRole()).isEqualTo("TEAM_SOURCE");
        assertThat(privateState.relatedNamespace()).isEqualTo(global.getSlug());
        assertThat(privateState.relatedSlug()).isEqualTo(copy.getSlug());
        copy.setVisibility(SkillVisibility.NAMESPACE_ONLY);
        entities.flush();
        var restricted = states(List.of(source), "owner").get(source.getId());
        assertThat(restricted.promotionRole()).isEqualTo("TEAM_SOURCE");
        assertThat(restricted.relatedNamespace()).isNull();
        assertThat(restricted.relatedSlug()).isNull();
        entities.persist(new NamespaceMember(global.getId(), "owner", NamespaceRole.MEMBER));
        entities.flush();
        var memberState = states(List.of(source), "owner").get(source.getId());
        assertThat(memberState.promotionRole()).isEqualTo("TEAM_SOURCE");
        assertThat(memberState.relatedSlug()).isEqualTo(copy.getSlug());
        copy.setHidden(true);
        entities.flush();
        assertThat(states(List.of(source), "owner").get(source.getId()).relatedSlug()).isNull();
    }
    @Test void namespaceOnlySourceRequiresMembershipAndArchivedSourceNeverLeaksCoordinates() {
        Skill source = skill(team, "scoped-source");
        Skill copy = skill(global, "scoped-copy");
        copy.setVisibility(SkillVisibility.PUBLIC);
        copy.setSourceSkillId(source.getId());
        source.setVisibility(SkillVisibility.NAMESPACE_ONLY);
        entities.flush();
        assertThat(states(List.of(copy), "owner").get(copy.getId()).relatedSlug()).isNull();
        entities.persist(new NamespaceMember(team.getId(), "owner", NamespaceRole.MEMBER));
        entities.flush();
        assertThat(states(List.of(copy), "owner").get(copy.getId()).relatedSlug()).isEqualTo(source.getSlug());
        team.setStatus(NamespaceStatus.ARCHIVED);
        entities.flush();
        assertThat(states(List.of(copy), "owner").get(copy.getId()).relatedNamespace()).isNull();
    }
}
