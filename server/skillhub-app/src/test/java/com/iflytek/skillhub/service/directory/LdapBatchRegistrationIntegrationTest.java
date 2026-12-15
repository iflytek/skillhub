package com.iflytek.skillhub.service.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Person;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Snapshot;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.dto.LdapRegistrationConfirmRequest;
import com.iflytek.skillhub.dto.LdapRegistrationLookupRequest;
import com.iflytek.skillhub.dto.LdapSyncDtos.*;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.service.EnterpriseLdapAuthService;
import com.iflytek.skillhub.service.LdapRegistrationService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false",
        "skillhub.scheduling.enabled=false", "skillhub.identity.ldap-sync.enabled=true",
        "skillhub.identity.core.mode=ACTIVE", "skillhub.enterprise.secret-envelope.active-key-id=fixture",
        "skillhub.auth.enterprise.ldap.enabled=true", "skillhub.auth.enterprise.ldap.allowed-organizations=batch",
        "skillhub.enterprise.organization-allowlist=batch",
        "skillhub.auth.enterprise.ldap.approved-endpoints.corp[0]=ldaps://login.example.test",
        "skillhub.identity.ldap-sync.profiles.staff.organization-id=batch",
        "skillhub.identity.ldap-sync.profiles.staff.type=OPENLDAP",
        "skillhub.identity.ldap-sync.profiles.staff.authority=corp",
        "skillhub.identity.ldap-sync.profiles.staff.url=ldaps://sync.example.test",
        "skillhub.identity.ldap-sync.profiles.staff.base-dn=dc=example,dc=test",
        "skillhub.identity.ldap-sync.profiles.staff.login-connection-id=login"
})
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class LdapBatchRegistrationIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());
    private static final String ORG = "batch";
    private static final String ADMIN = "batch-admin";
    private static final LdapConnectionConfiguration LOGIN = new LdapConnectionConfiguration("corp",
            "ldaps://login.example.test", LdapDirectoryType.OPENLDAP, "dc=example,dc=test", "uid",
            "cn=login-reader,dc=example,dc=test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("skillhub.enterprise.secret-envelope.keys", () -> "fixture:" + Base64.getEncoder().encodeToString(new byte[32]));
    }

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired LdapBatchRegistration batches;
    @Autowired LdapSyncService sources;
    @Autowired LdapRegistrationService single;
    @Autowired EnterpriseLdapAuthService auth;
    @Autowired LoginConnectionSecretService secrets;
    @Autowired LoginConnectionRevisionRepository revisions;
    @Autowired StringRedisTemplate redis;
    @MockitoBean LdapDirectoryClient directory;
    @MockitoBean LdapSyncReader reader;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService search;
    private Context context;
    private final String prefix = UUID.randomUUID().toString().substring(0, 8);
    private final Map<String, Person> people = new ConcurrentHashMap<>();
    private final Map<String, String> tickets = new ConcurrentHashMap<>();

    @BeforeEach
    void setup() {
        var values = redis.opsForValue();
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(call -> tickets.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
        when(values.get(anyString())).thenAnswer(call -> tickets.get(call.getArgument(0, String.class)));
        when(values.getAndDelete(anyString())).thenAnswer(call -> tickets.remove(call.getArgument(0, String.class)));
        when(reader.lookup(any(), anyString(), eq("sample"))).thenReturn(new LdapDirectoryIdentity("sample", "sample", "Sample", null));
        people.put("sample", new Person("sample", "sample", "Sample", null, null, null, false));
        when(reader.read(any(), anyString())).thenAnswer(call -> new Snapshot(List.copyOf(people.values()), List.of(), 0, 0));
        when(directory.authenticate(eq(LOGIN), anyString(), anyString(), anyString())).thenAnswer(call -> identity(call.getArgument(2)));
        when(directory.lookup(eq(LOGIN), anyString(), anyString())).thenAnswer(call -> identity(call.getArgument(2)));
        doAnswer(call -> {
            Function<Function<String, LdapDirectoryIdentity>, ?> operation = call.getArgument(2);
            return operation.apply(this::identity);
        }).when(directory).withLoginLookup(eq(LOGIN), anyString(), any());
        if (db.queryForObject("SELECT count(*) FROM organization WHERE id=?", Integer.class, ORG) == 0) {
            db.update("INSERT INTO user_account(id,display_name) VALUES (?,?)", ADMIN, ADMIN);
            db.update("INSERT INTO organization(id,slug,display_name,created_by) VALUES (?,?,?,?)", ORG, ORG, ORG, ADMIN);
            db.update("""
                    INSERT INTO organization_membership(id, organization_id, user_id, status, source_type)
                    VALUES (?,?,?,'ACTIVE','MANUAL')
                    """, ADMIN, ORG, ADMIN);
            for (String role : List.of("IDENTITY_ADMIN", "LOGIN_SECRET_ADMIN")) {
                db.update("INSERT INTO organization_role_binding(id,organization_id,user_id,role,created_by) VALUES (?,?,?,?,?)",
                        role, ORG, ADMIN, role, ADMIN);
            }
            db.update("""
                    INSERT INTO login_connection(id,public_handle,organization_id,scope_type,display_name,adapter_key)
                    VALUES ('login','ldap-staff',?,'ORGANIZATION','Employee login','ldap')
                    """, ORG);
            activate(1);
            var source = sources.create(ORG, ADMIN, new Config("staff", "Staff", LOGIN.baseDn(),
                    "cn=reader,dc=example,dc=test", "uid", "cn", "mail", null, null, null, null));
            var scope = new Scope(ORG, source.id());
            sources.rotate(scope, ADMIN, 1, new Secret("directory-fixture"));
            sources.check(scope, ADMIN, 2, new Check("sample"));
            sources.activate(scope, ADMIN, 3);
        }
        String source = db.queryForObject("SELECT connection_id FROM ldap_sync_source WHERE organization_id=?", String.class, ORG);
        context = sources.context(ORG, source, ADMIN);
    }

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    private void activate(long revision) {
        tx.executeWithoutResult(status -> {
            var now = Instant.now();
            var version = secrets.writeLdap(ORG, "login", ADMIN, new byte[] {1, 2, 3}, now);
            var active = revisions.saveAndFlush(LoginConnectionRevision.createLdap("login", revision, LOGIN, version, ADMIN, now));
            db.update("UPDATE login_connection SET status='ACTIVE',active_revision_id=? WHERE id='login'", active.getId());
        });
    }

    private String member(String suffix) {
        String id = prefix + suffix;
        String subject = UUID.randomUUID().toString();
        people.put(id, new Person(subject, id, id, id + "@example.test", null, null, false));
        db.update("""
                INSERT INTO organization_membership(id,organization_id,status,source_type,source_id,source_user_name,display_name)
                VALUES (?,?,'PROVISIONED','DIRECTORY',?,?,?)
                """, id, ORG, context.connectionId() + ":" + subject, id, id);
        db.update("""
                INSERT INTO ldap_sync_person(organization_id,connection_id,subject,membership_id,login_name,managed,contact_email)
                VALUES (?,?,?,?,?,true,?)
                """, ORG, context.connectionId(), subject, id, id, people.get(id).email());
        return id;
    }

    private LdapDirectoryIdentity identity(String login) {
        if (login.endsWith("ambiguous")) throw new LdapDirectoryException(LdapDirectoryException.Reason.AMBIGUOUS_IDENTITY);
        if (login.endsWith("missing")) throw new LdapDirectoryException(LdapDirectoryException.Reason.INVALID_CREDENTIALS);
        Person person = people.get(login);
        return new LdapDirectoryIdentity(person.id(), login, login, person.email());
    }

    private String status(String member) {
        return db.queryForObject("SELECT status FROM preprovisioned_login_subject WHERE membership_id=?", String.class, member);
    }

    private Batch register(String id) {
        return batches.confirm(context, batches.check(context, List.of(id), ADMIN).id(), ADMIN);
    }

    @Test
    void confirmsOnlyReviewedPeopleAcrossPagesAndReplaysTheResult() {
        var ids = IntStream.range(0, 300).mapToObj(n -> member("employee" + n)).toList();
        register(ids.getFirst());
        db.update("UPDATE organization_membership SET status='SUSPENDED' WHERE id=?", ids.get(1));
        var chosen = new java.util.ArrayList<>(ids);
        chosen.add(member("missing"));
        chosen.add(member("ambiguous"));
        chosen.add("another-tenant");
        var checked = batches.check(context, chosen, ADMIN);
        assertThat(checked.rows()).extracting(BatchRow::status).contains("REGISTERED", "SUSPENDED", "NO_MATCH", "AMBIGUOUS", "INELIGIBLE");
        assertThat(checked.rows().stream().filter(row -> "READY".equals(row.status()))).hasSize(298);
        String later = member("added-later");
        var done = batches.confirm(context, checked.id(), ADMIN);
        assertThat(done.applied()).isTrue();
        assertThat(batches.confirm(context, checked.id(), ADMIN)).isEqualTo(done);
        assertThat(db.queryForObject("SELECT count(*) FROM preprovisioned_login_subject WHERE batch_id=?", Integer.class, done.id())).isEqualTo(298);
        assertThat(db.queryForList("SELECT id FROM preprovisioned_login_subject WHERE membership_id=?", String.class, later)).isEmpty();
        assertThat(db.queryForObject("SELECT count(*) FROM audit_log WHERE detail_json->>'batchId'=?", Integer.class, done.id())).isEqualTo(298);
        assertThat(db.queryForObject("SELECT count(*) FROM organization_membership WHERE id LIKE ? AND user_id IS NOT NULL",
                Integer.class, prefix + "%")).isZero();
    }

    @Test
    void staleBatchConflictsWithoutPartialWritesAndLostAuthorityCannotReplay() {
        String one = member("one");
        String two = member("two");
        var checked = batches.check(context, List.of(one, two), ADMIN);
        db.update("UPDATE organization_membership SET version=version+1 WHERE id=?", two);
        assertThatThrownBy(() -> batches.confirm(context, checked.id(), ADMIN)).isInstanceOf(DomainConflictException.class);
        var fresh = batches.check(context, List.of(one, two), ADMIN);
        activate(2);
        assertThatThrownBy(() -> batches.confirm(context, fresh.id(), ADMIN)).isInstanceOf(DomainConflictException.class);
        var expired = batches.check(context, List.of(one, two), ADMIN);
        db.update("UPDATE ldap_sync_batch SET expires_at=now() WHERE id=?", expired.id());
        assertThatThrownBy(() -> batches.confirm(context, expired.id(), ADMIN)).isInstanceOf(DomainConflictException.class);
        assertThat(db.queryForObject("SELECT count(*) FROM preprovisioned_login_subject WHERE membership_id IN (?,?)",
                Integer.class, one, two)).isZero();
        var completed = register(one);
        assertThatThrownBy(() -> batches.confirm(context, completed.id(), "outsider")).isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    void singleRegistrationDuringNetworkReadWinsAndBlocksEntireBatch() throws Exception {
        var one = member("one");
        var two = member("two");
        var checked = batches.check(context, List.of(one, two), ADMIN);
        var attempt = single.lookup(ORG, "login", ADMIN, new LdapRegistrationLookupRequest(two, two));
        var arrived = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        doAnswer(call -> {
            Function<Function<String, LdapDirectoryIdentity>, ?> operation = call.getArgument(2);
            var result = operation.apply(this::identity);
            arrived.countDown();
            assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
            return result;
        }).when(directory).withLoginLookup(eq(LOGIN), anyString(), any());
        try (var workers = Executors.newSingleThreadExecutor()) {
            var confirm = workers.submit(() -> batches.confirm(context, checked.id(), ADMIN));
            try {
                assertThat(arrived.await(10, TimeUnit.SECONDS)).isTrue();
                single.confirm(ORG, "login", ADMIN, new LdapRegistrationConfirmRequest(attempt.attempt()));
            } finally {
                resume.countDown();
            }
            assertThatThrownBy(() -> confirm.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(DomainConflictException.class);
        }
        assertThat(status(two)).isEqualTo("ACTIVE");
        assertThat(db.queryForList("SELECT id FROM preprovisioned_login_subject WHERE membership_id=?", String.class, one)).isEmpty();
    }

    private String begin(String employee, MockHttpServletRequest browser) {
        String path = auth.login("ldap-staff", employee, "fixture", "/dashboard", null, browser);
        assertThat(path).startsWith("/login/organization-confirmation?attempt=d");
        return path.substring(path.indexOf('=') + 1);
    }

    @Test
    void suspensionRequiresFreshRegistrationAndFreshAuthenticationAndClaimsOnlyOnce() {
        String employee = member("newcomer");
        register(employee);
        var browser = new MockHttpServletRequest();
        var old = begin(employee, browser);
        assertThat(browser.getSession().getAttribute("platformPrincipal")).isNull();
        tx.executeWithoutResult(status -> {
            batches.invalidate(ORG, employee);
            db.update("UPDATE organization_membership SET status='SUSPENDED',version=version+1 WHERE id=?", employee);
        });
        assertThat(status(employee)).isEqualTo("REVOKED");
        db.update("UPDATE organization_membership SET status='PROVISIONED',version=version+1 WHERE id=?", employee);
        register(employee);
        assertThat(db.queryForObject("SELECT admission_generation FROM preprovisioned_login_subject WHERE membership_id=?",
                Long.class, employee)).isEqualTo(2L);
        assertThatThrownBy(() -> auth.confirm(old, browser)).isInstanceOf(DomainBadRequestException.class);
        assertThat(auth.cancel(begin(employee, browser), browser)).isEqualTo("/login");
        assertThat(status(employee)).isEqualTo("ACTIVE");
        var other = new MockHttpServletRequest();
        var competing = begin(employee, other);
        var current = begin(employee, browser);
        assertThat(auth.confirmation(current, browser).accountName()).isEqualTo(employee);
        assertThat(auth.confirm(current, browser)).isEqualTo("/dashboard");
        String account = ((PlatformPrincipal) browser.getSession().getAttribute("platformPrincipal")).userId();
        assertThatThrownBy(() -> auth.confirm(competing, other)).isInstanceOf(DomainBadRequestException.class);
        assertThat(status(employee)).isEqualTo("CONSUMED");
        assertThat(db.queryForObject("SELECT user_id FROM organization_membership WHERE id=?", String.class, employee)).isEqualTo(account);
        SecurityContextHolder.clearContext();
        var repeat = new MockHttpServletRequest();
        assertThat(auth.login("ldap-staff", employee, "fixture", "/dashboard", null, repeat)).isEqualTo("/dashboard");
        assertThat(((PlatformPrincipal) repeat.getSession().getAttribute("platformPrincipal")).userId()).isEqualTo(account);
        assertThat(db.queryForList("SELECT user_id FROM external_identity WHERE connection_id='login' AND subject_value=?",
                String.class, people.get(employee).id())).containsExactly(account);
    }

    @Test
    void manualWithdrawalAndRemovedPairCannotBeReopenedBySuspensionOrOldTicket() {
        var employee = member("withdrawn");
        register(employee);
        String id = db.queryForObject("SELECT id FROM preprovisioned_login_subject WHERE membership_id=?", String.class, employee);
        var browser = new MockHttpServletRequest();
        var proof = begin(employee, browser);
        single.revoke(ORG, "login", ADMIN, id);
        tx.executeWithoutResult(status -> batches.invalidate(ORG, employee));
        assertThat(batches.check(context, List.of(employee), ADMIN).rows().getFirst().status()).isEqualTo("REVOKED");
        assertThatThrownBy(() -> auth.confirm(proof, browser)).isInstanceOf(DomainBadRequestException.class);
        var second = member("pair");
        register(second);
        var next = begin(second, browser);
        db.update("UPDATE ldap_sync_source SET login_connection_id=NULL WHERE organization_id=?", ORG);
        db.update("UPDATE ldap_sync_source SET login_connection_id='login' WHERE organization_id=?", ORG);
        assertThat(status(second)).isEqualTo("REVOKED");
        assertThatThrownBy(() -> auth.confirm(next, browser)).isInstanceOf(DomainBadRequestException.class);
    }
}
