package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.LoginConnectionResponse;
import com.iflytek.skillhub.dto.SamlLoginConnection;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false",
        "skillhub.identity.core.mode=ACTIVE", "skillhub.enterprise.organization-allowlist=saml-control,saml-race,saml-key,saml-trial-lock",
        "skillhub.auth.enterprise.saml.enabled=true", "skillhub.auth.enterprise.saml.allowed-organizations=saml-control,saml-race,saml-key,saml-trial-lock",
        "server.servlet.session.cookie.secure=true",
        "skillhub.auth.enterprise.saml.public-base-url=https://registry.example.test/registry",
        "skillhub.auth.enterprise.saml.approved-endpoints=https://idp.example.test/sso",
        "skillhub.enterprise.secret-envelope.active-key-id=fixture"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class SamlConnectionManagementIntegrationTest {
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
        registry.add("skillhub.enterprise.secret-envelope.keys", () -> "fixture:" + Base64.getEncoder().encodeToString(new byte[32]));
    }

    @Autowired SamlConnectionManagementService admin;
    @Autowired EnterpriseConnectionAppService connections;
    @Autowired EnterpriseSamlConnectionService runtime;
    @Autowired EnterpriseSamlTrust trust;
    @Autowired LoginConnectionRepository connectionRows;
    @Autowired SamlProtocolClient protocol;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transaction;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoSpyBean AuditLogService audit;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService search;

    @Test
    void rolloverPreservesLiveRevisionRequiresNewTrialAndCannotRestoreRevokedTrust() throws Exception {
        String org = "saml-control";
        String actor = seed(org);
        String outsider = seed("saml-other");
        var principal = new PlatformPrincipal(actor, actor, actor + "@example.test", "", "github", Set.of());
        var auth = authentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        String route = "/api/v1/organizations/" + org + "/login-connections";
        mvc.perform(post(route + "/saml").with(auth).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("""
                {"displayName":"Company SSO","samlAcsUrl":"https://unapproved.example.test/acs"}
                """)).andExpect(status().isBadRequest());
        var response = mvc.perform(post(route + "/saml").with(auth).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"displayName":"Company SSO"}
                        """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.protocol").value("SAML"))
                .andExpect(jsonPath("$.data.status").value("DRAFT")).andReturn().getResponse();
        String id = mapper.readTree(response.getContentAsByteArray()).path("data").path("id").asText();
        var skeleton = connections.get(org, id, actor);
        mvc.perform(get(route + "/" + id + "/saml-metadata").with(auth)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        assertThat(skeleton.samlAcsUrl()).startsWith("https://registry.example.test/registry/api/v1/auth/enterprise/saml/");
        assertThat(admin.metadata(org, id, actor)).contains(skeleton.samlSpEntityId(), skeleton.samlAcsUrl());
        assertThatThrownBy(() -> runtime.requireActive(org, id)).isInstanceOf(DomainNotFoundException.class);
        assertThatThrownBy(() -> admin.metadata(org, id, outsider)).isInstanceOf(DomainForbiddenException.class);
        assertThatThrownBy(() -> admin.metadata("saml-other", id, outsider)).isInstanceOf(DomainNotFoundException.class);

        var firstKey = protocol.generateSigningKey();
        var secondKey = protocol.generateSigningKey();
        String firstCert = firstKey.certificate();
        String firstFingerprint = protocol.describeCertificate(firstCert).fingerprint();
        String secondFingerprint = protocol.describeCertificate(secondKey.certificate()).fingerprint();
        var metadata = xml(firstCert);
        assertThatThrownBy(() -> admin.preview(org, id, actor, new SamlLoginConnection.Metadata("<invalid/>")))
                .isInstanceOf(DomainBadRequestException.class);
        var configured = admin.revise(org, id, actor, revision(skeleton, metadata, List.of(firstFingerprint)));
        var trial = runtime.requireTrial(org, id, configured.latestRevision().id(), actor);
        assertThatThrownBy(() -> connections.testRevision(org, id, trial.revisionId(), actor)).isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> connections.activate(org, id, trial.revisionId(), actor)).isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> runtime.requireTrial(org, id, trial.revisionId(), outsider)).isInstanceOf(DomainForbiddenException.class);
        // The browser service calls this internal confirmation only after its separately tested verified round trip.
        runtime.recordSuccessfulTrial(trial, actor, "em…42");
        var firstActive = connections.activate(org, id, trial.revisionId(), actor);
        assertThat(firstActive.health().maskedSubject()).isEqualTo("em…42");
        assertThat(admin.metadata(org, id, actor)).doesNotContain(runtime.signingKey(trial));
        assertThatThrownBy(() -> admin.revise(org, id, actor, revision(configured, metadata.replace("urn:fixture:company", "urn:fixture:other"),
                List.of(firstFingerprint)))).isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> admin.revise(org, id, actor, new SamlLoginConnection.Revision(trial.revisionId(), metadata,
                "employeeNumber", List.of(firstFingerprint), true))).isInstanceOf(DomainConflictException.class);

        var overlap = admin.revise(org, id, actor, revision(configured, xml(secondKey.certificate()), List.of(firstFingerprint, secondFingerprint)));
        assertThatThrownBy(() -> runtime.recordSuccessfulTrial(trial, actor, "em…42")).isInstanceOf(DomainConflictException.class);
        var rotated = admin.rotate(org, id, actor, new SamlLoginConnection.Rotate(overlap.latestRevision().id()));
        var rotatedTrial = runtime.requireTrial(org, id, rotated.latestRevision().id(), actor);
        assertThat(admin.metadata(org, id, actor)).contains(trial.configuration().spCertificate(), rotatedTrial.configuration().spCertificate());
        assertThat(runtime.requireActive(org, id)).isEqualTo(trial);
        assertThatThrownBy(() -> connections.activate(org, id, rotatedTrial.revisionId(), actor)).isInstanceOf(DomainConflictException.class);
        runtime.recordSuccessfulTrial(rotatedTrial, actor, "em…42");
        doThrow(new IllegalStateException("audit unavailable")).doCallRealMethod().when(audit).recordOrganizationLoginConnection(
                eq(actor), eq("LOGIN_CONNECTION_ACTIVATED"), eq(org), eq(id), any(), anyBoolean(), anyString());
        assertThatThrownBy(() -> connections.activate(org, id, rotatedTrial.revisionId(), actor)).isInstanceOf(IllegalStateException.class);
        assertThat(runtime.requireActive(org, id)).isEqualTo(trial);
        connections.activate(org, id, rotatedTrial.revisionId(), actor);
        assertThat(runtime.requireActive(org, id).configuration().idpCertificates()).containsExactly(firstCert, secondKey.certificate());

        var recovery = admin.rollback(org, id, actor, new SamlLoginConnection.Rollback(rotatedTrial.revisionId(), trial.revisionId()));
        assertThatThrownBy(() -> connections.activate(org, id, recovery.latestRevision().id(), actor)).isInstanceOf(DomainConflictException.class);
        String revokedSp = configured.latestRevision().samlConfiguration().spCertificate().fingerprint();
        admin.revoke(org, id, actor, new SamlLoginConnection.Revoke(revokedSp, true));
        assertThat(admin.metadata(org, id, actor)).contains(rotatedTrial.configuration().spCertificate()).doesNotContain(trial.configuration().spCertificate());
        assertThatThrownBy(() -> runtime.requireTrial(org, id, recovery.latestRevision().id(), actor)).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> admin.rollback(org, id, actor, new SamlLoginConnection.Rollback(recovery.latestRevision().id(), trial.revisionId())))
                .isInstanceOf(DomainBadRequestException.class);
        admin.revoke(org, id, actor, new SamlLoginConnection.Revoke(firstFingerprint, true));
        var remaining = runtime.requireActive(org, id);
        assertThat(remaining.configuration().idpCertificates()).containsExactly(secondKey.certificate());
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> runtime.lockCurrent(rotatedTrial))).isInstanceOf(DomainNotFoundException.class);
        connections.suspend(org, id, actor);
        assertThatThrownBy(() -> runtime.requireActive(org, id)).isInstanceOf(DomainNotFoundException.class);
        connections.resume(org, id, rotatedTrial.revisionId(), actor);
        assertThat(runtime.requireActive(org, id).revokedAt()).isAfter(remaining.revokedAt());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_identity WHERE connection_id = ?", Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organization_membership WHERE organization_id = ?", Long.class, org)).isOne();
    }

    @Test
    void concurrentAdministratorsStageAndPublishOneRevision() throws Exception {
        String org = "saml-race";
        String actor = seed(org);
        var draft = admin.create(org, actor, new SamlLoginConnection.Create("Race fixture"));
        String der = protocol.generateSigningKey().certificate();
        var input = revision(draft, xml(der), List.of(protocol.describeCertificate(der).fingerprint()));
        race(() -> admin.revise(org, draft.id(), actor, input));
        var revision = connections.get(org, draft.id(), actor).latestRevision();
        assertThat(revision.revision()).isEqualTo(2);
        assertThatThrownBy(() -> runtime.requireActive(org, draft.id())).isInstanceOf(DomainNotFoundException.class);
        var trial = runtime.requireTrial(org, draft.id(), revision.id(), actor);
        runtime.recordSuccessfulTrial(trial, actor, "••••42");
        race(() -> connections.activate(org, draft.id(), revision.id(), actor));
        assertThat(runtime.requireActive(org, draft.id()).revisionId()).isEqualTo(revision.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE target_ref = ? AND action = 'LOGIN_CONNECTION_ACTIVATED'",
                Long.class, draft.id())).isOne();
    }

    @Test
    void revokingAHistoricalCertificateDeniesOtherCertificatesWithTheSameSigningKey() throws Exception {
        String org = "saml-key";
        String actor = seed(org);
        var keys = protocol.generateSigningKey();
        var first = protocol.describeCertificate(keys.certificate());
        var renewed = protocol.describeCertificate(reissue(keys.privateKeyPkcs8(), keys.certificate()));
        assertThat(renewed.fingerprint()).isNotEqualTo(first.fingerprint());
        assertThat(renewed.publicKeyFingerprint()).isEqualTo(first.publicKeyFingerprint());
        var draft = admin.create(org, actor, new SamlLoginConnection.Create("Key renewal"));
        String id = draft.id();
        var configured = admin.revise(org, id, actor, revision(draft, xml(first.base64Der()), List.of(first.fingerprint())));
        var replacement = admin.revise(org, id, actor, revision(configured, xml(renewed.base64Der()), List.of(renewed.fingerprint())));
        var trial = runtime.requireTrial(org, id, replacement.latestRevision().id(), actor);
        runtime.recordSuccessfulTrial(trial, actor, "••••12");
        connections.activate(org, id, trial.revisionId(), actor);

        var denied = admin.revoke(org, id, actor, new SamlLoginConnection.Revoke(first.fingerprint(), true));
        var activeCert = denied.activeRevision().samlConfiguration().idpCertificates().getFirst();
        assertThat(activeCert.fingerprint()).isEqualTo(renewed.fingerprint());
        assertThat(activeCert.revoked()).isTrue();
        assertThatThrownBy(() -> runtime.requireActive(org, id)).isInstanceOf(DomainNotFoundException.class);
        var preview = admin.preview(org, id, actor, new SamlLoginConnection.Metadata(xml(renewed.base64Der())));
        assertThat(preview.idpCertificates().getFirst().revoked()).isTrue();
        assertThatThrownBy(() -> admin.revise(org, id, actor, revision(replacement, xml(renewed.base64Der()), List.of(renewed.fingerprint()))))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> admin.revoke(org, id, actor, new SamlLoginConnection.Revoke("A".repeat(64), true)))
                .isInstanceOf(DomainBadRequestException.class);
        admin.revoke(org, id, actor, new SamlLoginConnection.Revoke(renewed.fingerprint(), true));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saml_certificate_revocation WHERE connection_id = ?", Long.class, id)).isOne();

        // Another connection may independently approve the same IdP key, and its own SP key can be re-certified.
        var other = admin.create(org, actor, new SamlLoginConnection.Create("Independent renewal"));
        var second = admin.revise(org, other.id(), actor, revision(other, xml(renewed.base64Der()), List.of(renewed.fingerprint())));
        var snapshot = runtime.requireTrial(org, other.id(), second.latestRevision().id(), actor);
        String reissuedSp = reissue(runtime.signingKey(snapshot), snapshot.configuration().spCertificate());
        var configuration = snapshot.configuration().withSpCertificate(reissuedSp);
        var connection = connectionRows.findById(other.id()).orElseThrow();
        assertThat(trust.usable(connection, configuration, true)).isEqualTo(configuration);
        String oldSpFingerprint = second.latestRevision().samlConfiguration().spCertificate().fingerprint();
        admin.revoke(org, other.id(), actor, new SamlLoginConnection.Revoke(oldSpFingerprint, true));
        var summary = trust.describe(configuration, trust.revoked(org, other.id()));
        assertThat(summary.spCertificate().revoked()).isTrue();
        assertThat(summary.spCertificate().fingerprint()).isNotEqualTo(oldSpFingerprint);
        assertThatThrownBy(() -> trust.usable(connection, configuration, true)).isInstanceOf(DomainBadRequestException.class);
    }

    private static String reissue(String encodedKey, String encodedCertificate) throws Exception {
        var original = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(
                new ByteArrayInputStream(Base64.getDecoder().decode(encodedCertificate)));
        var key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encodedKey)));
        var name = new X500Name("CN=Renewed signing certificate");
        var now = Instant.now();
        var renewal = new JcaX509v3CertificateBuilder(name, original.getSerialNumber().add(BigInteger.ONE),
                Date.from(now.minusSeconds(60)), Date.from(now.plusSeconds(86400)), name, original.getPublicKey());
        return Base64.getEncoder().encodeToString(renewal.build(new JcaContentSignerBuilder("SHA256withRSA").build(key)).getEncoded());
    }

    @Test
    void trialCommitSerializesWithDirectorySuspensionOfTheInitiatingAdministrator() throws Exception {
        String org = "saml-trial-lock";
        String actor = seed(org);
        var draft = admin.create(org, actor, new SamlLoginConnection.Create("Directory revocation"));
        var idp = protocol.describeCertificate(protocol.generateSigningKey().certificate());
        var configured = admin.revise(org, draft.id(), actor, revision(draft, xml(idp.base64Der()), List.of(idp.fingerprint())));
        var expected = runtime.requireTrial(org, draft.id(), configured.latestRevision().id(), actor);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var attempted = transaction.execute(tx -> {
                int writer = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                jdbc.queryForObject("SELECT id FROM organization_membership WHERE organization_id = ? AND user_id = ? FOR UPDATE",
                        String.class, org, actor);
                var waiter = new CompletableFuture<Integer>();
                var future = executor.submit(() -> transaction.executeWithoutResult(inner -> {
                    waiter.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    runtime.recordSuccessfulTrial(expected, actor, "••••12");
                }));
                awaitDatabaseLock(writer, waiter);
                setMembershipStatus(org, actor, "SUSPENDED");
                return future;
            });
            assertThatThrownBy(() -> attempted.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasRootCauseInstanceOf(DomainForbiddenException.class);
            assertThat(jdbc.queryForObject("SELECT last_tested_revision_id FROM login_connection WHERE id = ?", String.class, draft.id())).isNull();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'SAML_TRIAL_COMPLETED' AND target_ref = ?",
                    Long.class, draft.id())).isZero();

            setMembershipStatus(org, actor, "ACTIVE");
            var suspension = transaction.execute(tx -> {
                int approver = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                runtime.recordSuccessfulTrial(expected, actor, "••••12");
                var waiter = new CompletableFuture<Integer>();
                var future = executor.submit(() -> transaction.executeWithoutResult(inner -> {
                    waiter.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    setMembershipStatus(org, actor, "SUSPENDED");
                }));
                awaitDatabaseLock(approver, waiter);
                return future;
            });
            suspension.get(10, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT last_tested_revision_id FROM login_connection WHERE id = ?", String.class, draft.id()))
                    .isEqualTo(expected.revisionId());
            assertThatThrownBy(() -> connections.activate(org, draft.id(), expected.revisionId(), actor)).isInstanceOf(DomainForbiddenException.class);
        }
    }

    private void awaitDatabaseLock(int holder, CompletableFuture<Integer> waiter) {
        await().atMost(Duration.ofSeconds(10)).until(() -> waiter.isDone() && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, holder, waiter.join())));
    }

    private void setMembershipStatus(String org, String actor, String status) {
        jdbc.update("""
                UPDATE organization_membership SET status = ?, authority_version = authority_version + 1, version = version + 1
                WHERE organization_id = ? AND user_id = ?
                """, status, org, actor);
    }

    private static void race(Runnable action) throws Exception {
        var ready = new CountDownLatch(2);
        Callable<Boolean> stage = () -> {
            ready.countDown();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            try {
                action.run();
                return true;
            } catch (DomainConflictException stale) {
                return false;
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(stage);
            var b = pool.submit(stage);
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
    }

    private String seed(String org) {
        String actor = org + "-admin";
        jdbc.update("INSERT INTO user_account(id, display_name) VALUES (?, ?)", actor, actor);
        jdbc.update("INSERT INTO organization(id, slug, display_name, created_by) VALUES (?, ?, ?, ?)", org, org, org, actor);
        jdbc.update("INSERT INTO organization_membership(id, organization_id, user_id, status, source_type) VALUES (?, ?, ?, 'ACTIVE', 'MANUAL')",
                org + "-member", org, actor);
        for (String role : List.of("IDENTITY_ADMIN", "LOGIN_SECRET_ADMIN")) {
            jdbc.update("INSERT INTO organization_role_binding(id, organization_id, user_id, role, created_by) VALUES (?, ?, ?, ?, ?)",
                    org + role, org, actor, role, actor);
        }
        return actor;
    }

    private static SamlLoginConnection.Revision revision(LoginConnectionResponse previous, String xml, List<String> fingerprints) {
        return new SamlLoginConnection.Revision(previous.latestRevision().id(), xml, null, fingerprints, true);
    }

    private static String xml(String certificate) {
        return """
                <EntityDescriptor xmlns="urn:oasis:names:tc:SAML:2.0:metadata" entityID="urn:fixture:company">
                  <IDPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol">
                    <KeyDescriptor use="signing"><KeyInfo xmlns="http://www.w3.org/2000/09/xmldsig#"><X509Data>
                      <X509Certificate>%s</X509Certificate></X509Data></KeyInfo></KeyDescriptor>
                    <SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="https://idp.example.test/sso"/>
                  </IDPSSODescriptor>
                </EntityDescriptor>
                """.formatted(certificate);
    }
}
