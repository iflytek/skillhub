package com.iflytek.skillhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolClient;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.oidc.EnterpriseOidcProperties;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionProbe;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretService;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentity;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubject;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.config.IdentityCoreProperties;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationPolicySettings;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationStage;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.federation.core.VerifiedEmail;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.DirectoryConnection;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationDomain;
import com.iflytek.skillhub.domain.organization.OrganizationDomainVerificationMethod;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationRoleBinding;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserStatus;
import com.iflytek.skillhub.dto.ScimUserRequest;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.service.DirectoryScimAppService;
import com.iflytek.skillhub.service.EnterpriseCasConnectionService;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore;
import com.iflytek.skillhub.service.OidcPreauthorizationService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false",
        "skillhub.bootstrap.admin.enabled=false",
        "skillhub.enterprise.oidc.enabled=true",
        "skillhub.enterprise.oidc-login-enabled=true",
        "skillhub.enterprise.oidc-callback-base-uri=https://registry.example.test",
        "skillhub.identity.core.mode=ACTIVE",
        "skillhub.identity.directory.enabled=true",
        "skillhub.identity.directory.groups-enabled=true",
        "skillhub.enterprise.secret-envelope.active-key-id=fixture"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class EnterpriseConnectionControllerIntegrationTest {
    private static final String FAKE_CREDENTIAL = "fixture-oidc-credential";
    private static final String CONNECTION_CONFIG = """
            {"displayName":"Company login","issuer":"https://idp.example.com","clientId":"skillhub"}
            """;

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        // Dedicated test key, deterministic and never used by a running deployment.
        registry.add("skillhub.enterprise.secret-envelope.keys",
                () -> "fixture:" + Base64.getEncoder().encodeToString(new byte[32]));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transaction;
    @Autowired OrganizationRepository organizations;
    @Autowired OrganizationMembershipRepository memberships;
    @Autowired LoginConnectionRepository connections;
    @Autowired EnterpriseOidcProperties settings;
    @Autowired LdapAccessProperties ldapSettings;
    @Autowired CasAccessProperties casSettings;
    @Autowired SamlAccessProperties samlSettings;
    @Autowired SamlProtocolClient samlProtocol;
    @Autowired LoginConnectionSecretService loginSecrets;
    @Autowired EnterpriseCasConnectionService casConnections;
    @MockitoSpyBean LoginConnectionSecretReader secretReader;
    @Autowired DirectoryProvisioningProperties directory;
    @Autowired EnterpriseIdentityRolloutProperties rollout;
    @Autowired IdentityCoreProperties core;
    @Autowired DirectoryScimAppService scim;
    @Autowired EnterpriseIdentityAssociationService associations;
    @Autowired OidcPreauthorizationService preauthorizations;
    @Autowired DirectoryGroupRepository groups;
    @MockitoBean EnterpriseLoginConfirmationStore confirmations;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService searchRebuild;
    @MockitoBean OidcConnectionProbe probe;
    @MockitoBean LdapDirectoryClient ldapClient;
    @MockitoBean CasProtocolClient casClient;
    @MockitoSpyBean AuditLogService audit;

    @Test
    void managesApprovedCasRevisionsWithoutSecretsAndInvalidatesOldSnapshotsOnResume() throws Exception {
        Tenant tenant = tenant();
        Tenant outsider = tenant();
        String authority = "corporate";
        String endpoint = "https://cas.example.test/first";
        String replacement = "https://cas.example.test/second";
        String publicBase = "https://registry.example.test/skillhub";
        var configuration = mapper.createObjectNode().put("authority", authority).put("serverUrl", endpoint)
                .put("version", "CAS_3_0");
        var body = mapper.createObjectNode().put("displayName", "Corporate CAS");
        body.set("configuration", configuration);
        String create = tenant.base() + "/cas";
        String management = tenant.base() + "/management";
        mvc.perform(get(management).with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.casEnabled").value(false));
        submit(tenant.identity(), create, body.toString()).andExpect(status().isNotFound());

        casSettings.setEnabled(true);
        casSettings.setAllowedOrganizations(Set.of(organizations.findById(tenant.id()).orElseThrow().getSlug()));
        casSettings.setApprovedEndpoints(Map.of(authority, Set.of(endpoint, replacement), "other", Set.of(endpoint)));
        casSettings.setPublicBaseUrl(publicBase);
        var previousRollout = rollout.getOrganizationAllowlist();
        var previousCoreMode = core.getMode();
        rollout.setOrganizationAllowlist(Set.of(tenant.id()));
        core.setMode(IdentityCoreMode.ACTIVE);
        try {
            mvc.perform(get(management).with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.casEnabled").value(true));
            submit(outsider.identity(), outsider.base() + "/cas", body.toString()).andExpect(status().isNotFound());
            submit(outsider.identity(), create, body.toString()).andExpect(status().isForbidden());
            configuration.put("serverUrl", endpoint + "-unapproved");
            submit(tenant.identity(), create, body.toString()).andExpect(status().isBadRequest());
            configuration.put("serverUrl", endpoint);
            configuration.put("callbackUrl", "https://untrusted.example.test/callback");
            submit(tenant.identity(), create, body.toString()).andExpect(status().isBadRequest());
            configuration.remove("callbackUrl");

            var draft = data(submit(tenant.identity(), create, body.toString())
                    .andExpect(jsonPath("$.data.protocol").value("CAS"))
                    .andExpect(jsonPath("$.data.latestRevision.secretConfigured").value(false))
                    .andExpect(jsonPath("$.data.latestRevision.casConfiguration.serverUrl").value(endpoint)));
            String connectionId = draft.path("id").asText();
            String path = tenant.base() + "/" + connectionId;
            String first = latestId(draft);
            String callback = publicBase + "/api/v1/auth/enterprise/cas/"
                    + connections.findById(connectionId).orElseThrow().getPublicHandle() + "/callback";
            assertThat(draft.path("casCallbackUrl").asText()).isEqualTo(callback);
            assertThatThrownBy(() -> casConnections.requireActive(tenant.id(), connectionId))
                    .isInstanceOf(DomainNotFoundException.class);
            mvc.perform(get(path + "/cas-revisions").with(authentication(auth(outsider.identity()))))
                    .andExpect(status().isForbidden());
            submit(outsider.identity(), revision(path, first) + "/test", null).andExpect(status().isForbidden());
            submit(tenant.secrets(), revision(path, first) + "/secret", secretBody()).andExpect(status().isNotFound());
            submit(tenant.identity(), path + "/revisions", revisionBody(first, "https://example.test"))
                    .andExpect(status().isNotFound());

            var change = mapper.createObjectNode().put("expectedRevisionId", first);
            change.set("configuration", configuration.put("authority", "other"));
            submit(tenant.identity(), path + "/cas-revisions", change.toString()).andExpect(status().isConflict());
            configuration.put("authority", authority).put("subjectAttribute", "employeeId");
            submit(tenant.identity(), path + "/cas-revisions", change.toString()).andExpect(status().isConflict());
            configuration.remove("subjectAttribute");
            String confirmed = "{\"confirmed\":true}";
            submit(tenant.identity(), revision(path, first) + "/activate", confirmed).andExpect(status().isConflict());
            casSettings.setApprovedEndpoints(Map.of(authority, Set.of(replacement)));
            submit(tenant.identity(), revision(path, first) + "/test", null).andExpect(status().isBadRequest());
            verifyNoInteractions(casClient);

            casSettings.setApprovedEndpoints(Map.of(authority, Set.of(endpoint, replacement)));
            doAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(call.<String>getArgument(1)).isEqualTo(callback);
                return null;
            }).when(casClient).probe(any(), anyString());
            submit(tenant.identity(), revision(path, first) + "/test", null)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
            submit(tenant.identity(), revision(path, first) + "/activate", confirmed).andExpect(status().isOk());
            var active = casConnections.requireActive(tenant.id(), connectionId);
            var coordinate = casConnections.coordinate(active, "Exact Employee");
            assertThat(coordinate.issuer()).isEqualTo(URI.create("urn:skillhub:cas:" + authority));
            assertThat(coordinate.subject()).isEqualTo(new SubjectRef(SubjectType.CAS, "Exact Employee"));

            configuration.put("serverUrl", replacement).put("version", "CAS_2_0");
            String second = latestId(data(submit(tenant.identity(), path + "/cas-revisions", change.toString())));
            doThrow(new CasProtocolException(CasProtocolException.Reason.TIMEOUT)).when(casClient).probe(any(), eq(callback));
            submit(tenant.identity(), revision(path, second) + "/test", null).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.failureReason").value("TIMEOUT"));
            submit(tenant.identity(), revision(path, second) + "/activate", confirmed).andExpect(status().isConflict());
            mvc.perform(get(path + "/cas-revisions").with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
            assertThat(casConnections.requireActive(active.publicHandle()).revisionId()).isEqualTo(first);

            casSettings.setEnabled(false);
            submit(tenant.identity(), path + "/suspend", confirmed).andExpect(status().isOk());
            casSettings.setEnabled(true);
            casSettings.setApprovedEndpoints(Map.of(authority, Set.of(replacement)));
            submit(tenant.identity(), revision(path, first) + "/resume", confirmed).andExpect(status().isBadRequest());
            casSettings.setApprovedEndpoints(Map.of(authority, Set.of(endpoint, replacement)));
            submit(tenant.identity(), revision(path, first) + "/resume", confirmed).andExpect(status().isOk());
            var resumed = casConnections.requireActive(active.publicHandle());
            assertThat(resumed.revisionId()).isEqualTo(active.revisionId());
            assertThat(resumed.revokedAt()).isNotNull().isNotEqualTo(active.revokedAt());
            assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> casConnections.lockCurrent(active)))
                    .isInstanceOf(DomainNotFoundException.class);
            transaction.executeWithoutResult(tx -> casConnections.lockCurrent(resumed));
            casSettings.setApprovedEndpoints(Map.of(authority, Set.of(replacement)));
            assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> casConnections.lockCurrent(resumed)))
                    .isInstanceOf(DomainNotFoundException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM login_connection_secret_version WHERE connection_id = ?",
                    Integer.class, connectionId)).isZero();
        } finally {
            casSettings.setEnabled(false);
            casSettings.setAllowedOrganizations(Set.of());
            casSettings.setApprovedEndpoints(Map.of());
            casSettings.setPublicBaseUrl(null);
            rollout.setOrganizationAllowlist(previousRollout);
            core.setMode(previousCoreMode);
        }
    }

    @Test
    void customDirectoryRequiresApprovedFieldsAndEmployeeEvidenceAndCannotChangeSubjectRules() throws Exception {
        var tenant = tenant();
        var other = tenant();
        String slug = organizations.findById(tenant.id()).orElseThrow().getSlug();
        String endpoint = "ldaps://custom.example.test:636";
        String base = "ou=staff,dc=example,dc=test";
        var config = mapper.createObjectNode().put("authority", "custom").put("url", endpoint)
                .put("directoryType", "CUSTOM").put("baseDn", base).put("loginAttribute", "staffLogin")
                .put("bindDn", "cn=reader,dc=example,dc=test");
        var body = mapper.createObjectNode().put("displayName", "Custom staff");
        body.set("configuration", config);
        ldapSettings.setEnabled(true);
        ldapSettings.setAllowedOrganizations(Set.of(slug, organizations.findById(other.id()).orElseThrow().getSlug()));
        ldapSettings.setApprovedEndpoints(Map.of("custom", Set.of(endpoint)));
        try {
            submit(tenant.identity(), tenant.base() + "/ldap", body.toString()).andExpect(status().isBadRequest());
            ldapSettings.setApprovedCustomProfiles(Map.of("custom", new LdapAccessProperties.CustomProfile(
                    slug, endpoint, base, List.of("staffLogin"), "employee", "staffKey")));
            submit(other.identity(), other.base() + "/ldap", body.toString()).andExpect(status().isBadRequest());
            config.put("stableAttribute", "mail");
            submit(tenant.identity(), tenant.base() + "/ldap", body.toString()).andExpect(status().isBadRequest());
            config.remove("stableAttribute");
            verifyNoInteractions(ldapClient);
            var draft = data(submit(tenant.identity(), tenant.base() + "/ldap", body.toString()));
            String path = tenant.base() + "/" + draft.path("id").asText();
            String id = latestId(data(submit(tenant.secrets(), revision(path, latestId(draft)) + "/secret", secretBody())));
            String rev = revision(path, id);
            String confirmed = "{\"confirmed\":true}";
            submit(tenant.identity(), rev + "/test", null).andExpect(status().isOk());
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
            when(ldapClient.lookup(any(), eq(FAKE_CREDENTIAL), eq("sample"))).thenReturn(
                    new LdapDirectoryIdentity("staff-01", "sample", "Employee", null));
            submit(tenant.identity(), rev + "/ldap-employee-check", "{\"username\":\"sample\"}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.activeRevision.ldapConfiguration.directoryType").value("CUSTOM"));
            ldapSettings.setApprovedCustomProfiles(Map.of("custom", new LdapAccessProperties.CustomProfile(
                    slug, endpoint, base, List.of("staffLogin"), "employee", "replacementKey")));
            var change = mapper.createObjectNode().put("expectedRevisionId", id);
            change.set("configuration", config);
            submit(tenant.identity(), path + "/ldap-revisions", change.toString()).andExpect(status().isConflict());
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isBadRequest());
        } finally {
            ldapSettings.setApprovedCustomProfiles(Map.of());
            ldapSettings.setApprovedEndpoints(Map.of());
            ldapSettings.setAllowedOrganizations(Set.of());
            ldapSettings.setEnabled(false);
        }
    }

    @Test
    void authentikRequiresFreshEmployeeEvidenceAndDiscardsLateChecks() throws Exception {
        var tenant = tenant();
        var outsider = tenant();
        String endpoint = "ldaps://directory.example.test:636";
        var config = mapper.createObjectNode().put("authority", "staff").put("url", endpoint)
                .put("directoryType", "AUTHENTIK").put("baseDn", "ou=users,dc=example,dc=test")
                .put("bindDn", "cn=reader,ou=users,dc=example,dc=test");
        var body = mapper.createObjectNode().put("displayName", "Staff directory");
        body.set("configuration", config);
        ldapSettings.setEnabled(true);
        ldapSettings.setAllowedOrganizations(Set.of(organizations.findById(tenant.id()).orElseThrow().getSlug()));
        ldapSettings.setApprovedEndpoints(Map.of("staff", Set.of(endpoint)));
        try {
            submit(tenant.identity(), tenant.base() + "/ldap", body.toString()).andExpect(status().isBadRequest());
            ldapSettings.setApprovedAuthentikEndpoints(Map.of("staff", List.of(endpoint)));
            var draft = data(submit(tenant.identity(), tenant.base() + "/ldap", body.toString()));
            String path = tenant.base() + "/" + draft.path("id").asText();
            String id = latestId(data(submit(tenant.secrets(), revision(path, latestId(draft)) + "/secret", secretBody())));
            String rev = revision(path, id);
            String check = rev + "/ldap-employee-check";
            String sample = "{\"username\":\"private-test-person\"}";
            String confirmed = "{\"confirmed\":true}";
            submit(tenant.identity(), check, sample).andExpect(status().isConflict());
            submit(tenant.secrets(), check, sample).andExpect(status().isForbidden());
            submit(outsider.identity(), check, sample).andExpect(status().isForbidden());
            submit(tenant.identity(), check, "{\"username\":\"staff\",\"password\":\"unexpected\"}")
                    .andExpect(status().isBadRequest());
            verifyNoInteractions(ldapClient);
            submit(tenant.identity(), rev + "/test", null).andExpect(status().isOk());
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
            var person = new LdapDirectoryIdentity("opaque-user-id", "private-test-person", "Employee", null);
            when(ldapClient.lookup(any(), eq(FAKE_CREDENTIAL), eq("private-test-person"))).thenReturn(person);
            var success = data(submit(tenant.identity(), check, sample));
            assertThat(success.path("success").asBoolean()).isTrue();
            assertThat(success.toString()).doesNotContain(person.subject(), person.loginName(), FAKE_CREDENTIAL);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            when(ldapClient.lookup(any(), anyString(), eq("slow"))).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                entered.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                return person;
            });
            when(ldapClient.lookup(any(), anyString(), eq("duplicate")))
                    .thenThrow(new LdapDirectoryException(LdapDirectoryException.Reason.AMBIGUOUS_IDENTITY));
            try (var executor = Executors.newSingleThreadExecutor()) {
                var late = executor.submit(() -> submit(tenant.identity(), check, "{\"username\":\"slow\"}")
                        .andReturn().getResponse().getStatus());
                try {
                    assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                    submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
                    submit(tenant.identity(), check, "{\"username\":\"duplicate\"}").andExpect(status().isOk())
                            .andExpect(jsonPath("$.data.success").value(false));
                } finally {
                    release.countDown();
                }
                assertThat(late.get(15, TimeUnit.SECONDS)).isEqualTo(409);
            }
            assertEmployeeAudits(tenant, draft.path("id").asText(), id, "SUCCESS", "FAILED");
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
            mvc.perform(get(path + "/ldap-revisions").with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].ldapConnectionCheck.success").value(true))
                    .andExpect(jsonPath("$.data.items[0].ldapEmployeeCheck.success").value(false));
            submit(tenant.identity(), check, sample).andExpect(status().isOk());
            submit(tenant.identity(), rev + "/test", null).andExpect(status().isOk());
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
            submit(tenant.identity(), check, sample).andExpect(status().isOk());
            var active = data(submit(tenant.identity(), rev + "/activate", confirmed)).path("activeRevision");
            assertThat(active.path("ldapEmployeeCheck").path("success").asBoolean()).isTrue();
            assertThat(active.path("lastSuccessfulLoginAt").asText("")).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM external_identity WHERE connection_id = ?",
                    Integer.class, draft.path("id").asText())).isZero();
            submit(tenant.identity(), path + "/suspend", confirmed).andExpect(status().isOk());
            var change = mapper.createObjectNode().put("expectedRevisionId", id);
            change.set("configuration", config.put("directoryType", "OPENLDAP"));
            submit(tenant.identity(), path + "/ldap-revisions", change.toString()).andExpect(status().isConflict());
            String rotated = latestId(data(submit(tenant.secrets(), rev + "/secret", secretBody())));
            submit(tenant.identity(), revision(path, rotated) + "/ldap-employee-check", sample).andExpect(status().isConflict());
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
            submit(tenant.identity(), rev + "/resume", confirmed).andExpect(status().isOk());

            String next = revision(path, rotated);
            submit(tenant.identity(), next + "/test", null).andExpect(status().isOk());
            when(ldapClient.lookup(any(), anyString(), eq("withdraw-approval"))).thenAnswer(call -> {
                ldapSettings.setApprovedAuthentikEndpoints(Map.of());
                return person;
            });
            submit(tenant.identity(), next + "/ldap-employee-check", "{\"username\":\"withdraw-approval\"}")
                    .andExpect(status().isBadRequest());
            assertEmployeeAudits(tenant, draft.path("id").asText(), rotated, "FAILED");
            mvc.perform(get(path).with(authentication(auth(tenant.identity())))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.activeRevisionId").value(id))
                    .andExpect(jsonPath("$.data.lastTestedRevisionId").doesNotExist())
                    .andExpect(jsonPath("$.data.latestRevision.ldapConnectionCheck.failureReason").value("LDAP_TARGET"))
                    .andExpect(jsonPath("$.data.latestRevision.ldapEmployeeCheck.failureReason").value("LDAP_TARGET"));
            ldapSettings.setApprovedAuthentikEndpoints(Map.of("staff", List.of(endpoint)));
            submit(tenant.identity(), next + "/activate", confirmed).andExpect(status().isConflict());
            submit(tenant.identity(), next + "/ldap-employee-check", sample).andExpect(status().isConflict());
            submit(tenant.identity(), next + "/test", null).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.success").value(true));

            var membership = memberships.findCurrentByOrganizationIdAndUserId(tenant.id(), tenant.identity()).orElseThrow();
            when(ldapClient.lookup(any(), anyString(), eq("withdraw-access"))).thenAnswer(call -> {
                assertThat(deprovisionMembership(membership.getId())).isOne();
                return person;
            });
            submit(tenant.identity(), next + "/ldap-employee-check", "{\"username\":\"withdraw-access\"}")
                    .andExpect(status().isForbidden());
            mvc.perform(get(path).with(authentication(auth(tenant.owner())))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.activeRevisionId").value(id))
                    .andExpect(jsonPath("$.data.latestRevision.ldapEmployeeCheck").doesNotExist());
        } finally {
            ldapSettings.setApprovedAuthentikEndpoints(Map.of());
            ldapSettings.setApprovedEndpoints(Map.of());
            ldapSettings.setAllowedOrganizations(Set.of());
            ldapSettings.setEnabled(false);
        }
    }

    private void assertEmployeeAudits(Tenant tenant, String connectionId, String revisionId, String... outcomes)
            throws Exception {
        var rows = jdbc.queryForList("""
                SELECT actor_user_id, target_type, result, detail_json::text AS detail
                FROM audit_log WHERE organization_id = ? AND target_ref = ? AND action = 'LDAP_EMPLOYEE_CHECKED'
                  AND detail_json::jsonb ->> 'revisionId' = ? ORDER BY id
                """, tenant.id(), connectionId, revisionId);
        assertThat(rows).extracting(row -> (String) row.get("result")).containsExactly(outcomes);
        for (var row : rows) {
            assertThat(row).containsEntry("actor_user_id", tenant.identity()).containsEntry("target_type", "LOGIN_CONNECTION");
            var detail = mapper.readTree((String) row.get("detail"));
            assertThat(detail.path("from").asText()).isIn("UNTESTED", "SUCCEEDED", "FAILED");
            assertThat(detail).isEqualTo(mapper.createObjectNode().put("revisionId", revisionId)
                    .put("from", detail.path("from").asText())
                    .put("to", "SUCCESS".equals(row.get("result")) ? "SUCCEEDED" : "FAILED"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void withdrawnLdapApprovalInvalidatesBothChecksBeforeReadingCredentials(boolean employee) throws Exception {
        var tenant = tenant();
        String endpoint = "ldaps://directory.example.test:636";
        String sample = "{\"username\":\"private-test-person\"}";
        String confirmed = "{\"confirmed\":true}";
        ldapSettings.setEnabled(true);
        ldapSettings.setAllowedOrganizations(Set.of(organizations.findById(tenant.id()).orElseThrow().getSlug()));
        ldapSettings.setApprovedEndpoints(Map.of("staff", Set.of(endpoint)));
        ldapSettings.setApprovedAuthentikEndpoints(Map.of("staff", List.of(endpoint)));
        try {
            var draft = data(submit(tenant.identity(), tenant.base() + "/ldap", """
                    {"displayName":"Staff directory","configuration":{"authority":"staff","url":"%s",
                     "directoryType":"AUTHENTIK","baseDn":"ou=users,dc=example,dc=test",
                     "bindDn":"cn=reader,ou=users,dc=example,dc=test"}}
                    """.formatted(endpoint)));
            String connectionId = draft.path("id").asText();
            String path = tenant.base() + "/" + connectionId;
            String id = latestId(data(submit(tenant.secrets(), revision(path, latestId(draft)) + "/secret", secretBody())));
            String rev = revision(path, id);
            String check = rev + "/ldap-employee-check";
            when(ldapClient.lookup(any(), eq(FAKE_CREDENTIAL), eq("private-test-person")))
                    .thenReturn(new LdapDirectoryIdentity("opaque-user-id", "private-test-person", "Employee", null));
            submit(tenant.identity(), rev + "/test", null).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.success").value(true));
            submit(tenant.identity(), check, sample).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.success").value(true));
            clearInvocations(ldapClient, secretReader);
            if (employee) {
                ldapSettings.setApprovedEndpoints(Map.of());
            } else {
                ldapSettings.setApprovedAuthentikEndpoints(Map.of());
            }
            submit(tenant.identity(), employee ? check : rev + "/test", employee ? sample : null)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(false))
                    .andExpect(jsonPath("$.data.failureReason").value("LDAP_TARGET"));
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isBadRequest());
            ldapSettings.setApprovedEndpoints(Map.of("staff", Set.of(endpoint)));
            ldapSettings.setApprovedAuthentikEndpoints(Map.of("staff", List.of(endpoint)));
            var detail = mvc.perform(get(path).with(authentication(auth(tenant.identity())))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.lastTestedRevisionId").doesNotExist())
                    .andExpect(jsonPath("$.data.health.status").value("FAILED"))
                    .andExpect(jsonPath("$.data.latestRevision.ldapConnectionCheck.success").value(false))
                    .andExpect(jsonPath("$.data.latestRevision.ldapConnectionCheck.failureReason").value("LDAP_TARGET"));
            if (employee) {
                detail.andExpect(jsonPath("$.data.latestRevision.ldapEmployeeCheck.success").value(false))
                        .andExpect(jsonPath("$.data.latestRevision.ldapEmployeeCheck.failureReason").value("LDAP_TARGET"));
                assertEmployeeAudits(tenant, connectionId, id, "SUCCESS", "FAILED");
            } else {
                detail.andExpect(jsonPath("$.data.latestRevision.ldapEmployeeCheck").doesNotExist());
            }
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
            submit(tenant.identity(), check, sample).andExpect(status().isConflict());
            verifyNoInteractions(ldapClient, secretReader);
            submit(tenant.identity(), rev + "/test", null).andExpect(status().isOk());
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isConflict());
            submit(tenant.identity(), check, sample).andExpect(status().isOk());
            submit(tenant.identity(), rev + "/activate", confirmed).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.activeRevisionId").value(id));

            doAnswer(call -> {
                ldapSettings.setApprovedAuthentikEndpoints(Map.of());
                return null;
            }).when(ldapClient).probe(any(), eq(FAKE_CREDENTIAL));
            submit(tenant.identity(), rev + "/test", null).andExpect(status().isBadRequest());
            mvc.perform(get(path).with(authentication(auth(tenant.identity())))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.lastTestedRevisionId").doesNotExist())
                    .andExpect(jsonPath("$.data.activeRevision.ldapConnectionCheck.failureReason").value("LDAP_TARGET"))
                    .andExpect(jsonPath("$.data.activeRevision.ldapEmployeeCheck").doesNotExist());
        } finally {
            ldapSettings.setApprovedAuthentikEndpoints(Map.of());
            ldapSettings.setApprovedEndpoints(Map.of());
            ldapSettings.setAllowedOrganizations(Set.of());
            ldapSettings.setEnabled(false);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void firstActivationOfHistoricalLdapRevisionCannotInheritAnotherDomainsSecret(boolean changeType) throws Exception {
        var tenant = tenant();
        String endpoint = "ldaps://directory.example.test:636";
        var original = mapper.createObjectNode().put("authority", "staff").put("url", endpoint)
                .put("directoryType", "OPENLDAP").put("baseDn", "dc=example,dc=test")
                .put("bindDn", "cn=reader,dc=example,dc=test");
        var body = mapper.createObjectNode().put("displayName", "Staff directory");
        body.set("configuration", original);
        ldapSettings.setEnabled(true);
        ldapSettings.setAllowedOrganizations(Set.of(organizations.findById(tenant.id()).orElseThrow().getSlug()));
        ldapSettings.setApprovedEndpoints(Map.of("staff", Set.of(endpoint), "other", Set.of(endpoint)));
        try {
            var draft = data(submit(tenant.identity(), tenant.base() + "/ldap", body.toString()));
            String path = tenant.base() + "/" + draft.path("id").asText();
            String first = latestId(data(submit(tenant.secrets(), revision(path, latestId(draft)) + "/secret", secretBody())));
            var change = mapper.createObjectNode().put("expectedRevisionId", first);
            var other = original.deepCopy();
            if (changeType) {
                other.put("directoryType", "ACTIVE_DIRECTORY");
            } else {
                other.put("authority", "other");
            }
            change.set("configuration", other);
            var second = data(submit(tenant.identity(), path + "/ldap-revisions", change.toString())
                    .andExpect(jsonPath("$.data.latestRevision.secretConfigured").value(false)));
            String latest = latestId(data(submit(tenant.secrets(), revision(path, latestId(second)) + "/secret",
                    mapper.createObjectNode().put("clientSecret", FAKE_CREDENTIAL + "-other").toString())));
            submit(tenant.identity(), revision(path, first) + "/test", null).andExpect(status().isOk());
            verify(ldapClient).probe(any(), eq(FAKE_CREDENTIAL));
            submit(tenant.identity(), revision(path, first) + "/activate", "{\"confirmed\":true}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.activeRevisionId").value(first))
                    .andExpect(jsonPath("$.data.latestRevision.id").value(latest));
            submit(tenant.identity(), revision(path, latest) + "/test", null).andExpect(status().isConflict());
            change.set("configuration", original);
            submit(tenant.identity(), path + "/ldap-revisions", change.toString()).andExpect(status().isConflict());
            change.put("expectedRevisionId", latest);
            var next = data(submit(tenant.identity(), path + "/ldap-revisions", change.toString())
                    .andExpect(jsonPath("$.data.activeRevisionId").value(first))
                    .andExpect(jsonPath("$.data.latestRevision.secretConfigured").value(false)));
            assertThat(jdbc.queryForObject("SELECT secret_binding_version FROM login_connection_revision WHERE id = ?",
                    Long.class, latestId(next))).isNull();
            clearInvocations(ldapClient, secretReader);
            submit(tenant.identity(), revision(path, latestId(next)) + "/test", null).andExpect(status().isConflict());
            verifyNoInteractions(ldapClient, secretReader);
        } finally {
            ldapSettings.setApprovedEndpoints(Map.of());
            ldapSettings.setAllowedOrganizations(Set.of());
            ldapSettings.setEnabled(false);
        }
    }

    @Test
    void managesOnlyApprovedLdapRevisionsWithTheirOwnEncryptedCredentialAndRetestsRollback() throws Exception {
        Tenant tenant = tenant();
        Tenant outsider = tenant();
        String approved = "ldaps://directory.example.test:636";
        String startTls = "ldap://directory.example.test:389";
        var configuration = mapper.createObjectNode().put("authority", "directory-fixture").put("url", approved)
                .put("directoryType", "OPENLDAP").put("baseDn", "dc=example,dc=test")
                .put("bindDn", "cn=reader,dc=example,dc=test");
        var body = mapper.createObjectNode().put("displayName", "Company LDAP");
        body.set("configuration", configuration);
        submit(tenant.identity(), tenant.base() + "/ldap", body.toString()).andExpect(status().isNotFound());

        ldapSettings.setEnabled(true);
        ldapSettings.setAllowedOrganizations(Set.of(organizations.findById(tenant.id()).orElseThrow().getSlug()));
        ldapSettings.setApprovedEndpoints(Map.of("directory-fixture", Set.of(approved, startTls),
                "another-realm", Set.of(startTls)));
        try {
            submit(outsider.identity(), outsider.base() + "/ldap", body.toString()).andExpect(status().isNotFound());
            configuration.put("url", "ldaps://unapproved.example.test:636");
            submit(tenant.identity(), tenant.base() + "/ldap", body.toString()).andExpect(status().isBadRequest());
            configuration.put("url", approved);
            var draft = data(submit(tenant.identity(), tenant.base() + "/ldap", body.toString()));
            String id = draft.path("id").asText();
            String path = tenant.base() + "/" + id;
            assertThat(draft.path("protocol").asText()).isEqualTo("LDAP");
            assertThat(draft.path("latestRevision").path("ldapConfiguration").path("loginAttribute").asText())
                    .isEqualTo("uid");

            submit(tenant.identity(), revision(path, latestId(draft)) + "/secret", secretBody())
                    .andExpect(status().isForbidden());
            var withSecret = data(submit(tenant.secrets(), revision(path, latestId(draft)) + "/secret", secretBody()));
            String first = latestId(withSecret);
            assertThat(withSecret.toString()).doesNotContain(FAKE_CREDENTIAL, "ciphertext");
            assertThat(secretReader.read(tenant.id(), id, 1)).isEmpty();
            assertThat(secretReader.readLdap(outsider.id(), id, 1)).isEmpty();
            String confirmed = "{\"confirmed\":true}";
            submit(tenant.identity(), revision(path, first) + "/activate", confirmed).andExpect(status().isConflict());
            submit(tenant.identity(), revision(path, first) + "/test", null)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
            verify(ldapClient).probe(any(), eq(FAKE_CREDENTIAL));
            submit(tenant.identity(), revision(path, first) + "/activate", confirmed).andExpect(status().isOk());

            var change = mapper.createObjectNode().put("expectedRevisionId", first);
            change.set("configuration", configuration.put("url", startTls).put("authority", "another-realm"));
            submit(tenant.identity(), path + "/ldap-revisions", change.toString()).andExpect(status().isConflict());
            configuration.put("authority", "directory-fixture");
            String second = latestId(data(submit(tenant.identity(), path + "/ldap-revisions", change.toString())));
            submit(tenant.identity(), revision(path, second) + "/test", null)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
            submit(tenant.identity(), revision(path, second) + "/activate", confirmed)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.activeRevisionId").value(second));
            submit(tenant.identity(), revision(path, first) + "/activate", confirmed).andExpect(status().isConflict());
            submit(tenant.identity(), revision(path, first) + "/test", null).andExpect(status().isOk());
            submit(tenant.identity(), revision(path, first) + "/activate", confirmed)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.activeRevisionId").value(first))
                    .andExpect(jsonPath("$.data.latestRevision.id").value(second));
            mvc.perform(get(path + "/ldap-revisions").with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3));

            String privateSubject = "54da526d-614d-4e94-a496-d0d5e3a43fb2";
            var binding = ExternalIdentity.bind(new ExternalIdentityCoordinate(Optional.of(tenant.id()), id,
                    URI.create("urn:skillhub:ldap:directory-fixture"),
                    new SubjectRef(new SubjectType("ldap_entry_uuid"), privateSubject)), tenant.owner(), Instant.now());
            transaction.executeWithoutResult(tx -> entities.persist(binding));
            String bindings = path + "/ldap-bindings";
            var listed = data(mvc.perform(get(bindings).with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.items[0].id").value(binding.getId()))
                    .andExpect(jsonPath("$.data.items[0].status").value("ACTIVE")));
            assertThat(listed.toString()).doesNotContain(privateSubject, "directory-fixture");
            mvc.perform(get(bindings).with(authentication(auth(outsider.identity()))))
                    .andExpect(status().isForbidden());
            String revoke = bindings + "/" + binding.getId() + "/revoke";
            submit(tenant.identity(), revoke, "{\"confirmed\":false}").andExpect(status().isBadRequest());
            submit(outsider.identity(), revoke, confirmed).andExpect(status().isForbidden());
            submit(tenant.identity(), revoke, confirmed).andExpect(status().isOk());
            submit(tenant.identity(), revoke, confirmed).andExpect(status().isOk());
            mvc.perform(get(bindings).with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].status").value("REVOKED"));
            verify(audit).recordOrganizationLoginConnection(eq(tenant.identity()), eq("LDAP_BINDING_REVOKED"),
                    eq(tenant.id()), eq(id), any(), eq(true), anyString());
        } finally {
            ldapSettings.setEnabled(false);
            ldapSettings.setAllowedOrganizations(Set.of());
            ldapSettings.setApprovedEndpoints(Map.of());
        }
    }

    @Test
    void listsAuthorizedDirectoryEmployeesWithLiteralSearchAndStablePagination() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enablePreauthorization(tenant);
        String memberAdmin = addOrganizationViewer(tenant, OrganizationRole.MEMBER_ADMIN);
        String auditor = addOrganizationViewer(tenant, OrganizationRole.ORG_AUDITOR);
        String employee = directoryMember(tenant, "same%name", true);
        String feishu = directoryMember(tenant, "same%name", false);
        String another = directoryMember(tenant, "sameXname", true);
        String foreign = directoryMember(other, "same%name", true);
        var connection = activeConnectionWithNewerDraft(tenant);
        String subject = "private-oidc-subject";
        String claim = data(submit(tenant.identity(), preauthorizationPath(tenant), registration(employee, connection, subject)))
                .path("claimId").asText();
        var path = directoryEmployeesPath(tenant);

        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).param("page", "-1").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isBadRequest());
        mvc.perform(get(path).param("size", "101").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isBadRequest());
        mvc.perform(get(path).with(authentication(auth(other.identity())))).andExpect(status().isForbidden());
        employee(tenant, tenant.secrets(), employee).andExpect(status().isForbidden());
        employee(other, tenant.identity(), foreign).andExpect(status().isForbidden());
        employee(tenant, tenant.identity(), foreign).andExpect(status().isNotFound());
        String manual = memberships.findCurrentByOrganizationIdAndUserId(tenant.id(), tenant.owner()).orElseThrow().getId();
        employee(tenant, tenant.identity(), manual).andExpect(status().isNotFound());
        mvc.perform(get(path).with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(3));

        var expected = List.of(employee, feishu).stream().sorted().toList();
        for (int page = 0; page < expected.size(); page++) {
            mvc.perform(get(path).param("q", "  SAME%NAME  ").param("page", Integer.toString(page)).param("size", "1")
                            .with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                    .andExpect(jsonPath("$.data.items.length()").value(1))
                    .andExpect(jsonPath("$.data.items[0].membershipId").value(expected.get(page)));
        }
        mvc.perform(get(path).param("q", "same%name").param("page", "2").param("size", "1")
                        .with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(0));
        mvc.perform(get(path).param("q", another).with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].registrationAllowed").value(true));

        var detail = data(employee(tenant, tenant.identity(), employee)
                .andExpect(jsonPath("$.data.pendingRegistration.claimId").value(claim))
                .andExpect(jsonPath("$.data.pendingRegistration.loginConnectionId").value(connection.id()))
                .andExpect(jsonPath("$.data.directoryConnectionId").value(directoryId(employee))));
        assertThat(detail.toString()).doesNotContain(subject, "same%name@example.com", "subject", "issuer",
                "secretHash", "tokenHint", "sourceUserName", "userId");
        for (String actor : List.of(memberAdmin, auditor, tenant.owner())) {
            employee(tenant, actor, employee).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.displayName").value("Employee same%name"))
                    .andExpect(jsonPath("$.data.source").value("SCIM_2_0"))
                    .andExpect(jsonPath("$.data.oidcLinked").value(false))
                    .andExpect(jsonPath("$.data.pendingRegistration").doesNotExist())
                    .andExpect(jsonPath("$.data.registrationAllowed").value(false));
            mvc.perform(get(path).param("q", employee).with(authentication(auth(actor))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].pendingRegistration").doesNotExist());
        }
        employee(tenant, tenant.identity(), feishu).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("FEISHU"))
                .andExpect(jsonPath("$.data.registrationAllowed").value(false));
        submit(memberAdmin, preauthorizationPath(tenant), registration(another, connection, "blocked"))
                .andExpect(status().isForbidden());
        mvc.perform(delete(preauthorizationPath(tenant) + "/" + claim)
                        .with(authentication(auth(auditor))).with(csrf()))
                .andExpect(status().isForbidden());

        String membersPath = "/api/v1/organizations/" + tenant.id() + "/members";
        mvc.perform(get(membersPath).with(authentication(auth(tenant.identity())))).andExpect(status().isForbidden());
        mvc.perform(get(membersPath).with(authentication(auth(memberAdmin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.id == '%s')].directoryManaged", employee).value(contains(true)))
                .andExpect(jsonPath("$.data.items[?(@.id == '%s')].directoryManaged", manual).value(contains(false)));
    }

    @Test
    void showsOnlyAnActiveTenantOidcBindingForTheEmployeeAccount() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enablePreauthorization(tenant, other);
        String employee = directoryMember(tenant, "employee", true);
        String userId = addOrganizationViewer(other, OrganizationRole.MEMBER_ADMIN);
        jdbc.update("UPDATE organization_membership SET user_id = ?, status = 'ACTIVE' WHERE id = ?", userId, employee);
        var connection = activeConnectionWithNewerDraft(other);
        transaction.executeWithoutResult(tx -> entities.persist(ExternalIdentity.bind(
                ExternalIdentityCoordinate.from(assertion(other, connection.id(), "foreign-binding")), userId, Instant.now())));
        employee(tenant, tenant.identity(), employee).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.oidcLinked").value(false))
                .andExpect(jsonPath("$.data.registrationAllowed").value(false));

        var local = activeConnectionWithNewerDraft(tenant);
        var identity = ExternalIdentity.bind(ExternalIdentityCoordinate.from(assertion(tenant, local.id(), "local-binding")),
                userId, Instant.now());
        transaction.executeWithoutResult(tx -> entities.persist(identity));
        employee(tenant, tenant.identity(), employee).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.oidcLinked").value(true));
        jdbc.update("UPDATE external_identity SET status = 'REVOKED' WHERE id = ?", identity.getId());
        employee(tenant, tenant.identity(), employee).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.oidcLinked").value(false));
    }

    @Test
    void registersAndRevokesOnlyEligibleScimMembersWithoutExposingTheSubject() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enablePreauthorization(tenant, other);
        String member = directoryMember(tenant, "employee", true);
        String second = directoryMember(tenant, "second", true);
        String feishu = directoryMember(tenant, "other-source", false);
        String foreign = directoryMember(other, "foreign", true);
        String base = preauthorizationPath(tenant);
        var connection = activeConnectionWithNewerDraft(tenant);
        String subject = " Opaque.Employee-42 ";
        String body = registration(member, connection, subject);

        mvc.perform(get(base + "/candidates").with(authentication(auth(tenant.owner()))))
                .andExpect(status().isForbidden());
        submit(tenant.secrets(), base, body).andExpect(status().isForbidden());
        submit(other.identity(), base, body).andExpect(status().isForbidden());
        submit(tenant.identity(), base, registration(foreign, connection, subject)).andExpect(status().isNotFound());
        submit(tenant.identity(), base, registration(feishu, connection, subject)).andExpect(status().isNotFound());
        submit(other.identity(), preauthorizationPath(other), registration(foreign, connection, subject))
                .andExpect(status().isNotFound());
        mvc.perform(get(base + "/candidates?size=101").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isBadRequest());
        mvc.perform(get(base + "/candidates?page=1&size=1").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].membershipId").value(second));

        String claimId = data(submit(tenant.identity(), base, body)).path("claimId").asText();
        var retry = data(submit(tenant.identity(), base, body));
        assertThat(retry.path("claimId").asText()).isEqualTo(claimId);
        assertThat(retry.toString()).doesNotContain(subject, "subject");
        assertThat(jdbc.queryForMap("SELECT issuer, subject_value FROM preprovisioned_login_subject WHERE id = ?", claimId))
                .containsEntry("issuer", "https://idp.example.com").containsEntry("subject_value", subject);
        submit(tenant.identity(), base, registration(second, connection, subject)).andExpect(status().isConflict());
        submit(tenant.identity(), base, registration(member, connection, subject.strip())).andExpect(status().isConflict());
        var page = data(mvc.perform(get(base + "/candidates").with(authentication(auth(tenant.identity())))));
        assertThat(page.path("items").get(0).path("claimId").asText()).isEqualTo(claimId);
        assertThat(page.toString()).doesNotContain(subject, "subject");
        removeClaim(other, claimId).andExpect(status().isNotFound());
        removeClaim(tenant, claimId).andExpect(status().isOk());
        removeClaim(tenant, claimId).andExpect(status().isOk());
        submit(tenant.identity(), base, registration(second, connection, subject)).andExpect(status().isConflict());
        assertThatThrownBy(() -> associations.associate(assertion(tenant, connection.id(), subject)))
                .isInstanceOf(EnterpriseIdentityAssociationException.class);
        assertThat(jdbc.queryForList("""
                SELECT detail_json::text FROM audit_log WHERE organization_id = ? AND action LIKE 'OIDC_PREAUTHORIZATION_%'
                """, String.class, tenant.id())).hasSize(2).allSatisfy(detail ->
                assertThat(detail).contains(claimId, member).doesNotContain(subject, "subject"));
    }

    @Test
    void samlAdministratorRegistersOnlyPendingMembersOnTheirOrganizationConnection() throws Exception {
        Tenant tenant = tenant();
        Tenant outsider = tenant();
        String member = directoryMember(tenant, "employee", true);
        String subject = "employee-ID-01";
        String endpoint = "https://login.example.test/sso";
        var priorAllowlist = rollout.getOrganizationAllowlist();
        var priorSlugs = samlSettings.getAllowedOrganizations();
        var priorEndpoints = samlSettings.getApprovedEndpoints();
        String priorBase = samlSettings.getPublicBaseUrl();
        boolean priorEnabled = samlSettings.isEnabled();
        try {
            rollout.setOrganizationAllowlist(Set.of(tenant.id()));
            samlSettings.setEnabled(true);
            samlSettings.setAllowedOrganizations(Set.of(organizations.findById(tenant.id()).orElseThrow().getSlug()));
            samlSettings.setPublicBaseUrl("https://registry.example.test");
            samlSettings.setApprovedEndpoints(Set.of(endpoint));
            var signing = samlProtocol.generateSigningKey();
            var connection = transaction.execute(tx -> {
                var row = LoginConnection.createOrganizationSaml(tenant.id(), "Corporate SAML", tenant.owner(), Instant.now());
                entities.persist(row);
                entities.flush();
                long version = loginSecrets.writeSaml(tenant.id(), row.getId(), tenant.owner(),
                        signing.privateKeyPkcs8().getBytes(StandardCharsets.US_ASCII), Instant.now());
                var config = new SamlConnectionConfiguration("https://identity.example.test", endpoint,
                        List.of(signing.certificate()), null, signing.certificate());
                var revision = LoginConnectionRevision.createSaml(row.getId(), 1L, config, version, tenant.owner(), Instant.now());
                entities.persist(revision);
                entities.flush();
                row.recordSuccessfulTest(revision.getId(), Instant.now());
                row.activate(revision.getId(), Instant.now());
                return new SelectedConnection(row.getId(), revision.getId());
            });
            String path = tenant.base() + "/" + connection.id() + "/saml-registrations";
            var body = mapper.createObjectNode().put("subject", subject).put("expectedRevisionId", connection.activeRevisionId())
                    .put("membershipId", member);
            submit(outsider.identity(), path, body.toString()).andExpect(status().isForbidden());
            var saved = data(submit(tenant.identity(), path, body.toString()));
            assertThat(saved.path("membershipId").asText()).isEqualTo(member);
            assertThat(saved.path("status").asText()).isEqualTo("PENDING");
            submit(tenant.identity(), path, body.toString()).andExpect(status().isConflict());
            var list = data(mvc.perform(get(path).with(authentication(auth(tenant.identity())))));
            assertThat(list.path("items").get(0).path("subject").asText()).isEqualTo(subject);
            mvc.perform(delete(path + "/" + saved.path("id").asText()).with(authentication(auth(tenant.identity()))).with(csrf()))
                    .andExpect(status().isOk());
            assertThat(jdbc.queryForObject("SELECT status FROM preprovisioned_login_subject WHERE id = ?",
                    String.class, saved.path("id").asText())).isEqualTo("REVOKED");
            assertThat(jdbc.queryForObject("SELECT status FROM organization_membership WHERE id = ?", String.class, member))
                    .isEqualTo("PROVISIONED");
        } finally {
            rollout.setOrganizationAllowlist(priorAllowlist);
            samlSettings.setEnabled(priorEnabled);
            samlSettings.setAllowedOrganizations(priorSlugs);
            samlSettings.setApprovedEndpoints(priorEndpoints);
            samlSettings.setPublicBaseUrl(priorBase);
        }
    }

    @Test
    void concurrentSamlConfirmationsConsumeOneRegistrationAndKeepItsOriginalAccount() throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String connection = UUID.randomUUID().toString();
        String member = directoryMember(tenant, "employee", true);
        String issuer = "https://identity.example.test";
        String subject = "Employee-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO login_connection(id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES (?, ?, 'ORGANIZATION', ?, 'SAML', 'saml')
                """, connection, connection, tenant.id());
        jdbc.update("""
                INSERT INTO preprovisioned_login_subject(id, organization_id, membership_id, login_connection_id,
                    issuer, subject_type, subject_value, first_login_only) VALUES (?, ?, ?, ?, ?, 'saml', ?, TRUE)
                """, UUID.randomUUID().toString(), tenant.id(), member, connection, issuer, subject);
        var assertion = new IdentityAssertion(Optional.of(tenant.id()), connection, URI.create(issuer),
                new SubjectRef(SubjectType.SAML, subject), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Set.of(), Instant.now(), Map.of());
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        Callable<EnterpriseIdentityAssociation> confirm = () -> {
            ready.countDown();
            assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
            return associations.associateSamlWithAuthorityCheck(assertion, null, () -> {
                organizations.findByIdForWrite(tenant.id()).orElseThrow();
                connections.lockByOrganizationIdAndId(tenant.id(), connection).orElseThrow();
            });
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(confirm);
            var two = workers.submit(confirm);
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                start.countDown();
            }
            var first = one.get(10, TimeUnit.SECONDS);
            var second = two.get(10, TimeUnit.SECONDS);
            assertThat(first.accountCreated()).isNotEqualTo(second.accountCreated());
            assertThat(first.externalIdentityId()).isEqualTo(second.externalIdentityId());
            assertThat(first.userId()).isEqualTo(second.userId());
            assertThat(first.membershipId()).isEqualTo(member);
            assertThat(jdbc.queryForObject("SELECT status FROM preprovisioned_login_subject WHERE membership_id = ?",
                    String.class, member)).isEqualTo("CONSUMED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM external_identity WHERE connection_id = ?",
                    Integer.class, connection)).isOne();
            assertThat(jdbc.queryForObject("SELECT user_id FROM organization_membership WHERE id = ?", String.class, member))
                    .isEqualTo(first.userId());
        }
    }

    @Test
    void confirmationAndRevocationSerializeAndConsumedSubjectCannotBeReassigned() throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true);
        String second = directoryMember(tenant, "another", true);
        var connection = activeConnectionWithNewerDraft(tenant);
        String subject = "Case-sensitive subject ";
        String claimId = data(submit(tenant.identity(), preauthorizationPath(tenant), registration(member, connection, subject)))
                .path("claimId").asText();
        assertThatThrownBy(() -> associations.associate(assertion(tenant, connection.id(), subject.strip())))
                .isInstanceOf(EnterpriseIdentityAssociationException.class);
        var verified = assertion(tenant, connection.id(), subject);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var callback = Executors.newSingleThreadExecutor()) {
            var confirmation = callback.submit(() -> associations.associateWithAuthorityCheck(verified,
                    IdentityCorrelationPolicySettings.disabled(), () -> {
                        organizations.findByIdForUpdate(tenant.id()).orElseThrow();
                        connections.findByOrganizationIdAndIdForRead(tenant.id(), connection.id()).orElseThrow();
                        locked.countDown();
                        try {
                            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                        } catch (InterruptedException interrupted) {
                            throw new IllegalStateException(interrupted);
                        }
                    }));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> {
                    jdbc.execute("SET LOCAL lock_timeout = '500ms'");
                    preauthorizations.revoke(tenant.id(), tenant.identity(), claimId);
                })).rootCause().isInstanceOfSatisfying(SQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
            } finally {
                release.countDown();
            }
            var first = confirmation.get(5, TimeUnit.SECONDS);
            assertThat(first.membershipId()).isEqualTo(member);
            assertThat(first.accountCreated()).isTrue();
            var again = associations.associate(verified);
            assertThat(again.userId()).isEqualTo(first.userId());
            assertThat(again.externalIdentityId()).isEqualTo(first.externalIdentityId());
        }
        removeClaim(tenant, claimId).andExpect(status().isConflict());
        submit(tenant.identity(), preauthorizationPath(tenant), registration(second, connection, subject))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT status FROM preprovisioned_login_subject WHERE id = ?", String.class, claimId))
                .isEqualTo("CONSUMED");
        var page = data(mvc.perform(get(preauthorizationPath(tenant) + "/candidates").with(authentication(auth(tenant.identity())))));
        assertThat(page.path("total").asInt()).isOne();
        assertThat(page.path("items").get(0).path("membershipId").asText()).isEqualTo(second);
    }

    @Test
    void firstConfirmedSessionReadsNamespaceOnlyFileAfterPreLoginApply() throws Exception {
        var login = provisionedGroupLogin();
        String file = publishTeamFile(login);
        data(submit(login.tenant().identity(), login.applyPath(), null));
        assertThat(grants(login)).isZero();
        assertThat(jdbc.queryForMap("SELECT status, user_id FROM organization_membership WHERE id = ?", login.member()))
                .containsEntry("status", "PROVISIONED").containsEntry("user_id", null);

        // An independently preauthorized employee with the same display name cannot consume this approval.
        String unrelated = directoryMember(login.tenant(), "employee", true);
        data(submit(login.tenant().identity(), preauthorizationPath(login.tenant()),
                registration(unrelated, login.oidc(), "another-subject")));
        var other = associations.associate(assertion(login.tenant(), login.oidc().id(), "another-subject"));
        mvc.perform(get(file).param("path", "SKILL.md").with(authentication(auth(other.userId()))))
                .andExpect(status().isForbidden());
        assertThat(grants(login)).isZero();

        String directoryPath = "/api/v1/organizations/" + login.tenant().id() + "/directory-connections/"
                + login.scope().connectionId();
        String token = data(submit(login.tenant().secrets(), directoryPath + "/rotate-secret", null))
                .get("bootstrapToken").asText();
        mvc.perform(patch(directoryPath + "/scim/v2/Users/" + login.member()).header("Authorization", "Bearer " + token)
                        .contentType("application/scim+json").content("""
                                {"Operations":[{"op":"replace","path":"displayName","value":"Renamed employee"}]}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("Renamed employee"));
        assertThat(data(submit(login.tenant().identity(), login.mappingPath() + "/preview", null))
                .get("status").asText()).isEqualTo("NO_CHANGES");
        assertThat(grants(login)).isZero();

        var session = confirm(login);
        mvc.perform(get(file).session(session).param("path", "SKILL.md"))
                .andExpect(status().isOk()).andExpect(content().string("Team instructions"));
        mvc.perform(get("/api/v1/me/namespaces").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.slug == '%s')].currentUserRole", login.team().getSlug())
                        .value(contains("MEMBER")));
        var employee = (PlatformPrincipal) session.getAttribute("platformPrincipal");
        assertThat(jdbc.queryForMap("""
                SELECT user_id, namespace_id, namespace_role, status FROM organization_namespace_entitlement_grant
                WHERE mapping_id = ?
                """, login.mapping())).containsEntry("user_id", employee.userId())
                .containsEntry("namespace_id", login.team().getId()).containsEntry("namespace_role", "MEMBER")
                .containsEntry("status", "ACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM namespace_member WHERE namespace_id = ? AND user_id = ?",
                Long.class, login.team().getId(), employee.userId())).isZero();
        assertThat(associations.associate(login.assertion()).userId()).isEqualTo(employee.userId());
        data(submit(login.tenant().identity(), login.applyPath(), null));
        assertThat(grants(login)).isOne();
        assertThat(jdbc.queryForList("""
                SELECT detail_json::jsonb ->> 'runId' FROM audit_log WHERE organization_id = ? AND actor_user_id = ?
                AND target_ref = ? AND action = 'NAMESPACE_ENTITLEMENT_MATERIALIZED'
                """, String.class, login.tenant().id(), employee.userId(), login.member())).containsExactly(login.run());
    }

    @Test
    void bindingAfterPreviewStillDeniesFirstFileReadAndInvalidatesUnappliedRun() throws Exception {
        var login = provisionedGroupLogin();
        String file = publishTeamFile(login);
        var session = confirm(login);
        mvc.perform(get(file).session(session).param("path", "SKILL.md")).andExpect(status().isForbidden());
        submit(login.tenant().identity(), login.applyPath(), null).andExpect(status().isConflict());
        assertThat(grants(login)).isZero();
    }

    @Test
    void leavingAndRejoiningGroupBeforeBindingRequiresFreshApproval() throws Exception {
        var login = provisionedGroupLogin();
        data(submit(login.tenant().identity(), login.applyPath(), null));
        groups.changeMembers(login.scope(), login.group(), Set.of(), Set.of(login.member()));
        groups.changeMembers(login.scope(), login.group(), Set.of(login.member()), Set.of());
        var session = confirm(login);
        mvc.perform(get("/api/v1/me/namespaces").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.slug == '%s')]", login.team().getSlug()).isEmpty());
        assertThat(grants(login)).isZero();
        var preview = data(submit(login.tenant().identity(), login.mappingPath() + "/preview", null));
        assertThat(preview.at("/changes/0/action").asText()).isEqualTo("ADD");
        assertThat(preview.at("/changes/0/userId").asText()).isEqualTo(
                jdbc.queryForObject("SELECT user_id FROM organization_membership WHERE id = ?", String.class, login.member()));
    }

    @Test
    void renamingAReactivatedEmployeeCannotRestoreAnInvalidatedApproval() throws Exception {
        var login = provisionedGroupLogin();
        data(submit(login.tenant().identity(), login.applyPath(), null));
        scim.replace(login.tenant().id(), login.scope().connectionId(), login.member(), directoryProfile(false));
        scim.replace(login.tenant().id(), login.scope().connectionId(), login.member(), directoryProfile(true));
        scim.patch(login.tenant().id(), login.scope().connectionId(), login.member(), mapper.readTree("""
                {"Operations":[{"op":"replace","path":"displayName","value":"Returned employee"}]}
                """));
        var preview = data(submit(login.tenant().identity(), login.mappingPath() + "/preview", null));
        assertThat(preview.at("/changes/0/membershipId").asText()).isEqualTo(login.member());
        data(submit(login.tenant().identity(), login.applyPath(), null));
        var session = confirm(login);
        mvc.perform(get("/api/v1/me/namespaces").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.slug == '%s')]", login.team().getSlug()).isEmpty());
        assertThat(grants(login)).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentDirectorySuspensionInvalidatesApprovalBeforeBinding(boolean resume) throws Exception {
        var login = provisionedGroupLogin();
        data(submit(login.tenant().identity(), login.applyPath(), null));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var confirmation = transaction.execute(tx -> {
                int writer = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                jdbc.queryForObject("SELECT id FROM directory_connection WHERE id = ? FOR UPDATE", String.class,
                        login.scope().connectionId());
                var reader = new CompletableFuture<Integer>();
                var result = executor.submit(() -> associations.associateWithAuthorityCheck(login.assertion(),
                        IdentityCorrelationPolicySettings.disabled(), () -> {
                            organizations.findByIdForUpdate(login.tenant().id()).orElseThrow();
                            connections.findByOrganizationIdAndIdForRead(login.tenant().id(), login.oidc().id()).orElseThrow();
                            reader.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                        }));
                await().atMost(Duration.ofSeconds(10)).until(() -> reader.isDone() && Boolean.TRUE.equals(
                        jdbc.queryForObject("SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, writer, reader.join())));
                // A SCIM writer must still be able to lock the employee after taking the source lock.
                jdbc.queryForObject("SELECT id FROM organization_membership WHERE id = ? FOR UPDATE NOWAIT",
                        String.class, login.member());
                var source = entities.find(DirectoryConnection.class, login.scope().connectionId());
                source.suspend(Instant.now());
                if (resume) {
                    source.activate(Instant.now());
                }
                return result;
            });
            assertThat(confirmation.get(10, TimeUnit.SECONDS).accountCreated()).isTrue();
        }
        assertThat(grants(login)).isZero();
    }

    @Test
    void verifiedEmailAndJitFallbacksCannotRedeemAnExactSubjectsApproval() throws Exception {
        var login = provisionedGroupLogin();
        data(submit(login.tenant().identity(), login.applyPath(), null));
        String domainName = login.tenant().id() + ".example.test";
        transaction.executeWithoutResult(tx -> {
            Instant now = Instant.now();
            var domain = OrganizationDomain.claim(login.tenant().id(), domainName,
                    OrganizationDomainVerificationMethod.DNS_TXT, "0".repeat(64), now);
            domain.verify(now);
            entities.persist(domain);
        });
        for (String localPart : List.of("newcomer", "employee")) {
            var lookalike = new IdentityAssertion(Optional.of(login.tenant().id()), login.oidc().id(),
                    login.assertion().issuer(), new SubjectRef(SubjectType.OIDC, "different-subject-" + localPart),
                    Optional.of(new VerifiedEmail(localPart + "@" + domainName)), Optional.of("employee"),
                    Optional.of("Employee employee"), Optional.empty(), Set.of(new Assurance("email_verified")),
                    Instant.now(), Map.of());
            var result = associations.associate(lookalike, IdentityCorrelationPolicySettings.verifiedEmailWithJit());
            if (localPart.equals("employee")) {
                assertThat(result.stage()).isEqualTo(IdentityCorrelationStage.VERIFIED_EMAIL);
                assertThat(result.membershipId()).isEqualTo(login.member());
            } else {
                assertThat(result.stage()).isEqualTo(IdentityCorrelationStage.JIT_PROVISIONING);
                assertThat(result.membershipId()).isNotEqualTo(login.member());
            }
            assertThat(grants(login)).isZero();
        }
        assertThatThrownBy(() -> associations.associate(login.assertion()))
                .isInstanceOf(EnterpriseIdentityAssociationException.class);
        assertThat(grants(login)).isZero();
    }

    @Test
    void failedMaterializationRollsBackLoginAndPreservesApprovalForRetry() throws Exception {
        var login = provisionedGroupLogin();
        data(submit(login.tenant().identity(), login.applyPath(), null));
        doThrow(new IllegalStateException("audit unavailable")).doCallRealMethod().when(audit)
                .recordOrganizationAdministration(anyString(), eq("NAMESPACE_ENTITLEMENT_MATERIALIZED"),
                        eq(login.tenant().id()), eq(login.member()), any(), anyString());
        assertThatThrownBy(() -> associations.associate(login.assertion()))
                .isInstanceOf(IllegalStateException.class).hasMessage("audit unavailable");
        assertThat(jdbc.queryForMap("SELECT status, user_id FROM organization_membership WHERE id = ?", login.member()))
                .containsEntry("status", "PROVISIONED").containsEntry("user_id", null);
        assertThat(jdbc.queryForObject("SELECT status FROM preprovisioned_login_subject WHERE membership_id = ?",
                String.class, login.member())).isEqualTo("ACTIVE");
        assertThat(grants(login)).isZero();
        assertThat(associations.associate(login.assertion()).accountCreated()).isTrue();
        assertThat(grants(login)).isOne();
    }

    @Test
    void rejectsKnownBindingsAndRollsBackRegistrationWhenAuditFails() throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true);
        var connection = activeConnectionWithNewerDraft(tenant);
        String base = preauthorizationPath(tenant);
        var existing = assertion(tenant, connection.id(), "existing");
        transaction.executeWithoutResult(tx -> entities.persist(ExternalIdentity.bind(
                ExternalIdentityCoordinate.from(existing), tenant.owner(), Instant.now())));
        submit(tenant.identity(), base, registration(member, connection, "existing")).andExpect(status().isConflict());
        String body = registration(member, connection, "new subject");
        submit(tenant.identity(), tenant.base() + "/" + connection.id() + "/suspend", "{\"confirmed\":true}")
                .andExpect(status().isOk());
        submit(tenant.identity(), base, body).andExpect(status().isConflict());

        var another = activeConnectionWithNewerDraft(tenant);
        doThrow(new RuntimeException("audit unavailable")).when(audit).recordOrganizationLoginConnection(
                eq(tenant.identity()), eq("OIDC_PREAUTHORIZATION_CREATED"), eq(tenant.id()), eq(another.id()),
                any(), anyBoolean(), anyString());
        submit(tenant.identity(), base, registration(member, another, "new subject")).andExpect(status().isInternalServerError());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM preprovisioned_login_subject WHERE organization_id = ?",
                Long.class, tenant.id())).isZero();
    }

    @Test
    void rejectsRegistrationWhenAnotherIssuerWasActivatedAfterSelection() throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true);
        var selected = activeConnectionWithNewerDraft(tenant);
        String path = tenant.base() + "/" + selected.id();
        String body = registration(member, selected, "subject-reviewed-for-original-issuer");
        ObjectNode omittedRevision = (ObjectNode) mapper.readTree(body);
        omittedRevision.remove("expectedActiveRevisionId");
        submit(tenant.identity(), preauthorizationPath(tenant), omittedRevision.toString())
                .andExpect(status().isBadRequest());

        var summary = data(mvc.perform(get(path).with(authentication(auth(tenant.identity())))));
        String next = latestId(data(submit(tenant.secrets(), revision(path, latestId(summary)) + "/secret", secretBody())));
        submit(tenant.identity(), revision(path, next) + "/test", null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
        submit(tenant.identity(), revision(path, next) + "/activate", "{\"confirmed\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.activeRevision.issuer").value("https://draft.example.com"));
        submit(tenant.identity(), preauthorizationPath(tenant), body).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM preprovisioned_login_subject WHERE organization_id = ?",
                Long.class, tenant.id())).isZero();
        employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingRegistration").doesNotExist())
                .andExpect(jsonPath("$.data.registrationAllowed").value(true));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void withdrawsPendingClaimWhileMemberIsSuspendedOrDeleted(boolean deleted) throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true);
        String directoryId = directoryId(member);
        var connection = activeConnectionWithNewerDraft(tenant);
        String path = preauthorizationPath(tenant);
        String body = registration(member, connection, "pending-subject");
        String claimId = data(submit(tenant.identity(), path, body)).path("claimId").asText();
        if (deleted) {
            scim.delete(tenant.id(), directoryId, member, null);
        } else {
            scim.replace(tenant.id(), directoryId, member, directoryProfile(false));
        }
        var verified = assertion(tenant, connection.id(), "pending-subject");
        assertThatThrownBy(() -> associations.associate(verified)).isInstanceOf(EnterpriseIdentityAssociationException.class);
        employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipStatus").value(deleted ? "DEPROVISIONED" : "SUSPENDED"))
                .andExpect(jsonPath("$.data.oidcLinked").value(false))
                .andExpect(jsonPath("$.data.pendingRegistration.claimId").value(claimId))
                .andExpect(jsonPath("$.data.registrationAllowed").value(false));
        mvc.perform(get(directoryEmployeesPath(tenant)).param("q", member).with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].membershipStatus").value(deleted ? "DEPROVISIONED" : "SUSPENDED"))
                .andExpect(jsonPath("$.data.items[0].pendingRegistration.claimId").value(claimId));
        submit(tenant.identity(), path, body).andExpect(status().isNotFound());
        mvc.perform(get(path + "/candidates").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].membershipId").value(member))
                .andExpect(jsonPath("$.data.items[0].claimId").value(claimId));
        removeClaim(tenant, claimId).andExpect(status().isOk());
        mvc.perform(get(path + "/candidates").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));

        var restored = deleted ? scim.create(tenant.id(), directoryId, directoryProfile(true))
                : scim.replace(tenant.id(), directoryId, member, directoryProfile(true));
        assertThat(restored.id()).isEqualTo(member);
        assertThat(restored.active()).isTrue();
        assertThatThrownBy(() -> associations.associate(verified)).isInstanceOf(EnterpriseIdentityAssociationException.class);
        mvc.perform(get(path + "/candidates").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].membershipId").value(member))
                .andExpect(jsonPath("$.data.items[0].claimId").doesNotExist());
        assertThat(jdbc.queryForMap("SELECT status, user_id FROM organization_membership WHERE id = ?", member))
                .containsEntry("status", "PROVISIONED").containsEntry("user_id", null);
        employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipStatus").value("PROVISIONED"))
                .andExpect(jsonPath("$.data.oidcLinked").value(false))
                .andExpect(jsonPath("$.data.pendingRegistration").doesNotExist())
                .andExpect(jsonPath("$.data.registrationAllowed").value(true));
    }

    @Test
    void resumesExistingOidcBindingAfterScimReactivation() throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true);
        String directoryId = directoryId(member);
        var connection = activeConnectionWithNewerDraft(tenant);
        data(submit(tenant.identity(), preauthorizationPath(tenant), registration(member, connection, "bound-subject")));
        var verified = assertion(tenant, connection.id(), "bound-subject");
        var initial = associations.associate(verified);
        assertThat(initial.membershipId()).isEqualTo(member);
        employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.oidcLinked").value(true))
                .andExpect(jsonPath("$.data.pendingRegistration").doesNotExist());
        assertThat(scim.replace(tenant.id(), directoryId, member, directoryProfile(false)).active()).isFalse();
        assertThatThrownBy(() -> associations.associate(verified)).isInstanceOf(EnterpriseIdentityAssociationException.class);
        employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipStatus").value("SUSPENDED"))
                .andExpect(jsonPath("$.data.oidcLinked").value(true));
        assertThat(scim.replace(tenant.id(), directoryId, member, directoryProfile(true)).active()).isTrue();
        var restored = associations.associate(verified);
        assertThat(restored.accountCreated()).isFalse();
        assertThat(restored.userId()).isEqualTo(initial.userId());
        assertThat(restored.membershipId()).isEqualTo(member);
        assertThat(restored.externalIdentityId()).isEqualTo(initial.externalIdentityId());
        employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.oidcLinked").value(true));
        assertThat(jdbc.queryForList("""
                SELECT kind, source_key, organization_member_id, automatic_eligible
                FROM namespace_enrollment_fact WHERE user_id = ? ORDER BY kind
                """, initial.userId())).satisfiesExactly(
                fact -> assertThat(fact).containsEntry("kind", "ACTIVATION")
                        .containsEntry("source_key", "enterprise:" + connection.id())
                        .containsEntry("organization_member_id", member).containsEntry("automatic_eligible", false),
                fact -> assertThat(fact).containsEntry("kind", "ORGANIZATION_BINDING")
                        .containsEntry("source_key", "enterprise:" + connection.id())
                        .containsEntry("organization_member_id", member).containsEntry("automatic_eligible", false));

        transaction.executeWithoutResult(tx -> entities.find(UserAccount.class, restored.userId()).setStatus(UserStatus.DISABLED));
        assertThatThrownBy(() -> associations.associate(verified)).isInstanceOf(EnterpriseIdentityAssociationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"directory", "directory-allowlist", "oidc", "oidc-login", "enterprise-allowlist", "identity-core"})
    void withdrawalRemainsAuthorizedWhenRegistrationIsDisabled(String disabledGate) throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true);
        String available = directoryMember(tenant, "another", true);
        var connection = activeConnectionWithNewerDraft(tenant);
        String path = preauthorizationPath(tenant);
        String claim = data(submit(tenant.identity(), path, registration(member, connection, "withdraw-me"))).path("claimId").asText();
        try {
            switch (disabledGate) {
                case "directory" -> directory.setEnabled(false);
                case "directory-allowlist" -> directory.setOrganizationAllowlist(Set.of());
                case "oidc" -> settings.setEnabled(false);
                case "oidc-login" -> rollout.setOidcLoginEnabled(false);
                case "enterprise-allowlist" -> rollout.setOrganizationAllowlist(Set.of());
                case "identity-core" -> core.setMode(IdentityCoreMode.LEGACY);
                default -> throw new AssertionError(disabledGate);
            }
            mvc.perform(get(path + "/candidates").with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.items[0].claimId").value(claim));
            employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.pendingRegistration.claimId").value(claim));
            employee(tenant, tenant.identity(), available).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.registrationAllowed").value(false));
            mvc.perform(get(path + "/candidates").with(authentication(auth(tenant.secrets()))))
                    .andExpect(status().isForbidden());
            mvc.perform(delete(path + "/" + claim).with(authentication(auth(tenant.secrets()))).with(csrf()))
                    .andExpect(status().isForbidden());
            submit(tenant.identity(), path, registration(available, connection, "new")).andExpect(status().isNotFound());
            removeClaim(tenant, claim).andExpect(status().isOk());
            employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.pendingRegistration").doesNotExist())
                    .andExpect(jsonPath("$.data.registrationAllowed").value(false));
            mvc.perform(get(path + "/candidates").with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        } finally {
            directory.setEnabled(true);
            settings.setEnabled(true);
            rollout.setOidcLoginEnabled(true);
            core.setMode(IdentityCoreMode.ACTIVE);
            enablePreauthorization(tenant);
        }
        assertThatThrownBy(() -> associations.associate(assertion(tenant, connection.id(), "withdraw-me")))
                .isInstanceOf(EnterpriseIdentityAssociationException.class);
    }

    @Test
    void legacyTrustedClaimBlocksCollisionsWithoutBecomingWithdrawable() throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true);
        String other = directoryMember(tenant, "another", true);
        var connection = activeConnectionWithNewerDraft(tenant);
        String path = preauthorizationPath(tenant);
        var coordinate = ExternalIdentityCoordinate.from(assertion(tenant, connection.id(), "legacy-subject"));
        String legacyId = transaction.execute(tx -> {
            var legacy = PreProvisionedLoginSubject.claim(tenant.id(), member, coordinate, Instant.now());
            entities.persist(legacy);
            return legacy.getId();
        });
        mvc.perform(get(path + "/candidates").with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].membershipId").value(other));
        employee(tenant, tenant.identity(), member).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membershipStatus").value("PROVISIONED"))
                .andExpect(jsonPath("$.data.oidcLinked").value(false))
                .andExpect(jsonPath("$.data.pendingRegistration").doesNotExist())
                .andExpect(jsonPath("$.data.registrationAllowed").value(false));
        submit(tenant.identity(), path, registration(member, connection, "legacy-subject")).andExpect(status().isConflict());
        submit(tenant.identity(), path, registration(member, connection, "new-subject")).andExpect(status().isConflict());
        submit(tenant.identity(), path, registration(other, connection, "legacy-subject")).andExpect(status().isConflict());
        removeClaim(tenant, legacyId).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT status FROM preprovisioned_login_subject WHERE id = ?", String.class, legacyId))
                .isEqualTo("ACTIVE");
    }

    private record ProvisionedGroupLogin(Tenant tenant, SelectedConnection oidc, IdentityAssertion assertion,
                                         String member, Scope scope, String group, Namespace team, String mapping, String run) {
        String mappingPath() { return "/api/v1/organizations/" + tenant.id() + "/namespace-entitlements/" + mapping; }
        String applyPath() { return mappingPath() + "/runs/" + run + "/apply"; }
    }

    private ProvisionedGroupLogin provisionedGroupLogin() throws Exception {
        Tenant tenant = tenant();
        enablePreauthorization(tenant);
        String member = directoryMember(tenant, "employee", true, tenant.id() + ".example.test");
        var oidc = activeConnectionWithNewerDraft(tenant);
        String subject = "employee-subject";
        data(submit(tenant.identity(), preauthorizationPath(tenant), registration(member, oidc, subject)));
        var scope = new Scope(tenant.id(), directoryId(member));
        var group = groups.insert(scope, UUID.randomUUID().toString(), "engineering", "Engineering");
        groups.changeMembers(scope, group.id(), Set.of(member), Set.of());
        var team = transaction.execute(tx -> {
            var namespace = new Namespace("team-" + UUID.randomUUID(), "Engineering", tenant.identity());
            entities.persist(namespace);
            entities.flush();
            entities.persist(new NamespaceMember(namespace.getId(), tenant.identity(), NamespaceRole.OWNER));
            return namespace;
        });
        String base = "/api/v1/organizations/" + tenant.id() + "/namespace-entitlements";
        String mapping = data(submit(tenant.identity(), base, mapper.createObjectNode()
                .put("connectionId", scope.connectionId()).put("externalGroupId", group.externalId())
                .put("namespaceId", team.getId()).put("namespaceRole", "MEMBER").toString())).get("id").asText();
        var preview = data(submit(tenant.identity(), base + "/" + mapping + "/preview", null));
        assertThat(preview.get("status").asText()).isEqualTo("PREVIEWED");
        assertThat(preview.get("changes")).hasSize(1);
        assertThat(preview.at("/changes/0/action").asText()).isEqualTo("ADD");
        assertThat(preview.at("/changes/0/membershipId").asText()).isEqualTo(member);
        assertThat(preview.at("/changes/0").hasNonNull("userId")).isFalse();
        return new ProvisionedGroupLogin(tenant, oidc, assertion(tenant, oidc.id(), subject), member, scope, group.id(),
                team, mapping, preview.get("id").asText());
    }

    private MockHttpSession confirm(ProvisionedGroupLogin login) throws Exception {
        String attempt = "a" + "T".repeat(43);
        String binding = "B".repeat(43);
        String handle = connections.findById(login.oidc().id()).orElseThrow().getPublicHandle();
        var pending = new EnterpriseLoginConfirmationStore.PendingLogin(handle, login.oidc().activeRevisionId(), "/",
                login.assertion(), "Employee", null);
        when(confirmations.read(attempt, binding)).thenReturn(pending);
        when(confirmations.consume(attempt, binding)).thenReturn(pending);
        var request = mvc.perform(post("/api/v1/auth/enterprise/confirmation/{attempt}/continue", attempt).secure(true)
                        .cookie(new Cookie("__Secure-SKILLHUB_ENT_CONFIRMATION", binding)).with(csrf()))
                .andExpect(status().isOk()).andReturn().getRequest();
        var session = (MockHttpSession) request.getSession(false);
        assertThat(session.getAttribute("enterprise.membershipId")).isEqualTo(login.member());
        return session;
    }

    private String publishTeamFile(ProvisionedGroupLogin login) {
        byte[] contents = "Team instructions".getBytes(StandardCharsets.UTF_8);
        String key = "fixture/" + login.team().getSlug() + "/SKILL.md";
        transaction.executeWithoutResult(tx -> {
            var skill = new Skill(login.team().getId(), "team-manual", login.tenant().identity(), SkillVisibility.NAMESPACE_ONLY);
            entities.persist(skill);
            entities.flush();
            var version = new SkillVersion(skill.getId(), "1.0.0", login.tenant().identity());
            version.setStatus(SkillVersionStatus.PUBLISHED);
            version.setPublishedAt(Instant.now());
            version.setDownloadReady(true);
            entities.persist(version);
            entities.flush();
            skill.setLatestVersionId(version.getId());
            entities.persist(new SkillFile(version.getId(), "SKILL.md", (long) contents.length,
                    "text/markdown", org.apache.commons.codec.digest.DigestUtils.sha256Hex(contents), key));
        });
        when(storage.exists(key)).thenReturn(true);
        when(storage.getObject(key)).thenAnswer(ignored -> new ByteArrayInputStream(contents));
        return "/api/v1/skills/" + login.team().getSlug() + "/team-manual/versions/1.0.0/file";
    }

    private long grants(ProvisionedGroupLogin login) {
        return jdbc.queryForObject("SELECT count(*) FROM organization_namespace_entitlement_grant WHERE mapping_id = ?",
                Long.class, login.mapping());
    }

    private String directoryId(String membershipId) {
        return jdbc.queryForObject("SELECT split_part(source_id, ':', 1) FROM organization_membership WHERE id = ?",
                String.class, membershipId);
    }

    private ScimUserRequest directoryProfile(boolean active) {
        return new ScimUserRequest(List.of("urn:ietf:params:scim:schemas:core:2.0:User"), "employee", "employee",
                "Employee", active, null, List.of(), null);
    }

    private void enablePreauthorization(Tenant... tenants) {
        var ids = java.util.Arrays.stream(tenants).map(Tenant::id).collect(java.util.stream.Collectors.toSet());
        directory.setOrganizationAllowlist(ids);
        rollout.setOrganizationAllowlist(ids);
    }

    private String directoryMember(Tenant tenant, String name, boolean scim) {
        return directoryMember(tenant, name, scim, "example.com");
    }

    private String directoryMember(Tenant tenant, String name, boolean scim, String emailDomain) {
        return transaction.execute(tx -> {
            Instant now = Instant.now();
            var source = scim ? DirectoryConnection.create(tenant.id(), tenant.owner(), "0".repeat(64), "fixture", now)
                    : DirectoryConnection.createFeishu(tenant.id(), tenant.owner(), now);
            source.activate(now);
            entities.persist(source);
            var member = OrganizationMembership.directoryProvisioned(tenant.id(), source.getId() + ":" + name, name,
                    "Employee " + name, name + "@" + emailDomain, null, null, now);
            entities.persist(member);
            return member.getId();
        });
    }

    private record SelectedConnection(String id, String activeRevisionId) {}

    private SelectedConnection activeConnectionWithNewerDraft(Tenant tenant) throws Exception {
        var draft = data(submit(tenant.identity(), tenant.base(), CONNECTION_CONFIG));
        String id = draft.path("id").asText();
        String path = tenant.base() + "/" + id;
        String revisionId = latestId(data(submit(tenant.secrets(), revision(path, latestId(draft)) + "/secret", secretBody())));
        submit(tenant.identity(), revision(path, revisionId) + "/test", null).andExpect(status().isOk());
        submit(tenant.identity(), revision(path, revisionId) + "/activate", "{\"confirmed\":true}").andExpect(status().isOk());
        submit(tenant.identity(), path + "/revisions", revisionBody(revisionId, "https://draft.example.com"))
                .andExpect(status().isOk());
        return new SelectedConnection(id, revisionId);
    }

    private String registration(String membershipId, SelectedConnection connection, String subject) {
        return mapper.createObjectNode().put("membershipId", membershipId).put("loginConnectionId", connection.id())
                .put("expectedActiveRevisionId", connection.activeRevisionId())
                .put("subject", subject).toString();
    }

    private static String directoryEmployeesPath(Tenant tenant) {
        return "/api/v1/organizations/" + tenant.id() + "/directory-employees";
    }

    private ResultActions employee(Tenant tenant, String actor, String membershipId) throws Exception {
        return mvc.perform(get(directoryEmployeesPath(tenant) + "/" + membershipId).with(authentication(auth(actor))));
    }

    private String addOrganizationViewer(Tenant tenant, OrganizationRole role) {
        return transaction.execute(tx -> {
            String userId = "viewer-" + UUID.randomUUID();
            Instant now = Instant.now();
            entities.persist(new UserAccount(userId, userId, userId + "@example.com", ""));
            entities.flush();
            var membership = OrganizationMembership.provisioned(tenant.id(), MembershipSourceType.MANUAL,
                    "manual-" + userId, userId, null, now);
            membership.activate(userId, now);
            entities.persist(membership);
            entities.persist(OrganizationRoleBinding.grant(tenant.id(), userId, role, tenant.owner(), now));
            return userId;
        });
    }

    private static String preauthorizationPath(Tenant tenant) {
        return "/api/v1/organizations/" + tenant.id() + "/oidc-preauthorizations";
    }

    private ResultActions removeClaim(Tenant tenant, String claimId) throws Exception {
        return mvc.perform(delete(preauthorizationPath(tenant) + "/" + claimId)
                .with(authentication(auth(tenant.identity()))).with(csrf()));
    }

    private IdentityAssertion assertion(Tenant tenant, String connectionId, String subject) {
        return new IdentityAssertion(Optional.of(tenant.id()), connectionId, URI.create("https://idp.example.com"),
                new SubjectRef(SubjectType.OIDC, subject), Optional.empty(), Optional.empty(), Optional.of("Employee"),
                Optional.empty(), Set.of(), Instant.now(), Map.of());
    }

    @Test
    void separateAdminsConfigureProbeAndActivateWithoutDisclosingCredential() throws Exception {
        Tenant tenant = tenant();
        Tenant outsider = tenant();
        String base = tenant.base();

        submit(tenant.secrets(), base, CONNECTION_CONFIG).andExpect(status().isForbidden());
        submit(tenant.owner(), base, CONNECTION_CONFIG).andExpect(status().isForbidden());
        submit(tenant.identity(), base, CONNECTION_CONFIG.replace(
                "\"clientId\":\"skillhub\"", "\"clientId\":\"skillhub\",\"clientSecret\":\"" + FAKE_CREDENTIAL + "\""))
                .andExpect(status().isBadRequest());

        JsonNode draft = data(submit(tenant.identity(), base, CONNECTION_CONFIG));
        String connectionId = draft.path("id").asText();
        String connection = base + "/" + connectionId;
        String initial = latestId(draft);
        assertThat(draft.path("latestRevision").path("secretConfigured").asBoolean()).isFalse();
        mvc.perform(get(outsider.base() + "/" + connectionId).with(authentication(auth(outsider.identity()))))
                .andExpect(status().isNotFound());
        submit(tenant.identity(), revision(connection, initial) + "/test", null).andExpect(status().isConflict());
        submit(tenant.identity(), revision(connection, initial) + "/secret", secretBody()).andExpect(status().isForbidden());
        submit(tenant.secrets(), revision(connection, initial) + "/secret",
                "{\"clientSecret\":\"" + FAKE_CREDENTIAL + "\",\"issuer\":\"https://other.example.com\"}")
                .andExpect(status().isBadRequest());

        JsonNode wired = data(submit(tenant.secrets(), revision(connection, initial) + "/secret", secretBody()));
        String wiredRevision = latestId(wired);
        assertThat(wiredRevision).isNotEqualTo(initial);
        assertThat(wired.path("latestRevision").path("secretConfigured").asBoolean()).isTrue();
        assertThat(wired.toString()).doesNotContain(FAKE_CREDENTIAL, "secretBindingVersion", "ciphertext");
        submit(tenant.secrets(), revision(connection, initial) + "/secret", secretBody()).andExpect(status().isConflict());
        submit(tenant.secrets(), revision(connection, wiredRevision) + "/test", null).andExpect(status().isForbidden());
        submit(tenant.identity(), revision(connection, wiredRevision) + "/activate", "{\"confirmed\":true}")
                .andExpect(status().isConflict());
        submit(tenant.identity(), revision(connection, wiredRevision) + "/test", null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
        submit(tenant.identity(), revision(connection, wiredRevision) + "/activate", "{\"confirmed\":false}")
                .andExpect(status().isBadRequest());
        submit(tenant.identity(), revision(connection, wiredRevision) + "/activate", "{\"confirmed\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.activeRevisionId").value(wiredRevision));

        JsonNode next = data(submit(tenant.identity(), connection + "/revisions",
                revisionBody(wiredRevision, "https://new-idp.example.com")));
        assertThat(next.path("activeRevisionId").asText()).isEqualTo(wiredRevision);
        assertThat(next.path("latestRevision").path("secretConfigured").asBoolean()).isFalse();
        submit(tenant.identity(), revision(connection, wiredRevision) + "/activate", "{\"confirmed\":true}")
                .andExpect(status().isConflict());
        submit(tenant.secrets(), connection + "/suspend", "{\"confirmed\":true}").andExpect(status().isForbidden());
        submit(tenant.identity(), connection + "/suspend", "{\"confirmed\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("SUSPENDED"));
        submit(tenant.identity(), connection + "/disable", "{\"confirmed\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED"));
        submit(tenant.secrets(), revision(connection, latestId(next)) + "/secret", secretBody())
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForList(
                "SELECT ciphertext FROM login_connection_secret_version WHERE connection_id = ?",
                byte[].class, connectionId)).singleElement().satisfies(ciphertext ->
                assertThat(ciphertext).isNotEqualTo(FAKE_CREDENTIAL.getBytes(StandardCharsets.UTF_8)));
        assertThat(jdbc.queryForList("""
                SELECT detail_json::text FROM audit_log WHERE organization_id = ? AND target_ref = ?
                """, String.class, tenant.id(), connectionId)).isNotEmpty().allSatisfy(detail ->
                assertThat(detail).doesNotContain(FAKE_CREDENTIAL, "idp.example.com", "\"skillhub\""));
    }

    @Test
    void resumesPreviouslyActivatedRevisionWhilePreservingFailedDraft() throws Exception {
        Tenant tenant = tenant();
        Tenant outsider = tenant();
        String confirm = "{\"confirmed\":true}";
        JsonNode created = data(submit(tenant.identity(), tenant.base(), CONNECTION_CONFIG));
        String connectionId = created.path("id").asText();
        String connection = tenant.base() + "/" + connectionId;
        String initialRevision = latestId(created);
        assertThat(created.path("activeRevision").isNull()).isTrue();
        submit(tenant.identity(), revision(connection, initialRevision) + "/resume", confirm)
                .andExpect(status().isConflict());

        String active = latestId(data(submit(tenant.secrets(),
                revision(connection, initialRevision) + "/secret", secretBody())));
        submit(tenant.identity(), revision(connection, active) + "/test", null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
        submit(tenant.identity(), revision(connection, active) + "/activate", confirm)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.activeRevision.revision").value(2));

        JsonNode draft = data(submit(tenant.identity(), connection + "/revisions",
                revisionBody(active, "https://new-idp.example.com")));
        String failed = latestId(data(submit(tenant.secrets(),
                revision(connection, latestId(draft)) + "/secret", secretBody())));
        doThrow(new OidcConnectionProbe.Failure(OidcConnectionProbe.Reason.INVALID_METADATA)).when(probe).verify(any());
        submit(tenant.identity(), revision(connection, failed) + "/test", null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(false));

        submit(tenant.identity(), connection + "/suspend", confirm)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("SUSPENDED"));
        String resume = revision(connection, active) + "/resume";
        submit(tenant.secrets(), resume, confirm).andExpect(status().isForbidden());
        submit(outsider.identity(), revision(outsider.base() + "/" + connectionId, active) + "/resume", confirm)
                .andExpect(status().isNotFound());
        submit(tenant.identity(), resume, "{\"confirmed\":false}").andExpect(status().isBadRequest());
        submit(tenant.identity(), revision(connection, failed) + "/resume", confirm)
                .andExpect(status().isConflict());
        submit(tenant.identity(), revision(connection, failed) + "/activate", confirm)
                .andExpect(status().isConflict());

        JsonNode resumed = data(submit(tenant.identity(), resume, confirm));
        assertThat(resumed.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(resumed.path("activeRevisionId").asText()).isEqualTo(active);
        assertThat(resumed.path("activeRevision").path("id").asText()).isEqualTo(active);
        assertThat(resumed.path("activeRevision").path("issuer").asText()).isEqualTo("https://idp.example.com");
        assertThat(resumed.path("activeRevision").path("secretConfigured").asBoolean()).isTrue();
        assertThat(resumed.path("latestRevision").path("issuer").asText()).isEqualTo("https://new-idp.example.com");
        assertThat(latestId(resumed)).isEqualTo(failed);
        assertThat(resumed.path("health").path("status").asText()).isEqualTo("FAILED");
        assertThat(resumed.toString()).doesNotContain(FAKE_CREDENTIAL, "secretBindingVersion", "ciphertext");
        submit(tenant.identity(), resume, confirm).andExpect(status().isOk());
        assertThat(jdbc.queryForList("""
                SELECT detail_json::text FROM audit_log
                WHERE organization_id = ? AND target_ref = ? AND action = 'LOGIN_CONNECTION_RESUMED'
                """, String.class, tenant.id(), connectionId)).singleElement()
                .satisfies(detail -> assertThat(detail).contains(active, "SUSPENDED", "ACTIVE"));

        submit(tenant.identity(), connection + "/disable", confirm).andExpect(status().isOk());
        submit(tenant.identity(), resume, confirm).andExpect(status().isConflict());
    }

    @Test
    void failedRetestClearsSuccessAndDisabledSwitchKeepsSummaryReadable() throws Exception {
        Tenant tenant = tenant();
        JsonNode draft = data(submit(tenant.identity(), tenant.base(), CONNECTION_CONFIG));
        String connection = tenant.base() + "/" + draft.path("id").asText();
        String withSecret = latestId(data(submit(tenant.secrets(),
                revision(connection, latestId(draft)) + "/secret", secretBody())));
        String test = revision(connection, withSecret) + "/test";
        submit(tenant.identity(), test, null).andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(true));
        doThrow(new OidcConnectionProbe.Failure(OidcConnectionProbe.Reason.INVALID_METADATA)).when(probe).verify(any());
        submit(tenant.identity(), test, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(false))
                .andExpect(jsonPath("$.data.failureReason").value("INVALID_METADATA"));
        mvc.perform(get(connection).with(authentication(auth(tenant.identity()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.health.status").value("FAILED"));
        submit(tenant.identity(), revision(connection, withSecret) + "/activate", "{\"confirmed\":true}")
                .andExpect(status().isConflict());

        settings.setEnabled(false);
        try {
            mvc.perform(get(tenant.base() + "/management").with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(false));
            mvc.perform(get(tenant.base()).with(authentication(auth(tenant.identity()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
            submit(tenant.identity(), test, null).andExpect(status().isNotFound());
        } finally {
            settings.setEnabled(true);
        }
    }

    @Test
    void successfulProbeCannotMarkAReplacedRevisionAsCurrent() throws Exception {
        Tenant tenant = tenant();
        JsonNode draft = data(submit(tenant.identity(), tenant.base(), CONNECTION_CONFIG));
        String connectionId = draft.path("id").asText();
        String connection = tenant.base() + "/" + connectionId;
        String tested = latestId(data(submit(tenant.secrets(),
                revision(connection, latestId(draft)) + "/secret", secretBody())));
        var entered = new CountDownLatch(1);
        var allowProbeToFinish = new CountDownLatch(1);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            entered.countDown();
            assertThat(allowProbeToFinish.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(probe).verify(any());

        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> submit(tenant.identity(), revision(connection, tested) + "/test", null)
                    .andReturn().getResponse().getStatus());
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                submit(tenant.identity(), connection + "/revisions", revisionBody(tested, "https://other.example.com"))
                        .andExpect(status().isOk());
            } finally {
                allowProbeToFinish.countDown();
            }
            assertThat(result.get(15, TimeUnit.SECONDS)).isEqualTo(409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_operation WHERE connection_id = ?",
                Integer.class, connectionId)).isZero();
    }

    @Test
    void auditFailureRollsBackSecretAndRevision() throws Exception {
        Tenant tenant = tenant();
        JsonNode draft = data(submit(tenant.identity(), tenant.base(), CONNECTION_CONFIG));
        String id = draft.path("id").asText();
        String connection = tenant.base() + "/" + id;
        doThrow(new RuntimeException("test audit failure")).when(audit).recordOrganizationLoginConnection(
                eq(tenant.secrets()), eq("LOGIN_CONNECTION_SECRET_WRITTEN"), eq(tenant.id()), eq(id),
                any(), anyBoolean(), anyString());
        submit(tenant.secrets(), revision(connection, latestId(draft)) + "/secret", secretBody())
                .andExpect(status().isInternalServerError());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM login_connection_secret_version WHERE connection_id = ?",
                Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM login_connection_revision WHERE connection_id = ?",
                Integer.class, id)).isEqualTo(1);
    }

    @Test
    void confirmationAuthorityReadLocksBlockAConcurrentConnectionWriteUntilCommit() throws Exception {
        Tenant tenant = tenant();
        String connectionId = data(submit(tenant.identity(), tenant.base(), CONNECTION_CONFIG)).path("id").asText();
        try (var writer = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(ignored -> {
                assertThat(organizations.findByIdForUpdate(tenant.id())).isPresent();
                assertThat(connections.findByOrganizationIdAndIdForRead(tenant.id(), connectionId)).isPresent();

                var blocked = writer.submit(() -> transaction.execute(status -> {
                    jdbc.execute("SET LOCAL lock_timeout = '500ms'");
                    return jdbc.update("UPDATE login_connection SET status = 'DISABLED' WHERE id = ?", connectionId);
                }));
                assertThatThrownBy(() -> blocked.get(5, TimeUnit.SECONDS))
                        .rootCause().isInstanceOfSatisfying(SQLException.class,
                                failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
            });
        }

        assertThat(jdbc.update("UPDATE login_connection SET status = 'DISABLED' WHERE id = ?", connectionId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM login_connection WHERE id = ?", String.class, connectionId))
                .isEqualTo("DISABLED");
    }

    @Test
    void selfLinkAuthorityReadLockBlocksConcurrentDeprovisionUntilCommit() {
        Tenant tenant = tenant();
        var membership = memberships.findCurrentByOrganizationIdAndUserId(tenant.id(), tenant.owner())
                .orElseThrow();
        try (var writer = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(ignored -> {
                assertThat(memberships.lockActiveAuthorityForRead(
                        tenant.id(), membership.getId(), tenant.owner(), membership.getAuthorityVersion()))
                        .isTrue();
                assertThat(memberships.lockActiveAuthorityForRead(
                        tenant.id(), membership.getId(), tenant.secrets(), membership.getAuthorityVersion()))
                        .isFalse();

                var blocked = writer.submit(() -> transaction.execute(status -> {
                    jdbc.execute("SET LOCAL lock_timeout = '500ms'");
                    return deprovisionMembership(membership.getId());
                }));
                assertThatThrownBy(() -> blocked.get(5, TimeUnit.SECONDS))
                        .rootCause().isInstanceOfSatisfying(SQLException.class,
                                failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
            });
        }

        assertThat(deprovisionMembership(membership.getId())).isEqualTo(1);
        boolean deprovisionedAuthority = transaction.execute(ignored -> memberships.lockActiveAuthorityForRead(
                tenant.id(), membership.getId(), tenant.owner(), membership.getAuthorityVersion() + 1));
        assertThat(deprovisionedAuthority).isFalse();
    }

    @Test
    void selfLinkAuthorityChecksDatabaseVersionEvenAfterMembershipWasLoaded() {
        Tenant tenant = tenant();
        try (var writer = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(ignored -> {
                var membership = memberships.findCurrentByOrganizationIdAndUserId(tenant.id(), tenant.owner())
                        .orElseThrow();
                var version = membership.getAuthorityVersion();
                var changed = writer.submit(() -> jdbc.update("""
                        UPDATE organization_membership SET authority_version = authority_version + 1, version = version + 1
                        WHERE id = ?
                        """, membership.getId()));
                assertThat(changed).succeedsWithin(java.time.Duration.ofSeconds(5)).isEqualTo(1);

                // The entity in the transaction still carries the version of the initial proof.
                assertThat(membership.getAuthorityVersion()).isEqualTo(version);
                assertThat(memberships.lockActiveAuthorityForRead(
                        tenant.id(), membership.getId(), tenant.owner(), version)).isFalse();
            });
        }
    }

    private int deprovisionMembership(String id) {
        return jdbc.update("""
                UPDATE organization_membership SET status = 'DEPROVISIONED', deprovisioned_at = CURRENT_TIMESTAMP,
                    authority_version = authority_version + 1, version = version + 1
                WHERE id = ?
                """, id);
    }

    private Tenant tenant() {
        return transaction.execute(ignored -> {
            String suffix = UUID.randomUUID().toString();
            String owner = "owner-" + suffix;
            String identity = "identity-" + suffix;
            String secrets = "secrets-" + suffix;
            Instant now = Instant.now();
            for (String userId : List.of(owner, identity, secrets)) {
                entities.persist(new UserAccount(userId, userId, userId + "@example.com", ""));
            }
            entities.flush();
            var organization = Organization.create("team-" + suffix, "Company", owner, now);
            entities.persist(organization);
            entities.flush();
            for (String userId : List.of(owner, identity, secrets)) {
                var membership = OrganizationMembership.provisioned(organization.getId(), MembershipSourceType.MANUAL,
                        "manual-" + userId, userId, userId + "@example.com", now);
                membership.activate(userId, now);
                entities.persist(membership);
            }
            entities.flush();
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), owner, OrganizationRole.ORG_OWNER, owner, now));
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), identity, OrganizationRole.IDENTITY_ADMIN, owner, now));
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), secrets, OrganizationRole.LOGIN_SECRET_ADMIN, owner, now));
            return new Tenant(organization.getId(), owner, identity, secrets);
        });
    }

    private ResultActions submit(String userId, String path, String body) throws Exception {
        var request = post(path).with(authentication(auth(userId))).with(csrf());
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request);
    }

    private JsonNode data(ResultActions response) throws Exception {
        return mapper.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .path("data");
    }

    private String secretBody() {
        return "{\"clientSecret\":\"" + FAKE_CREDENTIAL + "\"}";
    }

    private static String latestId(JsonNode response) {
        return response.path("latestRevision").path("id").asText();
    }

    private static String revision(String connection, String revisionId) {
        return connection + "/revisions/" + revisionId;
    }

    private static String revisionBody(String revisionId, String issuer) {
        return "{\"expectedRevisionId\":\"" + revisionId + "\",\"issuer\":\"" + issuer
                + "\",\"clientId\":\"skillhub\"}";
    }

    private static UsernamePasswordAuthenticationToken auth(String userId) {
        var principal = new PlatformPrincipal(userId, userId, userId + "@example.com", "", "github", Set.of());
        return new UsernamePasswordAuthenticationToken(principal, null, List.of());
    }

    private record Tenant(String id, String owner, String identity, String secrets) {
        private String base() {
            return "/api/v1/organizations/" + id + "/login-connections";
        }
    }
}
