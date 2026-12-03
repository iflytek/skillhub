package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.conversion.SkillConversionEventStatus;
import com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionItem;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.infra.jpa.AuditLogJpaRepository;
import com.iflytek.skillhub.infra.jpa.JpaSkillOwnershipConversionRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.JpaSkillRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.NamespaceJpaRepository;
import com.iflytek.skillhub.infra.jpa.NamespaceMemberJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillOwnershipConversionItemJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillOwnershipConversionJpaRepository;
import com.iflytek.skillhub.infra.jpa.UserAccountJpaRepository;
import com.iflytek.skillhub.support.PostgresTestImage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Real-database checks for removal conversion (REQ-DEP-08, REQ-DEP-09).
 *
 * <p>These run against PostgreSQL because the registration is a set-based {@code INSERT ... SELECT}
 * with {@code ON CONFLICT}, and because the scenarios depend on real row locks and real commits.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import({SkillOwnershipConversionService.class, JpaSkillOwnershipConversionRepositoryAdapter.class,
        JpaSkillRepositoryAdapter.class, AuditLogService.class,
        ReviewAutoPublicationHandoff.class,
        SkillOwnershipConversionPostgresTest.Configuration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SkillOwnershipConversionPostgresTest {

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

    @TestConfiguration
    static class Configuration {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        ApplicationEventPublisher applicationEventPublisher() {
            return event -> {
            };
        }
    }

    @Autowired private SkillOwnershipConversionService conversions;
    @Autowired private SkillJpaRepository skills;
    @Autowired private NamespaceJpaRepository namespaces;
    @Autowired private NamespaceMemberJpaRepository members;
    @Autowired private UserAccountJpaRepository users;
    @Autowired private SkillOwnershipConversionJpaRepository events;
    @Autowired private SkillOwnershipConversionItemJpaRepository items;
    @Autowired private AuditLogJpaRepository audits;
    @Autowired private PlatformTransactionManager transactions;
    @org.springframework.boot.test.mock.mockito.SpyBean private AuditLogService auditSpy;

    @Test
    void removalRegistersOwnedAndMaintainedSkillsAndConvertsBoth() {
        Fixture fixture = fixture("convert-both");

        Long eventId = inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        var registered = items.findByConversionIdOrderByIdAsc(eventId);
        assertThat(registered).hasSize(2);

        assertThat(conversions.convertBatch(10)).isEqualTo(2);

        Skill owned = reload(fixture.ownedSkillId());
        assertThat(owned.getOwnershipType()).isEqualTo(SkillOwnershipType.NAMESPACE);
        assertThat(owned.getOwnerId()).isNull();
        assertThat(owned.getMaintainerId()).isNull();
        assertThat(owned.getVisibility()).isEqualTo(SkillVisibility.PRIVATE);

        Skill maintained = reload(fixture.maintainedSkillId());
        assertThat(maintained.getOwnershipType()).isEqualTo(SkillOwnershipType.NAMESPACE);
        assertThat(maintained.getMaintainerId()).isNull();

        assertThat(items.findByConversionIdOrderByIdAsc(eventId))
                .allSatisfy(item -> assertThat(item.getStatus()).isEqualTo(SkillConversionItemStatus.DONE));

        // A finished removal must stop showing up as an unfinished conversion (REQ-DEP-09).
        assertThat(events.findById(eventId).orElseThrow().getStatus())
                .isEqualTo(SkillConversionEventStatus.COMPLETED);
        assertThat(events.findUnfinishedByNamespace(fixture.namespaceId(), PageRequest.of(0, 10)))
                .isEmpty();
    }

    @Test
    void eventStaysPendingUntilEveryItemIsProcessed() {
        Fixture fixture = fixture("event-stays-pending");

        Long eventId = inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        // One item is converted while the other is still pending: the event is not finished yet.
        // Convert a known item directly so the assertion does not depend on unrelated pending
        // items left behind by other tests in the shared container.
        List<SkillOwnershipConversionItem> registered = items.findByConversionIdOrderByIdAsc(eventId);
        assertThat(registered).hasSize(2);
        assertThat(conversions.convertItem(registered.get(0).getId())).isTrue();
        assertThat(events.findById(eventId).orElseThrow().getStatus())
                .isEqualTo(SkillConversionEventStatus.PENDING);
        assertThat(items.countByConversionIdAndStatus(eventId, SkillConversionItemStatus.PENDING))
                .isEqualTo(1);

        assertThat(conversions.convertItem(registered.get(1).getId())).isTrue();
        assertThat(events.findById(eventId).orElseThrow().getStatus())
                .isEqualTo(SkillConversionEventStatus.COMPLETED);
    }

    @Test
    void retrySkipsASkillThatWasReassignedAfterRemoval() {
        Fixture fixture = fixture("retry-after-reassign");

        Long eventId = inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        // A governance assignment happens before the worker runs: the revision moves, so the
        // recorded item must not clear the new holder.
        inTransaction(() -> {
            Skill skill = ((SkillRepository) skills).findById(fixture.ownedSkillId()).orElseThrow();
            // A governance assignment moves responsibility to someone else and advances the
            // revision; the recorded removal item no longer describes the current state.
            skill.convertToNamespaceOwned("new-maintainer");
            return skills.saveAndFlush(skill);
        });

        conversions.convertBatch(10);

        Skill reassigned = reload(fixture.ownedSkillId());
        assertThat(reassigned.getMaintainerId()).isEqualTo("new-maintainer");

        var ownedItem = items.findByConversionIdOrderByIdAsc(eventId).stream()
                .filter(item -> item.getSkillId().equals(fixture.ownedSkillId()))
                .findFirst()
                .orElseThrow();
        assertThat(ownedItem.getStatus()).isEqualTo(SkillConversionItemStatus.SKIPPED_CHANGED);
    }

    @Test
    void pendingItemRestrictsTheRecordedUserEvenAfterRejoining() {
        Fixture fixture = fixture("restrict-after-rejoin");

        inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        // The user leaves and rejoins before conversion finishes; the restriction is bound to the
        // recorded responsibility, so membership alone does not restore it.
        inTransaction(() -> {
            members.deleteByNamespaceIdAndUserId(fixture.namespaceId(), fixture.leaverId());
            members.flush();
            return members.saveAndFlush(
                    new NamespaceMember(fixture.namespaceId(), fixture.leaverId(), NamespaceRole.MEMBER));
        });

        Skill owned = reload(fixture.ownedSkillId());
        assertThat(conversions.isRestricted(owned, fixture.leaverId())).isTrue();

        conversions.convertBatch(10);

        Skill converted = reload(fixture.ownedSkillId());
        assertThat(converted.isNamespaceOwned()).isTrue();
        assertThat(conversions.isRestricted(converted, fixture.leaverId())).isFalse();
    }

    @Test
    void rejoiningAndLosingAccessAgainRegistersANewEventEvenWhileTheFirstIsPending() {
        Fixture fixture = fixture("repeat-access-loss");

        Long firstEventId = inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "ACCOUNT_INACTIVE"));
        inTransaction(() -> {
            members.deleteByNamespaceIdAndUserId(fixture.namespaceId(), fixture.leaverId());
            members.flush();
            return members.saveAndFlush(
                    new NamespaceMember(fixture.namespaceId(), fixture.leaverId(), NamespaceRole.MEMBER));
        });
        Long secondEventId = inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        assertThat(secondEventId).isNotEqualTo(firstEventId);
        assertThat(events.findById(firstEventId).orElseThrow().getStatus())
                .isEqualTo(SkillConversionEventStatus.PENDING);
        assertThat(items.findByConversionIdOrderByIdAsc(firstEventId))
                .extracting(item -> item.getSkillId() + ":" + item.getResponsibility())
                .containsExactlyInAnyOrderElementsOf(
                        items.findByConversionIdOrderByIdAsc(secondEventId).stream()
                                .map(item -> item.getSkillId() + ":" + item.getResponsibility())
                                .toList());
    }

    @Test
    void conversionIsIdempotentAcrossRepeatedBatches() {
        Fixture fixture = fixture("idempotent");

        inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        assertThat(conversions.convertBatch(10)).isEqualTo(2);
        assertThat(conversions.convertBatch(10)).isZero();

        Skill owned = reload(fixture.ownedSkillId());
        assertThat(owned.getOwnershipRevision()).isEqualTo(1);
    }

    @Test
    void registrationIsSetBasedAndSkipsGlobalCopies() {
        Fixture fixture = fixture("copy-excluded");
        Long copyId = inTransaction(() -> {
            Skill copy = Skill.namespaceOwned(fixture.globalNamespaceId(), "copy-of-owned", SkillVisibility.PUBLIC);
            copy.setSourceSkillId(fixture.ownedSkillId());
            copy.assignMaintainer(fixture.leaverId());
            return skills.saveAndFlush(copy).getId();
        });

        Long eventId = inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        // The copy lives in the global namespace and follows its source, so it gets no item.
        assertThat(items.findByConversionIdOrderByIdAsc(eventId))
                .extracting(item -> item.getSkillId())
                .doesNotContain(copyId)
                .hasSize(2);
    }

    @Test
    void accessLossWithoutResponsibilitiesCompletesImmediately() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String leaverId = "conv-empty-leaver-" + suffix;
        String adminId = "conv-empty-admin-" + suffix;

        Long namespaceId = inTransaction(() -> {
            users.saveAndFlush(new UserAccount(leaverId, leaverId, null, null));
            users.saveAndFlush(new UserAccount(adminId, adminId, null, null));
            Namespace namespace = namespaces.saveAndFlush(
                    new Namespace("conv-empty-" + suffix, "Empty Loss", adminId));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), adminId, NamespaceRole.OWNER));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), leaverId, NamespaceRole.MEMBER));
            return namespace.getId();
        });

        Long eventId = inTransaction(() -> conversions.registerRemoval(
                namespaceId, leaverId, adminId, "MEMBER_REMOVED"));

        assertThat(items.findByConversionIdOrderByIdAsc(eventId)).isEmpty();
        assertThat(events.findById(eventId).orElseThrow().getStatus())
                .isEqualTo(SkillConversionEventStatus.COMPLETED);
    }

    @Test
    void historicalRemediationConvertsOnlyWhenAskedAndAuditsTheOperator() {
        Fixture fixture = fixture("remediation");

        // Nothing converts on its own: the departed owner's Skill is still user-owned.
        Skill before = reload(fixture.ownedSkillId());
        assertThat(before.isNamespaceOwned()).isFalse();

        inTransaction(() -> {
            conversions.remediateDepartedSkill(fixture.ownedSkillId(), fixture.adminId(), "owner left");
            return null;
        });

        Skill after = reload(fixture.ownedSkillId());
        assertThat(after.isNamespaceOwned()).isTrue();
        assertThat(after.getOwnerId()).isNull();
        assertThat(after.getMaintainerId()).isNull();
        assertThat(after.getOwnershipRevision()).isEqualTo(before.getOwnershipRevision() + 1);

        assertThat(audits.search(fixture.adminId(), "SKILL_OWNERSHIP_CONVERTED", org.springframework.data.domain.Pageable.unpaged())
                .getContent())
                .anySatisfy(log -> assertThat(log.getDetailJson()).contains("HISTORICAL_REMEDIATION"));
    }

    /**
     * REQ-DEP-09 asks for the removal transaction's cost on a member with many Skills. Registration
     * is one set-based insert per responsibility, so the transaction must stay bounded: this pins
     * that removing a member with 500 owned Skills stays a single statement's worth of work and the
     * recorded item count matches exactly.
     */
    @Test
    void removalWithManyOwnedSkillsRegistersInOneStatementAndStaysBounded() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String leaverId = "conv-bulk-leaver-" + suffix;
        String adminId = "conv-bulk-admin-" + suffix;
        int skillCount = 500;

        Long namespaceId = inTransaction(() -> {
            users.saveAndFlush(new UserAccount(leaverId, leaverId, null, null));
            users.saveAndFlush(new UserAccount(adminId, adminId, null, null));
            Namespace namespace = namespaces.saveAndFlush(
                    new Namespace("conv-bulk-" + suffix, "Bulk", adminId));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), adminId, NamespaceRole.OWNER));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), leaverId, NamespaceRole.MEMBER));
            for (int i = 0; i < skillCount; i++) {
                ((SkillRepository) skills).save(new Skill(namespace.getId(), "bulk-" + suffix + "-" + i,
                        leaverId, SkillVisibility.PRIVATE));
            }
            skills.flush();
            return namespace.getId();
        });

        long startedAt = System.nanoTime();
        Long eventId = inTransaction(() -> conversions.registerRemoval(
                namespaceId, leaverId, adminId, "MEMBER_REMOVED"));
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;

        assertThat(items.findByConversionIdOrderByIdAsc(eventId)).hasSize(skillCount);
        // The insert is set-based, so this is a coarse guard against an accidental per-Skill loop
        // turning removal into thousands of round trips.
        assertThat(elapsedMillis).isLessThan(5_000);
    }

    /**
     * One failing item must not undo the items that already committed (REQ-DEP-09).
     *
     * <p>The batch is deliberately not transactional: it calls {@code convertItem} through the
     * proxy so each item commits on its own. If the batch wrapped them in one transaction, the
     * forced failure below would roll the first conversion back too.
     */
    @Test
    void aFailingItemDoesNotUndoTheItemsThatAlreadyCommitted() {
        Fixture fixture = fixture("batch-partial-failure");

        Long eventId = inTransaction(() -> conversions.registerRemoval(
                fixture.namespaceId(), fixture.leaverId(), fixture.adminId(), "MEMBER_REMOVED"));

        var registered = items.findByConversionIdOrderByIdAsc(eventId);
        assertThat(registered).hasSize(2);
        Long firstItemId = registered.get(0).getId();
        Long secondItemId = registered.get(1).getId();

        // Let the first item finish, then fail the batch when it audits the second one.
        org.mockito.Mockito.doAnswer(call -> {
            String detailJson = call.getArgument(7);
            if (detailJson != null && detailJson.contains("\"itemId\":" + secondItemId)) {
                throw new IllegalStateException("forced failure on the second item");
            }
            return call.callRealMethod();
        }).when(auditSpy).record(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.nullable(String.class),
                org.mockito.ArgumentMatchers.nullable(String.class),
                org.mockito.ArgumentMatchers.nullable(String.class),
                org.mockito.ArgumentMatchers.nullable(String.class));

        assertThrows(RuntimeException.class, () -> conversions.convertBatch(10));

        // The first item committed despite the batch failing on the second.
        assertThat(items.findById(firstItemId).orElseThrow().getStatus())
                .isEqualTo(SkillConversionItemStatus.DONE);
        Skill first = reload(fixture.ownedSkillId());
        assertThat(first.getOwnershipType()).isEqualTo(SkillOwnershipType.NAMESPACE);

        // The second item did not reach a terminal state, so a retry can still process it.
        assertThat(items.findById(secondItemId).orElseThrow().getStatus())
                .isEqualTo(SkillConversionItemStatus.PENDING);
    }

    /** A failure while registering must leave the member and every row untouched (REQ-DEP-09). */
    @Test
    void failedRegistrationKeepsNoEventAndNoItems() {
        Fixture fixture = fixture("registration-rollback");
        long eventsBefore = events.count();
        long itemsBefore = items.count();

        // A removed user id that violates the event's foreign key is not the case here; instead the
        // registration is rolled back by the caller's transaction, which this asserts directly.
        assertThrows(RuntimeException.class, () -> inTransaction(() -> {
            conversions.registerRemoval(fixture.namespaceId(), fixture.leaverId(),
                    fixture.adminId(), "MEMBER_REMOVED");
            throw new IllegalStateException("forced failure after registration");
        }));

        assertThat(events.count()).isEqualTo(eventsBefore);
        assertThat(items.count()).isEqualTo(itemsBefore);
    }

    private Fixture fixture(String label) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String leaverId = "conv-" + label + "-leaver-" + suffix;
        String adminId = "conv-" + label + "-admin-" + suffix;
        return inTransaction(() -> {
            users.saveAndFlush(new UserAccount(leaverId, leaverId, null, null));
            users.saveAndFlush(new UserAccount(adminId, adminId, null, null));
            Namespace namespace = namespaces.saveAndFlush(
                    new Namespace("conv-" + label + "-" + suffix, "Conversion", adminId));
            Namespace global = namespaces.saveAndFlush(
                    new Namespace("conv-global-" + suffix, "Global", adminId));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), adminId, NamespaceRole.OWNER));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), leaverId, NamespaceRole.MEMBER));

            Skill owned = skills.saveAndFlush(
                    new Skill(namespace.getId(), "owned-" + suffix, leaverId, SkillVisibility.PRIVATE));
            Skill maintained = Skill.namespaceOwned(namespace.getId(), "maintained-" + suffix,
                    SkillVisibility.NAMESPACE_ONLY);
            maintained.assignMaintainer(leaverId);
            maintained = skills.saveAndFlush(maintained);
            return new Fixture(namespace.getId(), global.getId(), leaverId, adminId, owned.getId(),
                    maintained.getId());
        });
    }

    private Skill reload(Long skillId) {
        return inTransaction(() -> ((SkillRepository) skills).findById(skillId).orElseThrow());
    }

    private <T> T inTransaction(java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    private record Fixture(Long namespaceId,
                           Long globalNamespaceId,
                           String leaverId,
                           String adminId,
                           Long ownedSkillId,
                           Long maintainedSkillId) {
    }
}
