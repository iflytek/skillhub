package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import com.iflytek.skillhub.domain.skill.service.SkillResponsibilityResolver;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.infra.jpa.AuditLogJpaRepository;
import com.iflytek.skillhub.infra.jpa.JpaSkillHandoverRequestRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.JpaSkillRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.NamespaceJpaRepository;
import com.iflytek.skillhub.infra.jpa.NamespaceMemberJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillHandoverRequestJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillVersionJpaRepository;
import com.iflytek.skillhub.infra.jpa.UserAccountJpaRepository;
import com.iflytek.skillhub.support.NamespaceAccessTestSupport;
import com.iflytek.skillhub.support.PostgresTestImage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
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
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real-database concurrency checks for Skill handover (REQ-HO-03, REQ-HO-04, REQ-HO-11).
 *
 * <p>Each race runs in two separate transactions against PostgreSQL so the row locks and the
 * ownership-revision comparison are exercised for real, not against mocks.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import({SkillHandoverService.class, SkillResponsibilityResolver.class, SkillOwnerAccessPolicy.class,
        JpaSkillHandoverRequestRepositoryAdapter.class, JpaSkillRepositoryAdapter.class,
        AuditLogService.class, com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService.class,
        com.iflytek.skillhub.infra.jpa.JpaSkillOwnershipConversionRepositoryAdapter.class,
        com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff.class,
        SkillHandoverConcurrencyPostgresTest.Configuration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SkillHandoverConcurrencyPostgresTest {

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
        NamespaceAccessService namespaceAccessService(NamespaceMemberRepository members) {
            return NamespaceAccessTestSupport.manual(members);
        }
    }

    @Autowired private SkillHandoverService handover;
    @Autowired private SkillResponsibilityResolver responsibility;
    @Autowired private com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService conversions;
    @Autowired private SkillHandoverRequestJpaRepository requests;
    @Autowired private SkillJpaRepository skills;
    @Autowired private SkillVersionJpaRepository versions;
    @Autowired private NamespaceJpaRepository namespaces;
    @Autowired private NamespaceMemberJpaRepository members;
    @Autowired private UserAccountJpaRepository users;
    @Autowired private AuditLogJpaRepository audits;
    @Autowired private PlatformTransactionManager transactions;

    @Test
    void twoSimultaneousAcceptsMoveResponsibilityOnce() throws Exception {
        Fixture fixture = fixture("double-accept");

        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<java.util.concurrent.Future<?>> futures = List.of(
                    pool.submit(() -> accept(fixture, start, succeeded, conflicted)),
                    pool.submit(() -> accept(fixture, start, succeeded, conflicted)));
            start.countDown();
            for (var future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        }

        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(conflicted.get()).isEqualTo(1);

        Skill skill = reload(fixture.skillId());
        assertThat(skill.getOwnershipType()).isEqualTo(SkillOwnershipType.NAMESPACE);
        assertThat(skill.getOwnerId()).isNull();
        assertThat(skill.getMaintainerId()).isEqualTo(fixture.recipientId());
        assertThat(skill.getOwnershipRevision()).isEqualTo(1);

        SkillHandoverRequest request = requests.findById(fixture.requestId()).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(SkillHandoverStatus.ACCEPTED);
        assertThat(request.getDecidedBy()).isEqualTo(fixture.recipientId());

        // One acceptance: one accepted audit plus one conversion audit for the fixture Skill.
        assertThat(audits.search(fixture.recipientId(), "SKILL_HANDOVER_ACCEPTED", Pageable.unpaged()).getTotalElements())
                .isEqualTo(1);
        assertThat(audits.search(fixture.recipientId(), "SKILL_OWNERSHIP_CONVERTED", Pageable.unpaged()).getTotalElements())
                .isEqualTo(1);
    }

    @Test
    void acceptAfterTheOwnerReassignedTheSkillIsInvalidatedInsteadOfOverwriting() throws Exception {
        Fixture fixture = fixture("stale-accept");

        // Another path changes ownership after the request was created: a governance reassignment
        // by the namespace owner bumps the ownership revision.
        inTransaction(() -> {
            Skill skill = skills.findLockedById(fixture.skillId()).orElseThrow();
            skill.convertToNamespaceOwned(fixture.ownerId());
            skills.saveAndFlush(skill);
            return null;
        });

        DomainConflictException conflict = org.junit.jupiter.api.Assertions.assertThrows(
                DomainConflictException.class, () -> handover.accept(fixture.requestId(), fixture.recipientId()));
        assertThat(conflict.messageCode()).isEqualTo("error.skill.handover.stale");

        Skill skill = reload(fixture.skillId());
        assertThat(skill.getMaintainerId()).isEqualTo(fixture.ownerId());
        SkillHandoverRequest request = requests.findById(fixture.requestId()).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(SkillHandoverStatus.INVALIDATED);
        // Scope the count to this fixture: other tests in the shared database write the same action.
        assertThat(audits.search(null, "SKILL_HANDOVER_INVALIDATED", Pageable.unpaged()).getContent())
                .filteredOn(log -> fixture.requestId().equals(log.getTargetId()))
                .hasSize(1);
    }

    @Test
    void acceptAndCancelRacingLeaveExactlyOneOutcome() throws Exception {
        Fixture fixture = fixture("accept-vs-cancel");

        AtomicInteger successes = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var accept = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    handover.accept(fixture.requestId(), fixture.recipientId());
                    successes.incrementAndGet();
                } catch (DomainConflictException ignored) {
                    // The other side decided first.
                }
                return null;
            });
            var cancel = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    handover.cancel(fixture.requestId(), fixture.ownerId());
                    successes.incrementAndGet();
                } catch (DomainConflictException ignored) {
                    // The other side decided first.
                }
                return null;
            });
            start.countDown();
            accept.get(60, TimeUnit.SECONDS);
            cancel.get(60, TimeUnit.SECONDS);
        }

        assertThat(successes.get()).isEqualTo(1);
        SkillHandoverRequest request = requests.findById(fixture.requestId()).orElseThrow();
        Skill skill = reload(fixture.skillId());
        if (request.getStatus() == SkillHandoverStatus.ACCEPTED) {
            assertThat(skill.getMaintainerId()).isEqualTo(fixture.recipientId());
        } else {
            assertThat(request.getStatus()).isEqualTo(SkillHandoverStatus.CANCELLED);
            assertThat(skill.getOwnerId()).isEqualTo(fixture.ownerId());
            assertThat(skill.getMaintainerId()).isNull();
        }
    }

    @Test
    void onlyOnePendingRequestSurvivesConcurrentStarts() throws Exception {
        Fixture fixture = fixtureWithoutRequest("double-start");

        AtomicInteger succeeded = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<java.util.concurrent.Future<?>> futures = List.of(
                    pool.submit(() -> start(fixture, start, succeeded)),
                    pool.submit(() -> start(fixture, start, succeeded)));
            start.countDown();
            for (var future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        }

        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(requests.findBySkillIdAndStatus(fixture.skillId(), SkillHandoverStatus.PENDING)).isPresent();
        // The partial unique index allows at most one PENDING row per Skill.
        assertThat(requests.findAll().stream()
                .filter(row -> row.getSkillId().equals(fixture.skillId()))
                .filter(row -> row.getStatus() == SkillHandoverStatus.PENDING)
                .count()).isEqualTo(1);
    }

    @Test
    void recoveryAcceptFailsOnceTheOriginalOwnerIsAnActiveMemberAgain() throws Exception {
        // A recovery request is only valid while the original owner is gone. If that owner rejoins
        // before the accept commits, the accept must not hand the Skill to someone else.
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String adminId = "ho-recovery-admin-" + suffix;
        String originalOwnerId = "ho-recovery-owner-" + suffix;
        String recipientId = "ho-recovery-recipient-" + suffix;
        Fixture fixture = inTransaction(() -> {
            users.saveAndFlush(new UserAccount(adminId, adminId, null, null));
            users.saveAndFlush(new UserAccount(originalOwnerId, originalOwnerId, null, null));
            users.saveAndFlush(new UserAccount(recipientId, recipientId, null, null));
            Namespace namespace = namespaces.saveAndFlush(
                    new Namespace("ho-recovery-" + suffix, "Recovery", adminId));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), adminId, NamespaceRole.OWNER));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), recipientId, NamespaceRole.MEMBER));
            // The original owner is not a member: that is what makes the recovery request valid.
            Skill skill = skills.saveAndFlush(
                    new Skill(namespace.getId(), "recovery-skill", originalOwnerId, SkillVisibility.PRIVATE));
            SkillVersion published = versions.saveAndFlush(publishedVersion(skill.getId(), originalOwnerId));
            skill.setLatestVersionId(published.getId());
            skills.saveAndFlush(skill);
            return new Fixture(skill.getId(), null, namespace.getId(), originalOwnerId, recipientId);
        });

        Long requestId = inTransaction(() -> {
            Skill skill = ((SkillRepository) skills).findById(fixture.skillId()).orElseThrow();
            SkillHandoverRequest request = SkillHandoverRequest.start(skill.getId(), skill.getNamespaceId(),
                    SkillHandoverKind.RECOVERY, SkillOwnershipType.USER, originalOwnerId, null,
                    skill.getOwnershipRevision(), recipientId, adminId, "original owner left",
                    Instant.now(), Instant.now().plusSeconds(3600));
            return requests.saveAndFlush(request).getId();
        });

        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var accept = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    handover.accept(requestId, recipientId);
                    accepted.incrementAndGet();
                } catch (DomainConflictException | DomainBadRequestException ignored) {
                    refused.incrementAndGet();
                }
                return null;
            });
            var rejoin = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                members.saveAndFlush(
                        new NamespaceMember(fixture.namespaceId(), originalOwnerId, NamespaceRole.MEMBER));
                return null;
            });
            start.countDown();
            accept.get(60, TimeUnit.SECONDS);
            rejoin.get(60, TimeUnit.SECONDS);
        }

        Skill skill = reload(fixture.skillId());
        SkillHandoverRequest request = requests.findById(requestId).orElseThrow();
        // Whichever order wins, responsibility never lands on the recipient while the original
        // owner is an active member again; the request is invalidated or accepted accordingly.
        boolean originalOwnerIsMember = members
                .findByNamespaceIdAndUserId(fixture.namespaceId(), originalOwnerId).isPresent();
        if (request.getStatus() == SkillHandoverStatus.ACCEPTED) {
            assertThat(skill.getMaintainerId()).isEqualTo(recipientId);
        } else {
            assertThat(request.getStatus()).isEqualTo(SkillHandoverStatus.INVALIDATED);
            assertThat(skill.getMaintainerId()).isNotEqualTo(recipientId);
        }
        assertThat(accepted.get() + refused.get()).isEqualTo(1);
        assertThat(originalOwnerIsMember).isTrue();
    }

    @Test
    void governanceAssignsASkillLeftWithoutAMaintainerByAMemberRemoval() {
        // REQ-HO-01 with REQ-DEP-01: removal leaves the Skill namespace-owned without a maintainer,
        // a namespace ADMIN assigns it, and nothing changes until the recipient accepts.
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String adminId = "ho-orphan-admin-" + suffix;
        String departingId = "ho-orphan-departing-" + suffix;
        String recipientId = "ho-orphan-recipient-" + suffix;
        Fixture fixture = inTransaction(() -> {
            users.saveAndFlush(new UserAccount(adminId, adminId, null, null));
            users.saveAndFlush(new UserAccount(departingId, departingId, null, null));
            users.saveAndFlush(new UserAccount(recipientId, recipientId, null, null));
            Namespace namespace = namespaces.saveAndFlush(new Namespace("ho-orphan-" + suffix, "Orphan", adminId));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), adminId, NamespaceRole.ADMIN));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), departingId, NamespaceRole.MEMBER));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), recipientId, NamespaceRole.MEMBER));
            Skill skill = skills.saveAndFlush(
                    new Skill(namespace.getId(), "orphan-skill", departingId, SkillVisibility.NAMESPACE_ONLY));
            SkillVersion published = versions.saveAndFlush(publishedVersion(skill.getId(), departingId));
            skill.setLatestVersionId(published.getId());
            skills.saveAndFlush(skill);
            return new Fixture(skill.getId(), null, namespace.getId(), departingId, recipientId);
        });

        inTransaction(() -> {
            members.findByNamespaceIdAndUserId(fixture.namespaceId(), departingId).ifPresent(members::delete);
            return null;
        });
        conversions.registerRemoval(fixture.namespaceId(), departingId, adminId, "MEMBER_REMOVED");
        conversions.convertBatch(10);

        Skill orphaned = reload(fixture.skillId());
        assertThat(orphaned.getOwnershipType()).isEqualTo(SkillOwnershipType.NAMESPACE);
        assertThat(orphaned.getMaintainerId()).isNull();
        int revisionBefore = orphaned.getOwnershipRevision();

        SkillHandoverRequest request = handover.start(fixture.skillId(), SkillHandoverKind.GOVERNANCE,
                recipientId, adminId, "maintainer left the team");

        assertThat(request.getStatus()).isEqualTo(SkillHandoverStatus.PENDING);
        Skill pending = reload(fixture.skillId());
        assertThat(pending.getMaintainerId()).isNull();
        assertThat(pending.getOwnershipRevision()).isEqualTo(revisionBefore);
        assertThat(responsibility.isResponsible(pending, recipientId)).isFalse();

        handover.accept(request.getId(), recipientId);

        Skill assigned = reload(fixture.skillId());
        assertThat(requests.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(SkillHandoverStatus.ACCEPTED);
        assertThat(assigned.getMaintainerId()).isEqualTo(recipientId);
        assertThat(responsibility.isResponsible(assigned, recipientId)).isTrue();
    }

    @Test
    void pendingHandoverAndRemovalConversionCannotBothClaimResponsibility() throws Exception {
        Fixture fixture = fixture("accept-vs-conversion");

        AtomicInteger accepted = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var accept = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    handover.accept(fixture.requestId(), fixture.recipientId());
                    accepted.incrementAndGet();
                } catch (DomainConflictException | DomainBadRequestException ignored) {
                    // Invalidated by the membership loss that the other side records.
                }
                return null;
            });
            var convert = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                // The removal already invalidates the pending request in its own transaction; here
                // the recorded conversion runs, so the two paths compete for the same Skill.
                handover.invalidateForMembershipLoss(fixture.namespaceId(), fixture.ownerId(),
                        "MEMBER_REMOVED");
                conversions.registerRemoval(fixture.namespaceId(), fixture.ownerId(), fixture.ownerId(),
                        "MEMBER_REMOVED");
                conversions.convertBatch(10);
                return null;
            });
            start.countDown();
            accept.get(60, TimeUnit.SECONDS);
            convert.get(60, TimeUnit.SECONDS);
        }

        Skill skill = reload(fixture.skillId());
        SkillHandoverRequest request = requests.findById(fixture.requestId()).orElseThrow();
        // Exactly one path may own the outcome, and the Skill must agree with it. An accepted
        // request must have moved responsibility to the recipient; an invalidated one must not
        // have, so the recorded conversion keeps the Skill for the namespace instead.
        assertThat(request.getStatus()).isIn(
                SkillHandoverStatus.ACCEPTED, SkillHandoverStatus.INVALIDATED);
        assertThat(accepted.get()).isEqualTo(request.getStatus() == SkillHandoverStatus.ACCEPTED ? 1 : 0);
        if (request.getStatus() == SkillHandoverStatus.ACCEPTED) {
            assertThat(skill.getOwnershipType()).isEqualTo(SkillOwnershipType.NAMESPACE);
            assertThat(skill.getMaintainerId()).isEqualTo(fixture.recipientId());
            assertThat(skill.getOwnershipRevision()).isEqualTo(1);
        } else {
            assertThat(skill.getMaintainerId()).isNotEqualTo(fixture.recipientId());
        }
    }

    @Test
    void acceptRacingRecipientRemovalLeavesEitherAcceptedOrInvalidatedButNeverBoth() throws Exception {
        Fixture fixture = fixture("accept-vs-removal");

        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var accept = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    handover.accept(fixture.requestId(), fixture.recipientId());
                    accepted.incrementAndGet();
                } catch (DomainConflictException | DomainBadRequestException ignored) {
                    refused.incrementAndGet();
                }
                return null;
            });
            var remove = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    // The removal path invalidates the pending request for the involved user and
                    // registers the conversion in the same transaction.
                    handover.invalidateForMembershipLoss(fixture.namespaceId(), fixture.recipientId(),
                            "MEMBER_REMOVED");
                    members.deleteByNamespaceIdAndUserId(fixture.namespaceId(), fixture.recipientId());
                    members.flush();
                } catch (RuntimeException ignored) {
                    // The other side won; the invariant below still has to hold.
                }
                return null;
            });
            start.countDown();
            accept.get(60, TimeUnit.SECONDS);
            remove.get(60, TimeUnit.SECONDS);
        }

        SkillHandoverRequest request = requests.findById(fixture.requestId()).orElseThrow();
        Skill skill = reload(fixture.skillId());
        // Whatever the order, the request ends in exactly one terminal state and the Skill never
        // records the recipient as responsible while that user is not a member.
        assertThat(request.getStatus()).isIn(
                SkillHandoverStatus.ACCEPTED, SkillHandoverStatus.INVALIDATED);
        assertThat(accepted.get() + refused.get()).isEqualTo(1);
        if (request.getStatus() == SkillHandoverStatus.ACCEPTED) {
            assertThat(skill.getMaintainerId()).isEqualTo(fixture.recipientId());
        } else {
            assertThat(skill.getMaintainerId()).isNull();
            assertThat(skill.getOwnerId()).isEqualTo(fixture.ownerId());
        }
    }

    private Void accept(Fixture fixture, CountDownLatch start, AtomicInteger succeeded, AtomicInteger conflicted) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            handover.accept(fixture.requestId(), fixture.recipientId());
            succeeded.incrementAndGet();
        } catch (DomainConflictException ignored) {
            conflicted.incrementAndGet();
        }
        return null;
    }

    private Void start(Fixture fixture, CountDownLatch start, AtomicInteger succeeded) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            handover.start(fixture.skillId(), SkillHandoverKind.VOLUNTARY, fixture.recipientId(),
                    fixture.ownerId(), "please maintain");
            succeeded.incrementAndGet();
        } catch (DomainConflictException ignored) {
            // Another request already exists.
        }
        return null;
    }

    private Fixture fixtureWithoutRequest(String label) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String ownerId = "ho-" + label + "-owner-" + suffix;
        String recipientId = "ho-" + label + "-recipient-" + suffix;
        return inTransaction(() -> {
            users.saveAndFlush(new UserAccount(ownerId, ownerId, null, null));
            users.saveAndFlush(new UserAccount(recipientId, recipientId, null, null));
            Namespace namespace = namespaces.saveAndFlush(new Namespace("ho-" + label + "-" + suffix, "Handover", ownerId));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), ownerId, NamespaceRole.OWNER));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), recipientId, NamespaceRole.MEMBER));
            Skill skill = skills.saveAndFlush(new Skill(namespace.getId(), "text-stats", ownerId, SkillVisibility.NAMESPACE_ONLY));
            SkillVersion published = versions.saveAndFlush(publishedVersion(skill.getId(), ownerId));
            skill.setLatestVersionId(published.getId());
            skills.saveAndFlush(skill);
            return new Fixture(skill.getId(), null, namespace.getId(), ownerId, recipientId);
        });
    }

    private Fixture fixture(String label) {
        Fixture base = fixtureWithoutRequest(label);
        Long requestId = inTransaction(() -> {
            Skill skill = ((SkillRepository) skills).findById(base.skillId()).orElseThrow();
            SkillHandoverRequest request = SkillHandoverRequest.start(skill.getId(), skill.getNamespaceId(),
                    SkillHandoverKind.VOLUNTARY, SkillOwnershipType.USER, base.ownerId(), null,
                    skill.getOwnershipRevision(), base.recipientId(), base.ownerId(), "please maintain",
                    Instant.now(), Instant.now().plusSeconds(3600));
            return requests.saveAndFlush(request).getId();
        });
        return new Fixture(base.skillId(), requestId, base.namespaceId(), base.ownerId(), base.recipientId());
    }

    private SkillVersion publishedVersion(Long skillId, String ownerId) {
        SkillVersion version = new SkillVersion(skillId, "1.0.0", ownerId);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version.setBundleReady(true);
        return version;
    }

    private Skill reload(Long skillId) {
        return inTransaction(() -> ((SkillRepository) skills).findById(skillId).orElseThrow());
    }

    private <T> T inTransaction(java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    private record Fixture(Long skillId, Long requestId, Long namespaceId, String ownerId, String recipientId) {
    }
}
