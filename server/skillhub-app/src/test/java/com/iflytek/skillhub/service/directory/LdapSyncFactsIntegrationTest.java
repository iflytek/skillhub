package com.iflytek.skillhub.service.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Group;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Person;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Snapshot;
import com.iflytek.skillhub.auth.federation.association.DirectoryMembershipBindingEvent;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.dto.LdapSyncDtos.Change;
import com.iflytek.skillhub.dto.LdapSyncDtos.Config;
import com.iflytek.skillhub.dto.LdapSyncDtos.Context;
import com.iflytek.skillhub.dto.LdapSyncDtos.Employee;
import com.iflytek.skillhub.dto.LdapSyncDtos.Plan;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementMappingRequest;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.service.organization.NamespaceEntitlementAppService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false",
        "skillhub.scheduling.enabled=false", "skillhub.identity.ldap-sync.enabled=true"})
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class LdapSyncFactsIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());
    private static final Person ALICE = person("alice", false);
    private static final Person BOB = person("bob", false);
    private static final String BASE = "dc=example,dc=test";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        for (String tenant : List.of("references", "grants", "disable", "imported", "expiry", "paused", "coordinates", "recheck")) {
            String prefix = "skillhub.identity.ldap-sync.profiles." + tenant + ".";
            registry.add(prefix + "organization-id", () -> tenant);
            registry.add(prefix + "authority", () -> tenant);
            registry.add(prefix + "type", () -> "OPENLDAP");
            registry.add(prefix + "url", () -> "ldaps://ldap.example.test");
            registry.add(prefix + "base-dn", () -> BASE);
            registry.add(prefix + "group-base-dn", () -> "ou=groups," + BASE);
            registry.add(prefix + "login-connection-id", () -> tenant + "-login");
        }
    }

    @Autowired LdapSyncFacts facts;
    @Autowired LdapSyncProfiles profiles;
    @Autowired LdapSyncStore store;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired NamespaceEntitlementAppService mappings;
    @Autowired NamespaceAccessService access;
    @Autowired ApplicationEventPublisher events;
    @Autowired EntityManager entities;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService search;

    private Context context;
    private Long team;
    private String actor;

    @Test
    void partialSelectionDoesNotImplicitlyCreateDependenciesOrPromoteContactMail() {
        fixture("imported");
        var people = IntStream.range(0, 300).mapToObj(n -> person("employee" + n, false)).toList();
        var all = new Snapshot(people, List.of(new Group("engineering", "Engineering",
                people.stream().map(Person::id).toList())), 0, 0);
        Plan first = facts.plan(context, all);
        var join = first.changes().stream().filter(c -> c.action().equals("JOIN")).findFirst().orElseThrow();
        assertThat(join.requires()).hasSize(2);
        assertThatThrownBy(() -> apply(all, first, Set.of(join.id()))).isInstanceOf(DomainConflictException.class);
        assertThat(facts.employees(context)).isEmpty();
        apply(all, first, Set.copyOf(join.requires()));
        assertThat(facts.candidates(context)).singleElement().satisfies(candidate -> assertThat(candidate.groups()).isEmpty());
        var partial = facts.plan(context, all);
        assertThat(partial.changes().stream().filter(c -> c.action().equals("ADD_USER"))).hasSize(299);
        assertThat(partial.changes().stream().filter(c -> c.action().equals("JOIN"))).hasSize(300);
        assertThatThrownBy(() -> apply(all, first, Set.of(join.id()))).isInstanceOf(DomainConflictException.class);
        apply(all);
        assertThat(facts.candidates(context)).hasSize(300).allSatisfy(c -> assertThat(c.groups()).containsExactly("Engineering"));
        assertThat(count("SELECT count(*) FROM organization_membership WHERE organization_id=? AND source_type='DIRECTORY'"
                + " AND status='PROVISIONED' AND primary_email IS NULL AND user_id IS NULL")).isEqualTo(300);
        assertThat(facts.plan(context, all).changes()).isEmpty();
        assertThat(count("SELECT count(*) FROM organization_namespace_entitlement_grant WHERE organization_id=?")).isZero();
        Person rename = new Person(people.getFirst().id(), "renamed", "Renamed", null, null, null, false);
        Person replacement = new Person("new-id", people.get(1).login(), "New employee", people.get(1).email(), null, null, false);
        var changed = facts.plan(context, snapshot(List.of(rename, replacement)));
        assertThat(changed.changes()).extracting(Change::action).contains("UPDATE_USER", "ADD_USER", "MISSING");
    }

    @Test
    void onlyExactBindingCanReferenceAndUnbindingWithdrawsOnlyThatSource() {
        fixture("references");
        String user = existing(ALICE, "MANUAL");
        existing(BOB, "DIRECTORY");
        db.update("UPDATE external_identity SET issuer='urn:skillhub:ldap:other' WHERE user_id=?", "references-bob");
        var weak = new Person("unrelated", "unknown", "Another person", ALICE.email(), null, null, false);
        var snapshot = snapshot(List.of(ALICE, BOB, weak), ALICE.id(), BOB.id(), weak.id());
        var plan = facts.plan(context, snapshot);
        assertThat(plan.changes()).extracting(Change::detail).contains("MANUAL", "IDENTITY_CONFLICT", "WEAK_MATCH");
        assertThat(plan.changes()).filteredOn(c -> c.action().equals("JOIN")).hasSize(1);
        apply(snapshot);
        assertThat(facts.candidates(context)).isEmpty();
        Employee reference = facts.employees(context).getFirst();
        assertThat(reference.managed()).isFalse();
        assertThat(reference.label()).isEqualTo("Original");
        String mapping = mapping();
        review(mapping);
        assertThat(access.findRole(team, user)).contains(NamespaceRole.ADMIN);
        db.update("INSERT INTO namespace_member(namespace_id,user_id,role) VALUES (?,?,'MEMBER')", team, user);
        assertThat(auto(snapshot(List.of(person("alice", true)), ALICE.id()))).isZero();
        assertThat(access.findRole(team, user)).contains(NamespaceRole.ADMIN);
        tx.executeWithoutResult(s -> facts.unlink(context, reference.membershipId(), reference.referenceVersion(), actor));
        assertThat(access.findRole(team, user)).contains(NamespaceRole.MEMBER);
        apply(snapshot);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> facts.unlink(context, reference.membershipId(),
                reference.referenceVersion(), actor))).isInstanceOf(DomainConflictException.class);
        assertThat(access.findRole(team, user)).contains(NamespaceRole.MEMBER);
        review(mapping);
        db.update("UPDATE external_identity SET status='REVOKED' WHERE user_id=?", user);
        assertThat(access.findRole(team, user)).contains(NamespaceRole.MEMBER);
        assertThat(facts.employees(context)).isEmpty();
        assertThat(count("SELECT count(*) FROM directory_group_member WHERE organization_id=?")).isZero();
        assertThat(db.queryForObject("SELECT source_type FROM organization_membership WHERE user_id=?", String.class, user))
                .isEqualTo("MANUAL");
    }

    @Test
    void pausedLoginStillAllowsManagedProfileGroupAndRestoreChangesButNoNewReference() {
        fixture("paused");
        apply(snapshot(List.of(ALICE), ALICE.id()));
        String alice = activate(ALICE);
        bind(ALICE, alice);
        String bob = existing(BOB, "MANUAL");
        var renamed = new Person(ALICE.id(), ALICE.login(), "Alice Smith", ALICE.email(), null, null, false);
        var moved = snapshot(List.of(renamed, BOB), BOB.id());
        assertThat(facts.plan(context, moved).changes()).extracting(Change::action).contains("REFERENCE");
        db.update("UPDATE login_connection SET status='SUSPENDED' WHERE id=?", context.loginConnectionId());
        assertThat(facts.plan(context, moved).changes()).extracting(Change::action).doesNotContain("REFERENCE");
        context = new Context(context.organizationId(), context.connectionId(), null, context.authority(),
                context.subjectType(), context.version());
        var plan = facts.plan(context, moved);
        assertThat(plan.changes()).extracting(Change::action).containsExactlyInAnyOrder("UPDATE_USER", "LEAVE", "CONFLICT");
        assertThat(plan.changes()).filteredOn(c -> c.label().equals(BOB.displayName()))
                .extracting(Change::detail).containsExactly("IDENTITY_CONFLICT");
        apply(moved, plan, selected(plan));
        assertThat(count("SELECT count(*) FROM directory_group_member WHERE organization_id=?")).isZero();
        assertThat(facts.employees(context)).extracting(Employee::label).containsExactly("Alice Smith");

        assertThat(auto(snapshot(List.of(person("alice", true), BOB)))).isOne();
        var restored = snapshot(List.of(renamed, BOB), ALICE.id(), BOB.id());
        assertThat(facts.plan(context, restored).changes()).extracting(Change::action)
                .containsExactlyInAnyOrder("RESTORE", "JOIN", "CONFLICT");
        apply(restored);
        assertThat(facts.employees(context)).extracting(Employee::status).containsExactly("LINKED");
        assertThat(db.queryForList("""
                SELECT m.user_id FROM directory_group_member g JOIN organization_membership m ON m.id = g.membership_id
                 WHERE g.organization_id=?
                """, String.class, context.organizationId())).containsExactly(alice);

        db.update("UPDATE external_identity SET user_id=? WHERE id=?", bob, alice);
        assertThat(facts.plan(context, moved).changes()).extracting(Change::detail)
                .containsExactly("IDENTITY_CONFLICT", "IDENTITY_CONFLICT");
        db.update("UPDATE external_identity SET user_id=?, status='REVOKED' WHERE id=?", alice, alice);
        assertThat(facts.plan(context, moved).changes()).extracting(Change::detail)
                .containsExactly("IDENTITY_CONFLICT", "IDENTITY_CONFLICT");
    }

    @Test
    void unrelatedIssuerAndTypeDoNotMaskAnExactPairOrTurnAnotherConnectionIntoAPair() {
        fixture("coordinates");
        String alice = existing(ALICE, "MANUAL");
        String bob = existing(BOB, "MANUAL");
        db.update("""
                INSERT INTO login_connection(id,public_handle,organization_id,display_name,scope_type,status,adapter_key)
                VALUES ('another-login','another-login',?,'Other','ORGANIZATION','ACTIVE','ldap')
                """, context.organizationId());
        db.update("UPDATE external_identity SET connection_id='another-login' WHERE id=?", bob);
        var all = snapshot(List.of(ALICE, BOB), ALICE.id(), BOB.id());
        var plan = facts.plan(context, all);
        db.update("""
                INSERT INTO external_identity(id,organization_id,connection_id,issuer,subject_type,subject_value,user_id)
                VALUES ('other-issuer',?,'another-login','urn:skillhub:ldap:other',?,?,?),
                       ('other-type',?,'another-login','urn:skillhub:ldap:coordinates','ldap_uid',?,?),
                       ('old-domain',?,?,'urn:skillhub:ldap:old',?,?,?)
                """, context.organizationId(), context.subjectType(), ALICE.id(), bob,
                context.organizationId(), ALICE.id(), bob,
                context.organizationId(), context.loginConnectionId(), context.subjectType(), ALICE.id(), bob);
        assertThat(facts.plan(context, all)).isEqualTo(plan);
        assertThat(plan.changes()).filteredOn(c -> c.label().equals(BOB.displayName()))
                .extracting(Change::detail).containsExactly("IDENTITY_CONFLICT");
        apply(all, plan, selected(plan));
        assertThat(facts.employees(context)).extracting(Employee::membershipId).containsExactly(alice);
        assertThat(db.queryForList("SELECT binding_id FROM ldap_sync_person WHERE organization_id=?", String.class,
                context.organizationId())).containsExactly(alice);
    }

    @Test
    void automaticSuspensionRequiresUnchangedLocalFactsAndTheSameDisabledSubjectOnBothReads() {
        fixture("recheck");
        var carol = person("carol", false);
        var dave = person("dave", false);
        apply(snapshot(List.of(ALICE, BOB, carol, dave)));
        var first = snapshot(List.of(person("alice", true), person("bob", true), carol, person("dave", true)));
        var initial = facts.plan(context, first);
        var reviewed = snapshot(List.of(person("alice", true), BOB, person("carol", true)), BOB.id());
        apply(snapshot(List.of(ALICE, BOB, carol, dave), ALICE.id()));
        assertThat(auto(initial, reviewed)).isZero();
        assertThat(facts.employees(context)).extracting(Employee::status).containsOnly("PENDING");
        assertThat(auto(facts.plan(context, first), reviewed)).isOne();
        assertThat(facts.employees(context)).filteredOn(e -> e.status().equals("SUSPENDED"))
                .extracting(Employee::label).containsExactly(ALICE.displayName());
        assertThat(facts.candidates(context)).extracting(c -> c.loginName()).containsExactlyInAnyOrder("bob", "carol", "dave");
    }

    @Test
    void firstLoginNeedsCurrentApprovalWhileOrdinaryGroupMovesAwaitReview() {
        fixture("grants");
        var snapshot = snapshot(List.of(ALICE, BOB), ALICE.id(), BOB.id());
        apply(snapshot);
        String mapping = mapping();
        review(mapping);
        assertThat(pending()).isEqualTo(2);
        apply(snapshot(List.of(ALICE, BOB), ALICE.id()));
        assertThat(pending()).isOne();
        apply(snapshot);
        String alice = activate(ALICE);
        String bob = activate(BOB);
        assertThat(access.findRole(team, alice)).contains(NamespaceRole.ADMIN);
        assertThat(access.findRole(team, bob)).isEmpty();
        apply(snapshot(List.of(ALICE, BOB), BOB.id()));
        assertThat(access.findRole(team, alice)).contains(NamespaceRole.ADMIN);
        assertThat(access.findRole(team, bob)).isEmpty();
        review(mapping);
        assertThat(access.findRole(team, alice)).isEmpty();
        assertThat(access.findRole(team, bob)).contains(NamespaceRole.ADMIN);
        long before = authority(bob);
        assertThat(auto(snapshot(List.of(ALICE, person("bob", true)), BOB.id()))).isOne();
        assertThat(authority(bob)).isGreaterThan(before);
        assertThat(access.findRole(team, bob)).isEmpty();
        apply(snapshot(List.of(ALICE, BOB), BOB.id()));
        assertThat(access.findRole(team, bob)).isEmpty();
        assertThat(facts.employees(context)).extracting(Employee::status).containsOnly("LINKED");
        review(mapping);
        assertThat(access.findRole(team, bob)).contains(NamespaceRole.ADMIN);
    }

    @Test
    void suspensionRequiresOwnershipAndCannotRestoreAnOldApprovalOrManualSuspension() {
        fixture("disable");
        var all = snapshot(List.of(ALICE, BOB), ALICE.id(), BOB.id());
        apply(all);
        String alice = activate(ALICE);
        String mapping = mapping();
        review(mapping);
        var disabled = snapshot(List.of(person("alice", true), person("bob", true), person("new", true)), ALICE.id(), BOB.id());
        Plan stale = facts.plan(context, disabled);
        db.update("""
                INSERT INTO organization_role_binding(id,organization_id,user_id,role,created_by)
                VALUES ('new-owner','disable',?,'ORG_OWNER',?)
                """, alice, actor);
        assertThatThrownBy(() -> apply(disabled, stale, selected(stale))).isInstanceOf(DomainConflictException.class);
        assertThat(facts.plan(context, disabled).changes()).extracting(Change::detail).contains("OWNER_PROTECTED", "DISABLED");
        assertThat(auto(snapshot(List.of(ALICE)))).isZero();
        assertThat(auto(disabled)).isOne();
        assertThat(access.findRole(team, alice)).contains(NamespaceRole.ADMIN);
        assertThat(facts.candidates(context)).isEmpty();
        assertThat(pending()).isZero();
        apply(all);
        assertThat(facts.candidates(context)).hasSize(1);
        String bob = activate(BOB);
        assertThat(access.findRole(team, bob)).isEmpty();
        db.update("UPDATE organization_membership SET status='SUSPENDED', authority_version=authority_version+1 WHERE user_id=?", bob);
        assertThat(facts.plan(context, all).changes()).extracting(Change::detail).containsExactly("MANUAL_SUSPENSION");
        db.update("UPDATE organization_membership SET status='DEPROVISIONED' WHERE user_id=?", bob);
        assertThat(facts.plan(context, all).changes()).extracting(Change::detail).containsExactly("DEPROVISIONED");
    }

    @Test
    void scimDepartureBetweenPreviewAndGrantCannotResurrectAnOldReference() {
        fixture("expiry");
        String user = existing(ALICE, "DIRECTORY");
        var all = snapshot(List.of(ALICE), ALICE.id());
        apply(all);
        String mapping = mapping();
        var preview = mappings.preview(context.organizationId(), mapping, actor, Map.of(), Set.of());
        db.update("UPDATE organization_membership SET status='SUSPENDED' WHERE user_id=?", user);
        db.update("UPDATE organization_membership SET status='ACTIVE' WHERE user_id=?", user);
        assertThat(facts.employees(context)).isEmpty();
        apply(all);
        assertThatThrownBy(() -> mappings.apply(context.organizationId(), mapping, preview.id(), actor, Map.of(), Set.of()))
                .isInstanceOf(DomainConflictException.class);
        assertThat(access.findRole(team, user)).isEmpty();
        review(mapping);
        db.update("UPDATE organization_membership SET status='DEPROVISIONED' WHERE user_id=?", user);
        assertThat(facts.employees(context)).isEmpty();
        assertThat(count("SELECT count(*) FROM organization_namespace_entitlement_grant WHERE organization_id=? AND status='ACTIVE'"))
                .isZero();
    }

    private static Person person(String name, boolean disabled) {
        return new Person("id-" + name, name, name, name + "@example.test", null, null, disabled);
    }

    private static Snapshot snapshot(List<Person> people, String... subjects) {
        return new Snapshot(people, List.of(new Group("engineering", "Engineering", List.of(subjects))), 0, 0);
    }

    private void fixture(String org) {
        actor = org + "-admin";
        context = new Context(org, org + "-directory", org + "-login", org, "ldap_entry_uuid", 1);
        db.update("INSERT INTO user_account(id,display_name) VALUES (?,?)", actor, actor);
        db.update("INSERT INTO organization(id,slug,display_name,created_by) VALUES (?,?,?,?)", org, org, org, actor);
        db.update("""
                INSERT INTO organization_membership(id,organization_id,user_id,status,source_type,source_id,activated_at)
                VALUES (?,?,?,'ACTIVE','MANUAL',?,now())
                """, actor, org, actor, actor);
        db.update("INSERT INTO organization_role_binding(id,organization_id,user_id,role,created_by) VALUES (?,?,?,'ORG_OWNER',?)",
                actor, org, actor, actor);
        db.update("""
                INSERT INTO login_connection(id, public_handle, organization_id, display_name, scope_type, status, adapter_key)
                VALUES (?,?,?,'Login','ORGANIZATION','ACTIVE','ldap')
                """, context.loginConnectionId(), context.loginConnectionId(), org);
        db.update("""
                INSERT INTO directory_connection(id,organization_id,protocol,status,secret_version,created_by)
                VALUES (?,?,'LDAP','ACTIVE',0,?)
                """, context.connectionId(), org, actor);
        var approval = profiles.approved(org, org);
        var config = new Config(org, org, BASE, "cn=reader," + BASE, "uid", "cn", "mail", null, null, "ou=groups," + BASE, "member");
        db.update("""
                INSERT INTO ldap_sync_source(organization_id,connection_id,authority,subject_type,login_connection_id,
                                             config,identity_hash,verified_hash)
                VALUES (?,?,?,?,?,CAST(? AS jsonb),?,?)
                """, org, context.connectionId(), org, context.subjectType(), context.loginConnectionId(), store.encode(config),
                profiles.identity(approval), profiles.digest(List.of(approval, config, 0L)));
        team = db.queryForObject("INSERT INTO namespace(slug,display_name,type,created_by) VALUES (?,?,'TEAM',?) RETURNING id",
                Long.class, "team-" + org, org, actor);
        db.update("INSERT INTO namespace_member(namespace_id,user_id,role) VALUES (?,?,'OWNER')", team, actor);
    }

    private String existing(Person person, String source) {
        String org = context.organizationId();
        String user = org + "-" + person.login();
        db.update("INSERT INTO user_account(id,display_name,email) VALUES (?,?,?)", user, user, org + person.email());
        db.update("""
                INSERT INTO organization_membership(id,organization_id,user_id,status,source_type,source_id,display_name,primary_email)
                VALUES (?,?,?,'ACTIVE',?,?,'Original',?)
                """, user, org, user, source, "scim:" + user, person.email());
        bind(person, user);
        return user;
    }

    private void bind(Person person, String user) {
        String org = context.organizationId();
        db.update("""
                INSERT INTO external_identity(id, organization_id, connection_id, issuer, subject_type, subject_value, user_id)
                VALUES (?,?,?,?,?,?,?)
                """, user, org, context.loginConnectionId(), "urn:skillhub:ldap:" + org, context.subjectType(), person.id(), user);
    }

    private String activate(Person person) {
        String user = context.organizationId() + "-" + person.login();
        String member = db.queryForObject("SELECT membership_id FROM ldap_sync_person WHERE connection_id=? AND subject=?",
                String.class, context.connectionId(), person.id());
        tx.executeWithoutResult(s -> {
            db.update("INSERT INTO user_account(id,display_name) VALUES (?,?)", user, user);
            events.publishEvent(new DirectoryMembershipBindingEvent(context.organizationId(), member, user));
            entities.find(OrganizationMembership.class, member).activate(user, Instant.now());
        });
        return user;
    }

    private String mapping() {
        return mappings.create(context.organizationId(), actor,
                new EntitlementMappingRequest(context.connectionId(), "engineering", team, NamespaceRole.ADMIN),
                Map.of(), Set.of()).id();
    }

    private void review(String mapping) {
        var run = mappings.preview(context.organizationId(), mapping, actor, Map.of(), Set.of());
        mappings.apply(context.organizationId(), mapping, run.id(), actor, Map.of(), Set.of());
    }

    private int pending() {
        return count("SELECT count(*) FROM organization_namespace_entitlement_approval WHERE organization_id=?");
    }

    private int count(String sql) { return db.queryForObject(sql, Integer.class, context.organizationId()); }
    private long authority(String user) {
        return db.queryForObject("SELECT authority_version FROM organization_membership WHERE user_id=?", Long.class, user);
    }

    private int auto(Snapshot snapshot) {
        return auto(facts.plan(context, snapshot), snapshot);
    }

    private int auto(Plan initial, Snapshot reviewed) {
        return tx.execute(s -> facts.autoSuspend(context, reviewed, initial, null));
    }

    private static Set<String> selected(Plan plan) {
        return plan.changes().stream().filter(Change::selectable).map(Change::id).collect(Collectors.toSet());
    }

    private void apply(Snapshot snapshot) {
        var plan = facts.plan(context, snapshot);
        apply(snapshot, plan, selected(plan));
    }

    private void apply(Snapshot snapshot, Plan plan, Set<String> ids) {
        tx.executeWithoutResult(s -> facts.apply(context, snapshot, plan, ids, actor));
    }
}
