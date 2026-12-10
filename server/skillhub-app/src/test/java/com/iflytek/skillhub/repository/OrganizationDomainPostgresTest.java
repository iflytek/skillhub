package com.iflytek.skillhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAccessGuard;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationDomain;
import com.iflytek.skillhub.domain.organization.OrganizationDomainChallenge;
import com.iflytek.skillhub.domain.organization.OrganizationDomainLookupService;
import com.iflytek.skillhub.domain.organization.OrganizationDomainRepository;
import com.iflytek.skillhub.domain.organization.OrganizationDomainService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.organization.OrganizationDomainStatus;
import com.iflytek.skillhub.domain.organization.OrganizationDomainVerificationMethod;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.infra.identity.SecureOrganizationDomainChallengeTokenService;
import com.iflytek.skillhub.infra.jpa.JpaOrganizationDomainRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.JpaOrganizationMembershipRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.JpaOrganizationRepositoryAdapter;
import com.iflytek.skillhub.infra.jpa.JpaOrganizationRoleBindingRepositoryAdapter;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import({OrganizationDomainService.class, OrganizationDomainLookupService.class, OrganizationAccessGuard.class,
        OrganizationAuthorizationService.class, OrganizationAuthorizationPolicy.class, JpaOrganizationRepositoryAdapter.class,
        JpaOrganizationDomainRepositoryAdapter.class, JpaOrganizationMembershipRepositoryAdapter.class,
        JpaOrganizationRoleBindingRepositoryAdapter.class, SecureOrganizationDomainChallengeTokenService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class OrganizationDomainPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());
    private static final Instant NOW = Instant.parse("2026-07-16T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private OrganizationDomainService domains;
    @Autowired private OrganizationDomainLookupService lookup;
    @Autowired private OrganizationDomainRepository claims;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void unrelatedConstraintFailuresRetainTheirPersistenceError() {
        var orphan = OrganizationDomain.claim("missing-tenant", "orphan.example",
                OrganizationDomainVerificationMethod.DNS_TXT, "test-digest", NOW);
        assertThatThrownBy(() -> claims.save(orphan))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(lookup.findActiveVerifiedOwnership("orphan.example")).isEmpty();
    }

    @Test
    void onlyOneCompetingTransactionAcquiresOwnershipAndDisableAllowsFreshProof() throws Exception {
        var first = issue(tenant(), "shared.example");
        var second = issue(tenant(), "SHARED.Example.");
        var verifying = new CyclicBarrier(2);
        Clock concurrentClock = mock(Clock.class);
        when(concurrentClock.instant()).thenAnswer(invocation -> {
            // Both transactions have locked their tenant and loaded the pending record before either flushes.
            verifying.await(10, TimeUnit.SECONDS);
            return NOW;
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var resultA = pool.submit(() -> contend(first, concurrentClock));
            var resultB = pool.submit(() -> contend(second, concurrentClock));
            assertThat(List.of(resultA.get(15, TimeUnit.SECONDS), resultB.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("verified", "error.organization.domain.ownership-conflict");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organization_domain WHERE domain = ? AND status = 'VERIFIED'",
                Integer.class, "shared.example")).isEqualTo(1);
        assertThat(lookup.findDiscoverableOrganization("shared.example")).isEmpty();
        String owner = lookup.findActiveVerifiedOwnership("shared.example").orElseThrow().getOrganizationId();
        var winner = owner.equals(first.claim().getOrganizationId()) ? first : second;
        var loser = winner == first ? second : first;
        assertThat(winner.claim().getId()).isNotEqualTo(loser.claim().getId());
        String winnerId = winner.claim().getId();
        assertThat(domains.setDiscovery(owner, winnerId, true, owner, NOW).changed()).isTrue();
        assertThat(lookup.findDiscoverableOrganization("SHARED.example.").map(Organization::getId)).contains(owner);
        assertThat(lookup.findDiscoverableOrganization("leaf.shared.example")).isEmpty();
        assertThat(lookup.findDiscoverableOrganization("other.example")).isEmpty();
        assertThat(domains.setDiscovery(owner, winnerId, false, owner, NOW).changed()).isTrue();
        assertThat(lookup.findDiscoverableOrganization("shared.example")).isEmpty();
        assertThat(lookup.findActiveVerifiedOwnership("shared.example")).isPresent();
        assertThat(contend(loser, CLOCK)).isEqualTo("error.organization.domain.ownership-conflict");
        domains.setDiscovery(owner, winnerId, true, owner, NOW);
        jdbc.update("UPDATE organization SET status = 'SUSPENDED' WHERE id = ?", owner);
        assertThat(lookup.findDiscoverableOrganization("shared.example")).isEmpty();
        jdbc.update("UPDATE organization SET status = 'ACTIVE' WHERE id = ?", owner);
        domains.disable(owner, winnerId, owner, NOW);
        assertThat(lookup.findDiscoverableOrganization("shared.example")).isEmpty();
        assertThat(contend(loser, CLOCK)).isEqualTo("verified");
        assertThat(lookup.findActiveVerifiedOwnership("shared.example").orElseThrow().getId()).isEqualTo(loser.claim().getId());
        assertThat(lookup.findDiscoverableOrganization("shared.example")).isEmpty();
    }

    @Test
    void previouslyVerifiedLongDomainsRemainDiscoverableUntilDisabled() {
        String org = tenant();
        String id = UUID.randomUUID().toString();
        String domain = ("a".repeat(63) + ".").repeat(3) + "b".repeat(61);
        jdbc.update("""
                INSERT INTO organization_domain (id, organization_id, domain, status, verified_at, updated_at)
                VALUES (?, ?, ?, 'VERIFIED', ?, ?)
                """, id, org, domain, java.sql.Timestamp.from(NOW), java.sql.Timestamp.from(NOW));
        domains.setDiscovery(org, id, true, org, NOW);
        assertThat(lookup.findDiscoverableOrganization(domain).map(Organization::getId)).contains(org);
        var disabled = domains.disable(org, id, org, NOW).claim();
        assertThatThrownBy(() -> domains.reissueChallenge(org, id, disabled.getVersion(), org, NOW))
                .isInstanceOf(DomainBadRequestException.class).hasMessage("error.organization.domain.invalid");
        assertThat(domains.list(org, org)).extracting(OrganizationDomain::getStatus)
                .containsExactly(OrganizationDomainStatus.DISABLED);
    }

    @Test
    void duplicateAddsAndConcurrentRotationOnlyIssueOnceAndSupersededChecksCannotCommit() throws Exception {
        String org = tenant();
        var first = raceChallenges(() -> issue(org, "bücher.example"), () -> issue(org, "XN--BCHER-KVA.EXAMPLE."));
        String id = first.claim().getId();
        long observed = domains.prepareVerification(org, id, org, NOW).getVersion();
        var replacement = raceChallenges(() -> domains.reissueChallenge(org, id, observed, org, NOW),
                () -> domains.reissueChallenge(org, id, observed, org, NOW));
        assertThat(replacement.claim().getVersion()).isEqualTo(observed + 1);
        assertThatThrownBy(() -> verify(first, CLOCK)).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.organization.domain.challenge.changed");
        assertThatThrownBy(() -> domains.verifyAny(org, id, replacement.claim().getVersion(),
                List.of(first.proofToken()), org, CLOCK)).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.organization.domain.proof-mismatch");
        assertThat(domains.prepareVerification(org, id, org, NOW).getStatus()).isEqualTo(OrganizationDomainStatus.PENDING);
        domains.disable(org, id, org, NOW);
        assertThatThrownBy(() -> verify(replacement, CLOCK)).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.organization.domain.challenge.changed");
        var reopened = raceChallenges(() -> issue(org, "bücher.example"), () -> issue(org, "XN--BCHER-KVA.EXAMPLE."));
        assertThat(reopened.claim().getId()).isEqualTo(id);
        assertThat(reopened.claim().getStatus()).isEqualTo(OrganizationDomainStatus.PENDING);
        assertThat(reopened.claim().isDiscoveryEnabled()).isFalse();
        assertThat(domains.list(org, org)).extracting(OrganizationDomain::getId).containsExactly(id);
        assertThatThrownBy(() -> domains.verifyAny(org, id, reopened.claim().getVersion(),
                List.of(first.proofToken(), replacement.proofToken()), org, CLOCK))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.organization.domain.proof-mismatch");
        assertThat(verify(reopened, CLOCK).changed()).isTrue();
        assertThat(verify(reopened, CLOCK).changed()).isFalse();
        var verified = issue(org, "bücher.example");
        assertThat(verified.claim().getStatus()).isEqualTo(OrganizationDomainStatus.VERIFIED);
        assertThat(verified.proofToken()).isNull();
    }

    @Test
    void legacyMissingExpiryAndDeadlineReachedAfterPreflightBothRequireReissue() {
        String org = tenant();
        var issued = issue(org, "deadline.example");
        String id = issued.claim().getId();
        var expiry = domains.prepareVerification(org, id, org, NOW).getChallengeExpiresAt();
        assertThatThrownBy(() -> verify(issued, Clock.fixed(expiry, ZoneOffset.UTC)))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.organization.domain.challenge.expired");
        jdbc.update("UPDATE organization_domain SET challenge_expires_at = NULL WHERE id = ?", id);
        assertThatThrownBy(() -> domains.prepareVerification(org, id, org, NOW))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.organization.domain.challenge.expired");
        assertThatThrownBy(() -> verify(issued, CLOCK))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.organization.domain.challenge.expired");
        var fresh = domains.reissueChallenge(org, id, issued.claim().getVersion(), org, NOW);
        assertThat(verify(fresh, CLOCK).claim().getStatus()).isEqualTo(OrganizationDomainStatus.VERIFIED);
    }

    private OrganizationDomainChallenge raceChallenges(java.util.function.Supplier<OrganizationDomainChallenge> a,
            java.util.function.Supplier<OrganizationDomainChallenge> b) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return a.get();
            });
            var second = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return b.get();
            });
            var results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(results.get(0).claim().getId()).isEqualTo(results.get(1).claim().getId());
            assertThat(results.stream().filter(result -> result.proofToken() == null)).hasSize(1);
            return results.stream().filter(result -> result.proofToken() != null).findFirst().orElseThrow();
        }
    }

    private String contend(OrganizationDomainChallenge challenge, Clock clock) {
        try {
            assertThat(verify(challenge, clock).changed()).isTrue();
            return "verified";
        } catch (DomainConflictException conflict) {
            assertThat(conflict.messageArgs()).isEmpty();
            return conflict.messageCode();
        }
    }

    private OrganizationDomainService.Change verify(OrganizationDomainChallenge challenge, Clock clock) {
        var claim = challenge.claim();
        return domains.verifyAny(claim.getOrganizationId(), claim.getId(), claim.getVersion(),
                List.of("unrelated", challenge.proofToken()), claim.getOrganizationId(), clock);
    }

    private OrganizationDomainChallenge issue(String org, String domain) {
        return domains.issueChallenge(org, domain, OrganizationDomainVerificationMethod.DNS_TXT, org, NOW);
    }

    private String tenant() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES (?, 'Admin')", id);
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES (?, ?, 'Company', ?)", id, id, id);
        jdbc.update("INSERT INTO organization_membership (id, organization_id, user_id, status, source_type) VALUES (?, ?, ?, 'ACTIVE', 'MANUAL')", id, id, id);
        jdbc.update("INSERT INTO organization_role_binding (id, organization_id, user_id, role, created_by) VALUES (?, ?, ?, 'IDENTITY_ADMIN', ?)", id, id, id, id);
        return id;
    }
}
