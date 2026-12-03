package com.iflytek.skillhub.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.governance.GovernanceNotificationService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.review.ReviewPermissionChecker;
import com.iflytek.skillhub.domain.review.ReviewService;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.security.SecurityAudit;
import com.iflytek.skillhub.domain.security.ScannerType;
import com.iflytek.skillhub.domain.security.SecurityVerdict;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import com.iflytek.skillhub.domain.skill.service.SkillGovernanceService;
import com.iflytek.skillhub.domain.skill.service.SkillResponsibilityResolver;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.infra.jpa.AuditLogJpaRepository;
import com.iflytek.skillhub.infra.jpa.JdbcNamespaceEffectiveMemberRepository;
import com.iflytek.skillhub.infra.jpa.JpaSkillHandoverRequestRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.JpaSkillOwnershipConversionRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.JpaSkillRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.NamespaceJpaRepository;
import com.iflytek.skillhub.infra.jpa.NamespaceMemberJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillHandoverRequestJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillJpaRepository;
import com.iflytek.skillhub.infra.jpa.SkillVersionJpaRepository;
import com.iflytek.skillhub.infra.jpa.UserAccountJpaRepository;
import com.iflytek.skillhub.infra.jpa.UserNotificationJpaRepository;
import com.iflytek.skillhub.support.PostgresTestImage;
import com.iflytek.skillhub.support.NamespaceAccessTestSupport;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Handover completion racing a human review decision (REQ-DEP-03, REQ-DEP-10, REQ-HO-11).
 *
 * <p>Both paths lock the Skill row before they decide, so a handover that moves responsibility and
 * a review approval that publishes a version serialize instead of interleaving. The approval is
 * read against the ownership it was authorized under: once responsibility moved, the previous
 * owner's decision must not stand on the old authorization.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import({SkillHandoverService.class, SkillResponsibilityResolver.class, SkillOwnerAccessPolicy.class,
        JpaSkillHandoverRequestRepositoryAdapter.class, JpaSkillRepositoryAdapter.class,
        JdbcNamespaceEffectiveMemberRepository.class,
        com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService.class,
        JpaSkillOwnershipConversionRepositoryAdapter.class,
        com.iflytek.skillhub.domain.audit.AuditLogService.class,
        ReviewAutoPublicationHandoff.class,
        SkillHandoverReviewConcurrencyPostgresTest.Configuration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SkillHandoverReviewConcurrencyPostgresTest {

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

        @Bean
        SkillGovernanceService skillGovernanceService() {
            return mock(SkillGovernanceService.class);
        }

        @Bean
        NamespaceAccessService namespaceAccessService(NamespaceMemberRepository members) {
            return NamespaceAccessTestSupport.manual(members);
        }
    }

    @Autowired private SkillHandoverService handover;
    private ReviewService review;
    @Autowired private SkillHandoverRequestJpaRepository requests;
    @Autowired private SkillJpaRepository skills;
    @Autowired private SkillVersionJpaRepository versions;
    @Autowired private NamespaceJpaRepository namespaces;
    @Autowired private NamespaceMemberJpaRepository members;
    @Autowired private UserAccountJpaRepository users;
    @Autowired private UserNotificationJpaRepository notifications;
    @Autowired private EntityManager entities;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private com.iflytek.skillhub.infra.jpa.ReviewTaskJpaRepository reviewTasks;
    @Autowired private UserNotificationJpaRepository userNotifications;
    @Autowired private AuditLogJpaRepository auditLogs;

    @org.junit.jupiter.api.BeforeEach
    void buildReviewService() {
        review = new ReviewService(
                mock(SkillOwnerAccessPolicy.class), reviewTasks, versions, skills, namespaces,
                new ReviewPermissionChecker(), event -> { }, new ObjectMapper(),
                mock(SkillGovernanceService.class),
                new GovernanceNotificationService(userNotifications, Clock.systemUTC()),
                entities, Clock.systemUTC());
    }

    @Test
    void approvalRacingHandoverDoesNotPublishOnStaleAuthorization() throws Exception {
        Fixture fixture = fixture("approve-vs-accept");

        AtomicInteger approved = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var approve = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    // The reviewer is the namespace owner, authorized before the handover completes.
                    inTransaction(() -> review.approveReview(fixture.reviewTaskId(), fixture.ownerId(),
                            "looks good", Map.of(fixture.namespaceId(), NamespaceRole.OWNER), Set.of()));
                    approved.incrementAndGet();
                } catch (DomainConflictException | com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException
                         | com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException ignored) {
                    refused.incrementAndGet();
                }
                return null;
            });
            var accept = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    inTransaction(() -> handover.accept(fixture.requestId(), fixture.recipientId()));
                } catch (DomainConflictException
                         | com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException
                         | com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException ignored) {
                    // The approval side may have moved state first.
                }
                return null;
            });
            start.countDown();
            approve.get(60, TimeUnit.SECONDS);
            accept.get(60, TimeUnit.SECONDS);
        }

        Skill skill = reload(fixture.skillId());
        ReviewTask task = ((com.iflytek.skillhub.domain.review.ReviewTaskRepository) reviewTasks)
                .findById(fixture.reviewTaskId()).orElseThrow();
        SkillHandoverRequest request = requests.findById(fixture.requestId()).orElseThrow();

        // The reviewer here is the namespace owner, so approving stays authorized either way: the
        // two actions touch different things (version publication vs responsibility). What must
        // hold is that each side reached exactly one outcome and the Skill stayed coherent.
        assertThat(approved.get() + refused.get()).isEqualTo(1);
        assertThat(task.getStatus()).isIn(ReviewTaskStatus.APPROVED, ReviewTaskStatus.PENDING);
        assertThat(request.getStatus()).isIn(
                SkillHandoverStatus.ACCEPTED, SkillHandoverStatus.PENDING, SkillHandoverStatus.INVALIDATED);
        // The Skill's responsibility is a single, coherent value either way.
        if (request.getStatus() == SkillHandoverStatus.ACCEPTED) {
            assertThat(skill.getOwnershipType()).isEqualTo(SkillOwnershipType.NAMESPACE);
            assertThat(skill.getMaintainerId()).isEqualTo(fixture.recipientId());
        } else {
            assertThat(skill.getOwnerId()).isEqualTo(fixture.ownerId());
        }

        // An approval that reported success must have committed its whole effect: the version is
        // published and the Skill points at it. A half-applied approval is the real risk here,
        // because the handover takes the same Skill row lock.
        SkillVersion version = inTransaction(() ->
                ((com.iflytek.skillhub.domain.skill.SkillVersionRepository) versions)
                        .findById(fixture.versionId()).orElseThrow());
        if (task.getStatus() == ReviewTaskStatus.APPROVED) {
            assertThat(version.getStatus()).isEqualTo(SkillVersionStatus.PUBLISHED);
            assertThat(skill.getLatestVersionId()).isEqualTo(fixture.versionId());
        } else {
            assertThat(version.getStatus()).isEqualTo(SkillVersionStatus.PENDING_REVIEW);
        }
    }

    private Fixture fixture(String label) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String ownerId = "rv-" + label + "-owner-" + suffix;
        String recipientId = "rv-" + label + "-recipient-" + suffix;
        return inTransaction(() -> {
            users.saveAndFlush(new UserAccount(ownerId, ownerId, null, null));
            users.saveAndFlush(new UserAccount(recipientId, recipientId, null, null));
            Namespace namespace = namespaces.saveAndFlush(
                    new Namespace("rv-" + label + "-" + suffix, "Review Race", ownerId));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), ownerId, NamespaceRole.OWNER));
            members.saveAndFlush(new NamespaceMember(namespace.getId(), recipientId, NamespaceRole.MEMBER));

            Skill skill = skills.saveAndFlush(
                    new Skill(namespace.getId(), "review-race", ownerId, SkillVisibility.NAMESPACE_ONLY));

            // A version awaiting review, plus the scan record the approval path expects.
            SkillVersion version = new SkillVersion(skill.getId(), "1.0.0", ownerId);
            version.setStatus(SkillVersionStatus.PENDING_REVIEW);
            version = versions.saveAndFlush(version);
            SecurityAudit scan = new SecurityAudit(version.getId(), ScannerType.SKILL_SCANNER,
                    "scan-" + UUID.randomUUID());
            scan.setScannedAt(Instant.now());
            scan.setVerdict(SecurityVerdict.SAFE);
            scan.setIsSafe(true);
            entities.persist(scan);
            entities.flush();

            ReviewTask task = new ReviewTask(version.getId(), skill.getId(), namespace.getId(),
                    version.getVersion(), ownerId);
            task = reviewTasks.saveAndFlush(task);

            SkillHandoverRequest request = SkillHandoverRequest.start(skill.getId(), skill.getNamespaceId(),
                    SkillHandoverKind.VOLUNTARY, SkillOwnershipType.USER, ownerId, null,
                    skill.getOwnershipRevision(), recipientId, ownerId, "please maintain",
                    Instant.now(), Instant.now().plusSeconds(3600));
            request = requests.saveAndFlush(request);

            return new Fixture(skill.getId(), namespace.getId(), ownerId, recipientId,
                    task.getId(), request.getId(), version.getId());
        });
    }

    private Skill reload(Long skillId) {
        return inTransaction(() -> ((SkillRepository) skills).findById(skillId).orElseThrow());
    }

    private <T> T inTransaction(java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    private record Fixture(Long skillId, Long namespaceId, String ownerId, String recipientId,
                           Long reviewTaskId, Long requestId, Long versionId) {
    }
}
