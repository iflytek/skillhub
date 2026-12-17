package com.iflytek.skillhub.service.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.federation.association.DirectoryMembershipBindingEvent;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.domain.namespace.EffectiveNamespaceMember;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.organization.DirectoryConnection;
import com.iflytek.skillhub.domain.organization.DirectoryGroup;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationRoleBinding;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeAccessQueryRepository;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository.Member;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false",
        "skillhub.bootstrap.admin.enabled=false"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class NamespaceEntitlementIntegrationTest {

    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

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

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transaction;
    @Autowired ApplicationEventPublisher events;
    @Autowired NamespaceAccessService namespaceAccess;
    @Autowired DirectoryGroupRepository groups;
    @Autowired DirectoryReconciliationRepository reconciliationSources;
    @MockitoSpyBean OrganizationDirectoryEmployeeAccessQueryRepository employeeAccessQueries;
    @MockitoBean DirectoryProvisioningProperties directoryProvisioning;
    @MockitoBean FeishuDirectoryProperties feishuDirectory;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService searchRebuild;

    @org.junit.jupiter.api.BeforeEach
    void enableFeishuGroupProjection() {
        org.mockito.Mockito.when(feishuDirectory.allows(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);
        org.mockito.Mockito.when(feishuDirectory.getAppId()).thenReturn("cli_fixture");
        org.mockito.Mockito.when(directoryProvisioning.isGroupsEnabled()).thenReturn(true);
        org.mockito.Mockito.when(directoryProvisioning.allows(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);
    }

    @Test
    void previewApplyReplayAndSourceRevocationPreserveManualMembership() throws Exception {
        Fixture fixture = fixture();

        submit(fixture.base(), fixture.memberAdmin(), createBody(fixture))
                .andExpect(status().isForbidden());
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        assertThat(mapping.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(mapping.path("manageable").asBoolean()).isTrue();

        mvc.perform(get("/api/v1/me/namespaces").with(authentication(auth(fixture.bob()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

        JsonNode preview = data(submit(mappingPath + "/preview", fixture.identityAdmin(), null));
        assertThat(preview.path("status").asText()).isEqualTo("PREVIEWED");
        assertThat(preview.path("changes")).hasSize(2);
        String runPath = mappingPath + "/runs/" + preview.path("id").asText() + "/apply";
        JsonNode applied = data(submit(runPath, fixture.identityAdmin(), null));
        assertThat(applied.path("status").asText()).isEqualTo("APPLIED");
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isEqualTo(2);

        JsonNode visible = mapper.readTree(mvc.perform(
                        get("/api/v1/me/namespaces").with(authentication(auth(fixture.bob()))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).path("data");
        assertThat(visible.toString()).contains(fixture.namespaceSlug());

        JsonNode replayed = data(submit(runPath, fixture.identityAdmin(), null));
        assertThat(replayed.path("status").asText()).isEqualTo("APPLIED");
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isEqualTo(2);
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_APPLIED")).isEqualTo(1);

        JsonNode unchanged = data(submit(mappingPath + "/preview", fixture.identityAdmin(), null));
        assertThat(unchanged.path("status").asText()).isEqualTo("NO_CHANGES");
        assertThat(unchanged.path("changes")).isEmpty();
        JsonNode unchangedReplay = data(submit(
                mappingPath + "/runs/" + unchanged.path("id").asText() + "/apply",
                fixture.identityAdmin(), null));
        assertThat(unchangedReplay.path("status").asText()).isEqualTo("NO_CHANGES");

        Scope scope = new Scope(fixture.organization(), fixture.connection());
        groups.changeMembers(scope, fixture.group(), Set.of(), Set.of(fixture.bobMembership()));
        JsonNode removal = data(submit(mappingPath + "/preview", fixture.identityAdmin(), null));
        assertThat(removal.path("changes")).hasSize(1);
        assertThat(removal.path("changes").get(0).path("action").asText()).isEqualTo("REMOVE");
        data(submit(mappingPath + "/runs/" + removal.path("id").asText() + "/apply",
                fixture.identityAdmin(), null));

        assertThat(jdbc.queryForObject("""
                SELECT status FROM organization_namespace_entitlement_grant
                 WHERE organization_id = ? AND user_id = ?
                """, String.class, fixture.organization(), fixture.bob())).isEqualTo("REVOKED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM namespace_member WHERE namespace_id = ? AND user_id = ?
                """, Long.class, fixture.namespaceId(), fixture.alice())).isEqualTo(1);

        mvc.perform(get(fixture.base()).with(authentication(auth(fixture.auditor()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.manageable").value(false))
                .andExpect(jsonPath("$.data.mappings[0].id").value(mapping.path("id").asText()));

        JsonNode archived = data(mvc.perform(delete(mappingPath)
                .with(authentication(auth(fixture.owner()))).with(csrf())));
        assertThat(archived.path("status").asText()).isEqualTo("ARCHIVED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'ACTIVE'
                """, Long.class, mapping.path("id").asText())).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM namespace_member WHERE namespace_id = ? AND user_id = ?
                """, Long.class, fixture.namespaceId(), fixture.alice())).isEqualTo(1);
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_ARCHIVED")).isEqualTo(1);
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_REVOKED")).isEqualTo(2);

        JsonNode reactivated = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        assertThat(reactivated.path("id").asText()).isEqualTo(mapping.path("id").asText());
        assertThat(reactivated.path("status").asText()).isEqualTo("ACTIVE");
    }

    @Test
    void sourceGrantedMemberCanAuthorAndAdminCanManageManualMembers() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        applyNextPreview(mappingPath, fixture.owner());

        var draftBody = mapper.createObjectNode()
                .put("namespaceSlug", fixture.namespaceSlug())
                .put("name", "source-granted-draft")
                .put("requirement", "Prove the effective source grant can author")
                .toString();
        mvc.perform(post("/api/web/authoring/drafts")
                        .with(authentication(auth(fixture.bob()))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(draftBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.namespaceId").value(fixture.namespaceId()));

        mvc.perform(multipart("/api/v1/skills/" + fixture.namespaceSlug() + "/publish")
                        .file(archive("source-granted-publish", "1.0.0"))
                        .param("visibility", "PRIVATE")
                        .param("confirmWarnings", "true")
                        .with(authentication(auth(fixture.bob()))).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.namespace").value(fixture.namespaceSlug()))
                .andExpect(jsonPath("$.data.slug").value("source-granted-publish"));

        var update = put(mappingPath)
                .with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(fixture, fixture.namespaceId(), "ADMIN"));
        mvc.perform(update).andExpect(status().isOk());
        applyNextPreview(mappingPath, fixture.owner());

        var memberBody = mapper.createObjectNode()
                .put("userId", fixture.memberAdmin())
                .put("role", "MEMBER")
                .toString();
        mvc.perform(post("/api/web/namespaces/" + fixture.namespaceSlug() + "/members")
                        .with(authentication(auth(fixture.bob()))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(memberBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.userId").value(fixture.memberAdmin()));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM namespace_member
                 WHERE namespace_id = ? AND user_id = ? AND role = 'MEMBER'
                """, Long.class, fixture.namespaceId(), fixture.memberAdmin())).isEqualTo(1);
    }

    @Test
    void rejectsStalePreviewAndSuspendedSourceWithoutPartialWrites() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        JsonNode preview = data(submit(mappingPath + "/preview", fixture.owner(), null));
        String applyPath = mappingPath + "/runs/" + preview.path("id").asText() + "/apply";

        jdbc.update("UPDATE directory_group SET revision = revision + 1 WHERE id = ?", fixture.group());
        submit(applyPath, fixture.owner(), null).andExpect(status().isConflict());
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(1);

        jdbc.update("UPDATE directory_connection SET status = 'SUSPENDED' WHERE id = ?", fixture.connection());
        submit(mappingPath + "/preview", fixture.owner(), null).andExpect(status().isConflict());

        jdbc.update("UPDATE directory_connection SET status = 'ACTIVE' WHERE id = ?", fixture.connection());
        JsonNode suspended = data(submit(
                mappingPath + "/suspend", fixture.owner(), null));
        assertThat(suspended.path("status").asText()).isEqualTo("SUSPENDED");
        assertThat(suspended.path("latestRunStatus").isNull()).isTrue();
        submit(mappingPath + "/preview", fixture.owner(), null).andExpect(status().isConflict());
        submit(mappingPath + "/resume", fixture.owner(), null).andExpect(status().isOk());
        data(submit(mappingPath + "/preview", fixture.owner(), null));
    }

    @Test
    void applyRecordsConflictWhenSourceIsSuspendedAfterPreview() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        JsonNode preview = data(submit(mappingPath + "/preview", fixture.owner(), null));

        jdbc.update("UPDATE directory_connection SET status = 'SUSPENDED' WHERE id = ?",
                fixture.connection());
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunStatus").value("PREVIEWED"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].previewExpired").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].canManage").value(false));
        submit(mappingPath + "/runs/" + preview.path("id").asText() + "/apply",
                fixture.owner(), null).andExpect(status().isConflict());

        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_run
                 WHERE mapping_id = ? AND status = 'CONFLICT'
                """, Long.class, mapping.path("id").asText())).isEqualTo(1);
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(1);
    }

    @Test
    void deletedGroupProducesRemovePreviewAndRevokesItsSourceGrant() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        applyNextPreview(mappingPath, fixture.owner());

        groups.update(new Scope(fixture.organization(), fixture.connection()),
                fixture.group(), "Fixture", true);

        JsonNode removal = data(submit(mappingPath + "/preview", fixture.owner(), null));
        assertThat(removal.path("status").asText()).isEqualTo("PREVIEWED");
        assertThat(removal.path("changes")).hasSize(2);
        assertThat(removal.path("changes").get(0).path("action").asText()).isEqualTo("REMOVE");
        data(submit(mappingPath + "/runs/" + removal.path("id").asText() + "/apply",
                fixture.owner(), null));

        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'ACTIVE'
                """, Long.class, mapping.path("id").asText())).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'REVOKED'
                """, Long.class, mapping.path("id").asText())).isEqualTo(2);
    }

    @Test
    void mappingRoleChangeRevokesOldGrantsAndRequiresFreshPreview() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        applyNextPreview(mappingPath, fixture.owner());

        JsonNode unchanged = data(mvc.perform(put(mappingPath)
                .with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(fixture))));
        assertThat(unchanged.path("revision").asLong()).isZero();
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isEqualTo(2);
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_UPDATED")).isZero();

        JsonNode updated = data(mvc.perform(put(mappingPath)
                .with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(fixture, fixture.namespaceId(), "ADMIN"))));

        assertThat(updated.path("revision").asLong()).isEqualTo(1);
        assertThat(updated.path("latestRunStatus").asText()).isEqualTo("PENDING_APPLY");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'ACTIVE'
                """, Long.class, mapping.path("id").asText())).isZero();
        mvc.perform(get("/api/v1/me/namespaces").with(authentication(auth(fixture.bob()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

        JsonNode history = data(mvc.perform(get(mappingPath + "/runs")
                .with(authentication(auth(fixture.owner())))));
        assertThat(history.get(0).path("status").asText()).isEqualTo("APPLIED");
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunStatus").value("PENDING_APPLY"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunId").value(history.get(0).path("id").asText()))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].lastAppliedAt").exists())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantStatus").value("REVOKED"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].previewExpired").doesNotExist());
        assertThat(history.get(0).path("changes")).hasSize(2);
        assertThat(history.get(0).path("changes").get(0).path("action").asText())
                .isEqualTo("REMOVE");
        assertThat(history.get(0).path("changes").get(0).path("namespaceRole").asText())
                .isEqualTo("MEMBER");
        String updateAudit = jdbc.queryForObject("""
                SELECT detail_json::text FROM audit_log
                 WHERE organization_id = ? AND action = 'NAMESPACE_ENTITLEMENT_MAPPING_UPDATED'
                 ORDER BY created_at DESC LIMIT 1
                """, String.class, fixture.organization());
        JsonNode updateAuditDetail = mapper.readTree(updateAudit);
        assertThat(updateAuditDetail.path("previousNamespaceId").asLong())
                .isEqualTo(fixture.namespaceId());
        assertThat(updateAuditDetail.path("previousNamespaceRole").asText()).isEqualTo("MEMBER");
        assertThat(updateAuditDetail.path("namespaceId").asLong()).isEqualTo(fixture.namespaceId());
        assertThat(updateAuditDetail.path("namespaceRole").asText()).isEqualTo("ADMIN");
    }

    @Test
    void effectiveMemberSearchUnionsManualMembersAndActiveGrants() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(),
                createBody(fixture, fixture.namespaceId(), "ADMIN")));
        applyNextPreview(fixture.base() + "/" + mapping.path("id").asText(), fixture.owner());

        Page<EffectiveNamespaceMember> page = namespaceAccess.searchMembers(
                fixture.namespaceId(), fixture.owner(), null, PageRequest.of(0, 20));
        java.util.Map<String, NamespaceRole> roles = new java.util.HashMap<>();
        page.getContent().forEach(member -> roles.put(member.userId(), member.role()));

        // Grant-only member, manual member elevated by the grant, and a manual admin all resolve.
        assertThat(roles).containsEntry(fixture.bob(), NamespaceRole.ADMIN);
        assertThat(roles).containsEntry(fixture.alice(), NamespaceRole.ADMIN);
        assertThat(roles).containsEntry(fixture.identityAdmin(), NamespaceRole.ADMIN);
        // The excluded user is never a recipient.
        assertThat(roles).doesNotContainKey(fixture.owner());

        Page<EffectiveNamespaceMember> filtered = namespaceAccess.searchMembers(
                fixture.namespaceId(), fixture.owner(), " Bo ", PageRequest.of(0, 20));
        assertThat(filtered.getContent()).extracting(EffectiveNamespaceMember::userId)
                .containsExactly(fixture.bob());
    }

    @Test
    void movingMappingWithGrantHistoryArchivesOldAndRequiresFreshPreview() throws Exception {
        Fixture fixture = fixture();
        JsonNode original = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String originalPath = fixture.base() + "/" + original.path("id").asText();
        applyNextPreview(originalPath, fixture.owner());
        Long targetNamespaceId = secondNamespace(fixture.owner());

        JsonNode replacement = data(mvc.perform(put(originalPath)
                .with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(fixture, targetNamespaceId, "ADMIN"))));

        assertThat(replacement.path("id").asText()).isNotEqualTo(original.path("id").asText());
        assertThat(replacement.path("namespaceId").asLong()).isEqualTo(targetNamespaceId);
        assertThat(replacement.path("namespaceRole").asText()).isEqualTo("ADMIN");
        assertThat(replacement.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(replacement.path("latestRunStatus").isNull()).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT status FROM organization_namespace_entitlement_mapping WHERE id = ?
                """, String.class, original.path("id").asText())).isEqualTo("ARCHIVED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'ACTIVE'
                """, Long.class, original.path("id").asText())).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'REVOKED'
                """, Long.class, original.path("id").asText())).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'ACTIVE'
                """, Long.class, replacement.path("id").asText())).isZero();

        JsonNode oldHistory = data(mvc.perform(get(originalPath + "/runs")
                .with(authentication(auth(fixture.owner())))));
        assertThat(oldHistory.get(0).path("status").asText()).isEqualTo("APPLIED");
        assertThat(oldHistory.get(0).path("sourceRevision").asText()).isEqualTo("mapping:MOVED");
        assertThat(oldHistory.get(0).path("changes")).hasSize(2);
        assertThat(oldHistory.get(0).path("changes").get(0).path("action").asText())
                .isEqualTo("REMOVE");
        mvc.perform(get("/api/v1/me/namespaces").with(authentication(auth(fixture.bob()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

        String replacementPath = fixture.base() + "/" + replacement.path("id").asText();
        applyNextPreview(replacementPath, fixture.owner());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND namespace_id = ? AND status = 'ACTIVE'
                """, Long.class, replacement.path("id").asText(), targetNamespaceId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'ACTIVE'
                """, Long.class, original.path("id").asText())).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_MOVED"))
                .isEqualTo(1);
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_ARCHIVED"))
                .isEqualTo(1);

        JsonNode restored = data(mvc.perform(put(replacementPath)
                .with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(fixture))));
        assertThat(restored.path("id").asText()).isEqualTo(original.path("id").asText());
        assertThat(restored.path("namespaceId").asLong()).isEqualTo(fixture.namespaceId());
        assertThat(restored.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("""
                SELECT status FROM organization_namespace_entitlement_mapping WHERE id = ?
                """, String.class, replacement.path("id").asText())).isEqualTo("ARCHIVED");
        applyNextPreview(originalPath, fixture.owner());
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_REACTIVATED"))
                .isEqualTo(1);
    }

    @Test
    void replayRequiresCurrentMappingNamespaceConnectionAndAuthority() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        JsonNode applied = applyNextPreview(mappingPath, fixture.owner());
        String replayPath = mappingPath + "/runs/" + applied.path("id").asText() + "/apply";

        submit(mappingPath + "/suspend", fixture.owner(), null).andExpect(status().isOk());
        submit(replayPath, fixture.owner(), null).andExpect(status().isConflict());
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(1);
        submit(mappingPath + "/resume", fixture.owner(), null).andExpect(status().isOk());
        data(submit(replayPath, fixture.owner(), null));
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(1);

        jdbc.update("UPDATE directory_connection SET status = 'SUSPENDED' WHERE id = ?",
                fixture.connection());
        submit(replayPath, fixture.owner(), null).andExpect(status().isConflict());
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(2);
        jdbc.update("UPDATE directory_connection SET status = 'ACTIVE' WHERE id = ?",
                fixture.connection());

        jdbc.update("UPDATE namespace SET status = 'FROZEN' WHERE id = ?", fixture.namespaceId());
        JsonNode frozenIndex = data(mvc.perform(get(fixture.base())
                .with(authentication(auth(fixture.owner())))));
        assertThat(frozenIndex.path("mappings").get(0).path("latestRunStatus").isNull()).isTrue();
        submit(replayPath, fixture.owner(), null).andExpect(status().isBadRequest());
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(3);
        jdbc.update("UPDATE namespace SET status = ? WHERE id = ?",
                NamespaceStatus.ACTIVE.name(), fixture.namespaceId());

        jdbc.update("DELETE FROM namespace_member WHERE namespace_id = ? AND user_id = ?",
                fixture.namespaceId(), fixture.identityAdmin());
        submit(replayPath, fixture.identityAdmin(), null).andExpect(status().isForbidden());
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(4);
        transaction.executeWithoutResult(ignored -> entities.persist(new NamespaceMember(
                fixture.namespaceId(), fixture.identityAdmin(), NamespaceRole.ADMIN)));
        data(submit(replayPath, fixture.identityAdmin(), null));
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(4);
    }

    @Test
    void historyUsesDirectoryViewPermissionWithoutExposingMutationAuthority() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String historyPath = fixture.base() + "/" + mapping.path("id").asText() + "/runs";

        for (String viewer : List.of(fixture.memberAdmin(), fixture.auditor())) {
            mvc.perform(get(historyPath).with(authentication(auth(viewer))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data").isArray());
        }
        mvc.perform(get(historyPath).with(authentication(auth(fixture.bob()))))
                .andExpect(status().isForbidden());
    }

    @Test
    void candidateLimitIsExplicitWhenDirectoryGroupsAreTruncated() throws Exception {
        Fixture fixture = fixture();
        List<Object[]> rows = java.util.stream.IntStream.range(0, 205)
                .mapToObj(index -> new Object[]{
                        UUID.randomUUID().toString(),
                        fixture.organization(),
                        fixture.connection(),
                        null,
                        "Fixture extra " + index
                })
                .toList();
        jdbc.batchUpdate("""
                INSERT INTO directory_group
                    (id, organization_id, directory_connection_id, external_id, display_name,
                     revision, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 0, now(), now())
                """, rows);
        transaction.executeWithoutResult(ignored -> {
            DirectoryConnection second = DirectoryConnection.create(
                    fixture.organization(), fixture.owner(), "a".repeat(64), "fixture-prefix", Instant.now());
            second.activate(Instant.now());
            entities.persist(second);
            entities.flush();
            Scope secondScope = new Scope(fixture.organization(), second.getId());
            for (int index = 0; index < 205; index++) {
                groups.insert(
                        secondScope,
                        UUID.randomUUID().toString(),
                        "second-extra-" + index,
                        "Second extra " + index);
            }
        });

        JsonNode index = data(mvc.perform(get(fixture.base())
                .with(authentication(auth(fixture.owner())))));

        assertThat(index.path("candidateLimit").asInt()).isEqualTo(200);
        assertThat(index.path("groupCandidatesTruncated").asBoolean()).isTrue();
        int candidateCount = 0;
        for (JsonNode connection : index.path("connections")) {
            candidateCount += connection.path("groups").size();
        }
        assertThat(candidateCount).isEqualTo(200);
        assertThat(index.path("connections")).hasSize(2);
    }

    @Test
    void candidateNamespaceLimitIsResponseScopedAndExplicit() throws Exception {
        Fixture fixture = fixture();
        transaction.executeWithoutResult(ignored -> {
            for (int index = 0; index < 205; index++) {
                Namespace namespace = new Namespace(
                        "candidate-" + index + "-" + UUID.randomUUID(),
                        "Candidate " + index,
                        fixture.owner());
                entities.persist(namespace);
                entities.flush();
                entities.persist(new NamespaceMember(
                        namespace.getId(), fixture.owner(), NamespaceRole.OWNER));
            }
        });

        JsonNode index = data(mvc.perform(get(fixture.base())
                .with(authentication(auth(fixture.owner())))));

        assertThat(index.path("namespaces")).hasSize(200);
        assertThat(index.path("namespaceCandidatesTruncated").asBoolean()).isTrue();
    }

    @Test
    void requiresGroupCapabilityValidExternalIdAndExposesOwnerGrantability() throws Exception {
        Fixture fixture = fixture();
        org.mockito.Mockito.when(feishuDirectory.allows(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(false);
        submit(fixture.base(), fixture.owner(), createBody(fixture))
                .andExpect(status().isConflict());
        org.mockito.Mockito.when(feishuDirectory.allows(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);

        submit(fixture.base(), fixture.owner(), createBody(
                fixture.connection(), " ", fixture.namespaceId(), "MEMBER"))
                .andExpect(status().isBadRequest());

        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        data(submit(fixture.base() + "/" + mapping.path("id").asText() + "/preview",
                fixture.owner(), null));
        org.mockito.Mockito.when(feishuDirectory.allows(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(false);
        JsonNode unavailable = data(mvc.perform(get(fixture.base())
                .with(authentication(auth(fixture.owner())))));
        assertThat(unavailable.path("mappings").get(0).path("latestRunStatus").isNull()).isTrue();
        org.mockito.Mockito.when(feishuDirectory.allows(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);

        JsonNode adminIndex = data(mvc.perform(get(fixture.base())
                .with(authentication(auth(fixture.identityAdmin())))));
        assertThat(adminIndex.path("namespaces").get(0).path("canGrantOwner").asBoolean()).isFalse();

        jdbc.update("DELETE FROM organization_membership WHERE organization_id = ? AND user_id = ?",
                fixture.organization(), fixture.identityAdmin());
        JsonNode superAdminIndex = data(mvc.perform(get(fixture.base())
                .with(authentication(auth(fixture.identityAdmin(), Set.of("SUPER_ADMIN"))))));
        assertThat(superAdminIndex.path("manageable").asBoolean()).isTrue();
        assertThat(superAdminIndex.path("namespaces").get(0).path("canGrantOwner").asBoolean()).isTrue();
    }

    @Test
    void organizationMembershipAndAccountLifecycleImmediatelyAffectSourceAccess() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        applyNextPreview(fixture.base() + "/" + mapping.path("id").asText(), fixture.owner());

        jdbc.update("""
                UPDATE organization_membership SET status = 'SUSPENDED'
                 WHERE organization_id = ? AND user_id = ?
                """, fixture.organization(), fixture.bob());
        mvc.perform(get("/api/v1/me/namespaces").with(authentication(auth(fixture.bob()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

        jdbc.update("""
                UPDATE organization_membership SET status = 'ACTIVE'
                 WHERE organization_id = ? AND user_id = ?
                """, fixture.organization(), fixture.bob());
        jdbc.update("UPDATE user_account SET merged_to_user_id = ? WHERE id = ?",
                fixture.alice(), fixture.bob());
        mvc.perform(get("/api/v1/me/namespaces").with(authentication(auth(fixture.bob()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND user_id = ? AND status = 'ACTIVE'
                """, Long.class, mapping.path("id").asText(), fixture.bob())).isEqualTo(1);
    }

    @Test
    void conflictRunPreservesPreviewAndAuditsSpecialCharactersSafely() throws Exception {
        Fixture fixture = fixture();
        Scope scope = new Scope(fixture.organization(), fixture.connection());
        String externalId = "group-\"quoted\"\\line\n雪";
        DirectoryGroup special = groups.insert(
                scope, UUID.randomUUID().toString(), externalId, "Special Group");
        groups.changeMembers(scope, special.id(), Set.of(fixture.bobMembership()), Set.of());

        JsonNode mapping = data(submit(fixture.base(), fixture.owner(),
                createBody(fixture.connection(), externalId, fixture.namespaceId(), "MEMBER")));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        JsonNode preview = data(submit(mappingPath + "/preview", fixture.owner(), null));
        String previewChanges = jdbc.queryForObject("""
                SELECT changes::text FROM organization_namespace_entitlement_run WHERE id = ?
                """, String.class, preview.path("id").asText());

        jdbc.update("UPDATE directory_group SET revision = revision + 1 WHERE id = ?", special.id());
        submit(mappingPath + "/runs/" + preview.path("id").asText() + "/apply",
                fixture.owner(), null).andExpect(status().isConflict());

        String conflictChanges = jdbc.queryForObject("""
                SELECT changes::text FROM organization_namespace_entitlement_run
                 WHERE mapping_id = ? AND status = 'CONFLICT'
                 ORDER BY created_at DESC LIMIT 1
                """, String.class, mapping.path("id").asText());
        assertThat(conflictChanges).isEqualTo(previewChanges);
        String mappingAudit = jdbc.queryForObject("""
                SELECT detail_json::text FROM audit_log
                 WHERE organization_id = ? AND action = 'NAMESPACE_ENTITLEMENT_MAPPING_CREATED'
                 ORDER BY created_at DESC LIMIT 1
                """, String.class, fixture.organization());
        assertThat(mappingAudit).contains("雪");
        String conflictAudit = jdbc.queryForObject("""
                SELECT detail_json::text FROM audit_log
                 WHERE organization_id = ? AND action = 'NAMESPACE_ENTITLEMENT_CONFLICT'
                 ORDER BY created_at DESC LIMIT 1
                """, String.class, fixture.organization());
        assertThat(conflictAudit).contains("errorCode").contains("sourceRunId");
    }

    @Test
    void rejectsNamespaceTargetsWithoutNamespaceAuthority() throws Exception {
        Fixture fixture = fixture();
        Fixture other = fixture();
        submit(fixture.base(), fixture.auditor(), createBody(fixture))
                .andExpect(status().isForbidden());
        submit(fixture.base(), other.owner(), createBody(fixture))
                .andExpect(status().isForbidden());
        submit(fixture.base(), fixture.owner(), createBody(
                other.connection(), "fixture-group", fixture.namespaceId(), "MEMBER"))
                .andExpect(status().isNotFound());
        submit(fixture.base(), fixture.owner(),
                createBody(fixture, fixture.globalNamespaceId(), "MEMBER"))
                .andExpect(status().isBadRequest());

        JsonNode ownerMapping = data(submit(
                fixture.base(), fixture.owner(), createBody(fixture, fixture.namespaceId(), "OWNER")));
        submit(fixture.base() + "/" + ownerMapping.path("id").asText() + "/suspend",
                fixture.identityAdmin(), null)
                .andExpect(status().isForbidden());

        jdbc.update("DELETE FROM namespace_member WHERE namespace_id = ? AND user_id = ?",
                fixture.namespaceId(), fixture.identityAdmin());
        mvc.perform(get(fixture.base()).with(authentication(auth(fixture.identityAdmin()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mappings[0].manageable").value(false));
        var update = put(fixture.base() + "/" + ownerMapping.path("id").asText())
                .with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(fixture, fixture.namespaceId(), "MEMBER"));
        mvc.perform(update).andExpect(status().isOk());

        var deniedUpdate = put(fixture.base() + "/" + ownerMapping.path("id").asText())
                .with(authentication(auth(fixture.identityAdmin()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(fixture, fixture.namespaceId(), "MEMBER"));
        mvc.perform(deniedUpdate).andExpect(status().isForbidden());
    }

    @Test
    void organizationRoleRevocationWhileWaitingForAuthorityLockIsRejected() throws Exception {
        Fixture fixture = fixture();
        try (ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
             HeldRowLock lock = holdRowLock(
                     "SELECT id FROM user_account WHERE id = ? FOR UPDATE", fixture.identityAdmin())) {
            Future<ResultActions> request = requests.submit(
                    () -> submit(fixture.base(), fixture.identityAdmin(), createBody(fixture)));
            awaitDatabaseLockWaiter();

            jdbc.update("""
                    UPDATE organization_role_binding
                       SET status = 'REVOKED', revoked_by = ?, revoked_at = now(), updated_at = now()
                     WHERE organization_id = ? AND user_id = ? AND status = 'ACTIVE'
                    """, fixture.owner(), fixture.organization(), fixture.identityAdmin());
            lock.release();

            request.get(20, TimeUnit.SECONDS).andExpect(status().isForbidden());
        }

        assertThat(count("organization_namespace_entitlement_mapping", fixture.organization())).isZero();
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_CREATED")).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isZero();
    }

    @Test
    void namespaceAdminDowngradeWhileWaitingForNamespaceLockIsRejected() throws Exception {
        Fixture fixture = fixture();
        try (ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
             HeldRowLock lock = holdRowLock(
                     "SELECT id FROM namespace WHERE id = ? FOR UPDATE", fixture.namespaceId())) {
            Future<ResultActions> request = requests.submit(
                    () -> submit(fixture.base(), fixture.identityAdmin(),
                            createBody(fixture, fixture.namespaceId(), "ADMIN")));
            awaitDatabaseLockWaiter();

            jdbc.update("""
                    UPDATE namespace_member SET role = 'MEMBER', updated_at = now()
                     WHERE namespace_id = ? AND user_id = ?
                    """, fixture.namespaceId(), fixture.identityAdmin());
            lock.release();

            request.get(20, TimeUnit.SECONDS).andExpect(status().isForbidden());
        }

        assertThat(count("organization_namespace_entitlement_mapping", fixture.organization())).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_CREATED")).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isZero();
    }

    @Test
    void sourceGrantRevocationWhileWaitingForNamespaceLockIsRejected() throws Exception {
        Fixture fixture = fixture();
        String membershipId = jdbc.queryForObject("""
                SELECT id FROM organization_membership
                 WHERE organization_id = ? AND user_id = ? AND status = 'ACTIVE'
                """, String.class, fixture.organization(), fixture.identityAdmin());
        groups.changeMembers(
                new Scope(fixture.organization(), fixture.connection()),
                fixture.group(), Set.of(membershipId), Set.of());

        JsonNode mapping = data(submit(
                fixture.base(), fixture.owner(),
                createBody(fixture, fixture.namespaceId(), "ADMIN")));
        String mappingId = mapping.path("id").asText();
        String mappingPath = fixture.base() + "/" + mappingId;
        applyNextPreview(mappingPath, fixture.owner());
        jdbc.update("DELETE FROM namespace_member WHERE namespace_id = ? AND user_id = ?",
                fixture.namespaceId(), fixture.identityAdmin());
        assertThat(jdbc.queryForObject("""
                SELECT namespace_role FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND user_id = ? AND status = 'ACTIVE'
                """, String.class, mappingId, fixture.identityAdmin())).isEqualTo("ADMIN");

        try (ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor();
             HeldRowLock lock = holdRowLock(
                     "SELECT id FROM namespace WHERE id = ? FOR UPDATE", fixture.namespaceId())) {
            Future<ResultActions> request = requests.submit(
                    () -> submit(mappingPath + "/suspend", fixture.identityAdmin(), null));
            awaitDatabaseLockWaiter();

            jdbc.update("""
                    UPDATE organization_namespace_entitlement_grant
                       SET status = 'REVOKED', revision = revision + 1, updated_at = now()
                     WHERE mapping_id = ? AND user_id = ? AND status = 'ACTIVE'
                    """, mappingId, fixture.identityAdmin());
            lock.release();

            request.get(20, TimeUnit.SECONDS).andExpect(status().isForbidden());
        }

        assertThat(jdbc.queryForObject("""
                SELECT status FROM organization_namespace_entitlement_mapping WHERE id = ?
                """, String.class, mappingId)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = ? AND status = 'ACTIVE'
                """, Long.class, mappingId)).isEqualTo(2);
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_MAPPING_SUSPENDED")).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isZero();
    }

    @Test
    void expiredPreviewIsReportedAsPendingApplyAndCannotBeApplied() throws Exception {
        Fixture fixture = fixture();
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingId = mapping.path("id").asText();
        String mappingPath = fixture.base() + "/" + mappingId;
        JsonNode preview = data(submit(mappingPath + "/preview", fixture.owner(), null));
        jdbc.update("""
                UPDATE organization_namespace_entitlement_run
                   SET expires_at = now() - interval '1 second'
                 WHERE id = ?
                """, preview.path("id").asText());

        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunStatus").value("PENDING_APPLY"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunId").value(preview.path("id").asText()))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].previewExpired").value(true))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantStatus").doesNotExist());

        JsonNode index = data(mvc.perform(get(fixture.base())
                .with(authentication(auth(fixture.owner())))));
        assertThat(index.path("mappings").get(0).path("latestRunStatus").asText())
                .isEqualTo("PENDING_APPLY");

        submit(mappingPath + "/runs/" + preview.path("id").asText() + "/apply",
                fixture.owner(), null).andExpect(status().isConflict());
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isZero();
        assertThat(audit(fixture.organization(), "NAMESPACE_ENTITLEMENT_CONFLICT")).isEqualTo(1);
    }

    @Test
    void employeeAccessShowsFreshPreviewToReviewerAndOnlyHistoryForSuspendedMapping() throws Exception {
        Fixture fixture = fixture();
        transaction.executeWithoutResult(ignored -> entities.persist(
                new NamespaceMember(fixture.namespaceId(), fixture.auditor(), NamespaceRole.MEMBER)));
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture)));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        data(submit(mappingPath + "/preview", fixture.owner(), null));

        employeeAccess(fixture, fixture.auditor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunStatus").value("PREVIEWED"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").value("ADD"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].previewExpired").value(false))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].canManage").value(false));

        submit(mappingPath + "/suspend", fixture.owner(), null).andExpect(status().isOk());
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].mappingStatus").value("SUSPENDED"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunStatus").value("PREVIEWED"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].previewExpired").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].canManage").value(false));
    }

    @Test
    void employeeAccessShowsStoredAndEffectiveGrantsWithCurrentGroupsAndFreshPreview() throws Exception {
        Fixture fixture = fixture();
        transaction.executeWithoutResult(ignored -> entities.persist(
                new NamespaceMember(fixture.namespaceId(), fixture.bob(), NamespaceRole.MEMBER)));
        Scope scope = new Scope(fixture.organization(), fixture.connection());
        DirectoryGroup secondary = groups.insert(scope, UUID.randomUUID().toString(), "secondary", "Secondary");
        groups.changeMembers(scope, secondary.id(), Set.of(fixture.bobMembership()), Set.of());
        data(submit(fixture.base(), fixture.owner(), createBody(fixture.connection(), "secondary",
                fixture.namespaceId(), "MEMBER")));
        JsonNode mapping = data(submit(fixture.base(), fixture.owner(),
                createBody(fixture, fixture.namespaceId(), "ADMIN")));
        String mappingPath = fixture.base() + "/" + mapping.path("id").asText();
        data(submit(mappingPath + "/preview", fixture.owner(), null));
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groups.length()").value(2))
                .andExpect(jsonPath("$.data.namespaces[0].directory.length()").value(2))
                .andExpect(jsonPath("$.data.namespaces[0].manualRole").value("MEMBER"))
                .andExpect(jsonPath("$.data.namespaces[0].effectiveRole").value("MEMBER"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").value("ADD"));

        applyNextPreview(mappingPath, fixture.owner());
        transaction.executeWithoutResult(ignored -> entities.find(OrganizationMembership.class,
                fixture.bobMembership()).suspend(Instant.now()));
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.namespaces[0].effectiveRole").value("MEMBER"));
        transaction.executeWithoutResult(ignored -> entities.find(OrganizationMembership.class,
                fixture.bobMembership()).activate(fixture.bob(), Instant.now()));

        groups.changeMembers(scope, fixture.group(), Set.of(), Set.of(fixture.bobMembership()));
        data(submit(mappingPath + "/preview", fixture.owner(), null));
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groups.length()").value(1))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].currentGroupMember").value(false))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantedRole").value("ADMIN"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").value("REMOVE"))
                .andExpect(jsonPath("$.data.namespaces[0].effectiveRole").value("ADMIN"));

        groups.changeMembers(scope, fixture.group(), Set.of(fixture.bobMembership()), Set.of());
        // The removal is stale even when the stored group revision did not advance.
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunStatus").value("PENDING_APPLY"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].previewExpired").value(true))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").doesNotExist());

        groups.changeMembers(scope, fixture.group(), Set.of(), Set.of(fixture.bobMembership()));
        applyNextPreview(mappingPath, fixture.owner());
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantStatus").value("REVOKED"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].latestRunStatus").value("APPLIED"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].lastAppliedAt").exists())
                .andExpect(jsonPath("$.data.namespaces[0].manualRole").value("MEMBER"))
                .andExpect(jsonPath("$.data.namespaces[0].effectiveRole").value("MEMBER"));
    }

    @Test
    void employeeAccessOmitsPrivateAndUnrelatedTargetsAndCanRetryFailedEvidence() throws Exception {
        Fixture fixture = fixture();
        Fixture foreign = fixture();
        Long mappedTarget = secondNamespace(fixture.owner());
        Long unrelatedTarget = secondNamespace(fixture.owner());
        transaction.executeWithoutResult(ignored -> {
            entities.persist(new NamespaceMember(mappedTarget, fixture.bob(), NamespaceRole.MEMBER));
            entities.persist(new NamespaceMember(unrelatedTarget, fixture.bob(), NamespaceRole.ADMIN));
            entities.persist(new NamespaceMember(unrelatedTarget, foreign.owner(), NamespaceRole.ADMIN));
        });
        Scope scope = new Scope(fixture.organization(), fixture.connection());
        groups.insert(scope, UUID.randomUUID().toString(), "manual-anchor", "Manual anchor");
        data(submit(fixture.base(), fixture.owner(), createBody(fixture.connection(), "manual-anchor",
                mappedTarget, "MEMBER")));
        data(submit(foreign.base(), foreign.owner(), createBody(foreign, unrelatedTarget, "MEMBER")));

        employeeAccess(fixture, fixture.auditor())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groups.length()").value(1))
                .andExpect(jsonPath("$.data.namespaces").isEmpty());
        employeeAccess(fixture, foreign.owner()).andExpect(status().isForbidden());
        mvc.perform(get(fixture.employeeAccessPath(foreign.bobMembership()))
                .with(authentication(auth(fixture.owner())))).andExpect(status().isNotFound());

        doAnswer(invocation -> jdbc.queryForObject("SELECT CAST('invalid namespace evidence' AS bigint)", Long.class))
                .doCallRealMethod().when(employeeAccessQueries)
                .namespaces(eq(fixture.organization()), any(Member.class), anySet(), eq(false));
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groups.length()").value(1))
                .andExpect(jsonPath("$.data.groupsUnavailable").value(false))
                .andExpect(jsonPath("$.data.namespacesUnavailable").value(true));
        employeeAccess(fixture, fixture.owner())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespacesUnavailable").value(false))
                .andExpect(jsonPath("$.data.namespaces.length()").value(1))
                .andExpect(jsonPath("$.data.namespaces[0].directory").isEmpty())
                .andExpect(jsonPath("$.data.namespaces[0].manualRole").value("MEMBER"));
    }

    @Test
    void mixedPreviewKeepsAccountAndMembershipTargetsDistinctAndChecksTheirFreshness() throws Exception {
        Fixture fixture = fixture(true);
        String member = provisionGroupMember(fixture, "Casey");
        String mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture))).path("id").asText();
        String path = fixture.base() + "/" + mapping;
        JsonNode preview = data(submit(path + "/preview", fixture.owner(), null));
        JsonNode changes = preview.path("changes");
        assertThat(changes).hasSize(3);
        assertThat(changes.get(0).has("membershipId")).isFalse();
        assertThat(changes.get(0).path("userId").asText()).isEqualTo(fixture.alice());
        assertThat(changes.get(2).path("membershipId").asText()).isEqualTo(member);
        assertThat(changes.get(2).path("userId").isNull()).isTrue();
        assertThat(changes.get(2).path("displayName").asText()).isEqualTo("Casey");
        mvc.perform(get(fixture.employeeAccessPath(member)).with(authentication(auth(fixture.owner()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").value("ADD"))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].firstLoginApprovalPending").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].effectiveRole").doesNotExist());

        transaction.executeWithoutResult(ignored -> {
            var membership = entities.find(OrganizationMembership.class, member);
            membership.applyDirectoryActive(false, Instant.now());
            membership.applyDirectoryActive(true, Instant.now());
        });
        submit(path + "/runs/" + preview.path("id").asText() + "/apply", fixture.owner(), null)
                .andExpect(status().isConflict());
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isZero();
        assertThat(count("organization_namespace_entitlement_approval", fixture.organization())).isZero();

        JsonNode applied = applyNextPreview(path, fixture.owner());
        assertThat(applied.path("changes")).isEqualTo(changes);
        assertThat(count("organization_namespace_entitlement_grant", fixture.organization())).isEqualTo(2);
        assertThat(count("organization_namespace_entitlement_approval", fixture.organization())).isOne();
        assertThat(data(submit(path + "/preview", fixture.owner(), null)).path("status").asText()).isEqualTo("NO_CHANGES");
        String other = provisionGroupMember(fixture, "Another employee");
        JsonNode next = data(submit(path + "/preview", fixture.owner(), null));
        assertThat(next.path("changes")).hasSize(1);
        assertThat(next.path("changes").get(0).path("membershipId").asText()).isEqualTo(other);
        mvc.perform(get(fixture.employeeAccessPath(member)).with(authentication(auth(fixture.owner()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].firstLoginApprovalPending").value(true))
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantStatus").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].grantedRole").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].effectiveRole").doesNotExist())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].pendingAction").doesNotExist());
    }

    @Test
    void policyChangesCancelApprovalsAndReplayCannotRestoreThem() throws Exception {
        Fixture fixture = fixture(true);
        String member = provisionGroupMember(fixture, "Casey");
        String mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture))).path("id").asText();
        String path = fixture.base() + "/" + mapping;
        JsonNode applied = applyNextPreview(path, fixture.owner());
        data(submit(path + "/suspend", fixture.owner(), null));
        data(submit(path + "/resume", fixture.owner(), null));
        data(submit(path + "/runs/" + applied.path("id").asText() + "/apply", fixture.owner(), null));
        assertThat(count("organization_namespace_entitlement_approval", fixture.organization())).isZero();
        mvc.perform(get(fixture.employeeAccessPath(member)).with(authentication(auth(fixture.owner()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.namespaces[0].directory[0].firstLoginApprovalPending").doesNotExist());
        JsonNode fresh = applyNextPreview(path, fixture.owner());
        assertThat(fresh.path("changes")).hasSize(1);
        assertThat(fresh.path("changes").get(0).path("membershipId").asText()).isEqualTo(member);

        data(mvc.perform(put(path).with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(createBody(fixture, fixture.namespaceId(), "ADMIN"))));
        assertThat(count("organization_namespace_entitlement_approval", fixture.organization())).isZero();
        applyNextPreview(path, fixture.owner());
        Long otherNamespace = secondNamespace(fixture.owner());
        JsonNode moved = data(mvc.perform(put(path).with(authentication(auth(fixture.owner()))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(createBody(fixture, otherNamespace, "MEMBER"))));
        assertThat(count("organization_namespace_entitlement_approval", fixture.organization())).isZero();
        String movedPath = fixture.base() + "/" + moved.path("id").asText();
        applyNextPreview(movedPath, fixture.owner());
        data(mvc.perform(delete(movedPath).with(authentication(auth(fixture.owner()))).with(csrf())));
        assertThat(count("organization_namespace_entitlement_approval", fixture.organization())).isZero();
        JsonNode history = data(mvc.perform(get(movedPath + "/runs").with(authentication(auth(fixture.owner())))));
        JsonNode removal = history.get(0).path("changes").get(2);
        assertThat(removal.path("membershipId").asText()).isEqualTo(member);
        assertThat(removal.path("action").asText()).isEqualTo("REMOVE");
    }

    @Test
    void bindingRechecksEachTeamAndPreservesApprovalAcrossUnrelatedGroupChanges() throws Exception {
        Fixture fixture = fixture(true);
        String member = provisionGroupMember(fixture, "Casey");
        Long archived = secondNamespace(fixture.owner());
        for (Long target : List.of(fixture.namespaceId(), archived)) {
            JsonNode mapping = data(submit(fixture.base(), fixture.owner(), createBody(fixture, target, "MEMBER")));
            applyNextPreview(fixture.base() + "/" + mapping.path("id").asText(), fixture.owner());
        }
        groups.changeMembers(new Scope(fixture.organization(), fixture.connection()), fixture.group(),
                Set.of(), Set.of(fixture.bobMembership()));
        groups.update(new Scope(fixture.organization(), fixture.connection()), fixture.group(), "Renamed", false);
        jdbc.update("UPDATE namespace SET status = 'ARCHIVED' WHERE id = ?", archived);
        String account = UUID.randomUUID().toString();
        transaction.executeWithoutResult(ignored -> {
            entities.persist(new UserAccount(account, "Casey", null, ""));
            events.publishEvent(new DirectoryMembershipBindingEvent(fixture.organization(), member, account));
            entities.find(OrganizationMembership.class, member).activate(account, Instant.now());
        });
        assertThat(jdbc.queryForList("""
                SELECT namespace_id FROM organization_namespace_entitlement_grant WHERE user_id = ? AND status = 'ACTIVE'
                """, Long.class, account)).containsExactly(fixture.namespaceId());
        JsonNode evidence = data(mvc.perform(get(fixture.employeeAccessPath(member)).with(authentication(auth(fixture.owner())))));
        assertThat(evidence.path("namespaces")).anySatisfy(namespace -> {
            assertThat(namespace.path("namespaceSlug").asText()).isEqualTo(fixture.namespaceSlug());
            assertThat(namespace.at("/directory/0/grantStatus").asText()).isEqualTo("ACTIVE");
            assertThat(namespace.at("/directory/0").hasNonNull("firstLoginApprovalPending")).isFalse();
            assertThat(namespace.path("effectiveRole").asText()).isEqualTo("MEMBER");
        });
    }

    private String provisionGroupMember(Fixture fixture, String name) {
        return transaction.execute(ignored -> {
            var member = OrganizationMembership.directoryProvisioned(fixture.organization(),
                    fixture.connection() + ":" + UUID.randomUUID(), name, name, null, null, null, Instant.now());
            entities.persist(member);
            entities.flush();
            groups.changeMembers(new Scope(fixture.organization(), fixture.connection()), fixture.group(),
                    Set.of(member.getId()), Set.of());
            return member.getId();
        });
    }

    private ResultActions employeeAccess(Fixture fixture, String actor) throws Exception {
        return mvc.perform(get(fixture.employeeAccessPath(fixture.bobMembership()))
                .with(authentication(auth(actor))));
    }

    private Fixture fixture() {
        return fixture(false);
    }

    private Fixture fixture(boolean scim) {
        return transaction.execute(ignored -> {
            String suffix = UUID.randomUUID().toString();
            String owner = "owner-" + suffix;
            String identityAdmin = "identity-" + suffix;
            String memberAdmin = "member-" + suffix;
            String auditor = "auditor-" + suffix;
            String alice = "alice-" + suffix;
            String bob = "bob-" + suffix;
            for (String user : List.of(owner, identityAdmin, memberAdmin, auditor, alice, bob)) {
                entities.persist(new UserAccount(user, user, user + "@example.test", ""));
            }
            entities.flush();
            Instant now = Instant.now();
            Organization organization = Organization.create("entitlement-" + suffix, "Entitlement", owner, now);
            entities.persist(organization);
            entities.flush();
            for (String user : List.of(owner, identityAdmin, memberAdmin, auditor)) {
                var membership = OrganizationMembership.provisioned(
                        organization.getId(), MembershipSourceType.MANUAL, "manual-" + user, user,
                        user + "@example.test", now);
                membership.activate(user, now);
                entities.persist(membership);
            }
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), owner, OrganizationRole.ORG_OWNER, owner, now));
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), identityAdmin, OrganizationRole.IDENTITY_ADMIN, owner, now));
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), memberAdmin, OrganizationRole.MEMBER_ADMIN, owner, now));
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), auditor, OrganizationRole.ORG_AUDITOR, owner, now));
            Namespace namespace = new Namespace("team-" + suffix, "Team " + suffix, owner);
            entities.persist(namespace);
            entities.flush();
            Long globalId = jdbc.queryForObject("SELECT id FROM namespace WHERE slug = 'global'", Long.class);
            entities.persist(new NamespaceMember(namespace.getId(), owner, NamespaceRole.OWNER));
            entities.persist(new NamespaceMember(namespace.getId(), identityAdmin, NamespaceRole.ADMIN));
            entities.persist(new NamespaceMember(namespace.getId(), alice, NamespaceRole.MEMBER));
            DirectoryConnection connection = scim
                    ? DirectoryConnection.create(organization.getId(), owner, "0".repeat(64), "test", now)
                    : DirectoryConnection.createFeishu(organization.getId(), owner, now);
            connection.activate(now);
            entities.persist(connection);
            entities.flush();
            OrganizationMembership aliceDirectory = OrganizationMembership.directoryProvisioned(
                    organization.getId(), connection.getId() + ":alice", "alice", "Alice", null, null, null, now);
            aliceDirectory.activate(alice, now);
            OrganizationMembership bobDirectory = OrganizationMembership.directoryProvisioned(
                    organization.getId(), connection.getId() + ":bob", "bob", "Bob", null, null, null, now);
            bobDirectory.activate(bob, now);
            entities.persist(aliceDirectory);
            entities.persist(bobDirectory);
            entities.flush();
            Scope scope = new Scope(organization.getId(), connection.getId());
            if (!scim) {
                reconciliationSources.insert(scope, "cli_fixture", "fixture-group", "feishu", "fixture-scope", 2);
            }
            DirectoryGroup group = groups.insert(scope, UUID.randomUUID().toString(), "fixture-group", "Fixture");
            groups.changeMembers(scope, group.id(), Set.of(aliceDirectory.getId(), bobDirectory.getId()), Set.of());
            return new Fixture(
                    organization.getId(), connection.getId(), group.id(), namespace.getId(),
                    globalId, namespace.getSlug(),
                    owner, identityAdmin, memberAdmin, auditor, alice, bob, bobDirectory.getId());
        });
    }

    private String createBody(Fixture fixture) {
        return createBody(fixture, fixture.namespaceId(), "MEMBER");
    }

    private String createBody(Fixture fixture, Long namespaceId, String role) {
        return createBody(fixture.connection(), "fixture-group", namespaceId, role);
    }

    private String createBody(String connectionId, String groupId, Long namespaceId, String role) {
        return mapper.createObjectNode()
                .put("connectionId", connectionId)
                .put("externalGroupId", groupId)
                .put("namespaceId", namespaceId)
                .put("namespaceRole", role)
                .toString();
    }

    private ResultActions submit(String path, String actor, String json) throws Exception {
        var request = post(path).with(authentication(auth(actor))).with(csrf());
        return mvc.perform(json == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private JsonNode applyNextPreview(String mappingPath, String actor) throws Exception {
        JsonNode preview = data(submit(mappingPath + "/preview", actor, null));
        return data(submit(mappingPath + "/runs/" + preview.path("id").asText() + "/apply", actor, null));
    }

    private Long secondNamespace(String owner) {
        return transaction.execute(ignored -> {
            Namespace namespace = new Namespace(
                    "target-" + UUID.randomUUID(), "Target", owner);
            entities.persist(namespace);
            entities.flush();
            entities.persist(new NamespaceMember(
                    namespace.getId(), owner, NamespaceRole.OWNER));
            return namespace.getId();
        });
    }

    private HeldRowLock holdRowLock(String sql, Object... args) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        Future<?> holder = executor.submit(() -> transaction.executeWithoutResult(ignored -> {
            jdbc.queryForObject(sql, Object.class, args);
            locked.countDown();
            try {
                if (!release.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to release database row lock");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        return new HeldRowLock(release, holder, executor);
    }

    private void awaitDatabaseLockWaiter() throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            Long waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                     WHERE datname = current_database()
                       AND pid <> pg_backend_pid()
                       AND wait_event_type = 'Lock'
                    """, Long.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for a database lock");
    }

    private record HeldRowLock(
            CountDownLatch releaseLatch,
            Future<?> holder,
            ExecutorService executor
    ) implements AutoCloseable {
        private void release() {
            releaseLatch.countDown();
        }

        @Override
        public void close() {
            releaseLatch.countDown();
            try {
                holder.get(20, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError("Failed to release database row lock", failure);
            } finally {
                executor.close();
            }
        }
    }

    private MockMultipartFile archive(String name, String version) throws Exception {
        String skillMd = """
                ---
                name: %s
                description: Source-granted publisher authorization test
                version: %s
                ---
                # Source-granted publisher
                """.formatted(name, version);
        try (var output = new ByteArrayOutputStream();
             var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("SKILL.md"));
            zip.write(skillMd.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.finish();
            return new MockMultipartFile(
                    "file", "source-granted.zip", "application/zip", output.toByteArray());
        }
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).path("data");
    }

    private UsernamePasswordAuthenticationToken auth(String actor) {
        return auth(actor, Set.of());
    }

    private UsernamePasswordAuthenticationToken auth(String actor, Set<String> platformRoles) {
        return new UsernamePasswordAuthenticationToken(
                new PlatformPrincipal(actor, actor, null, "", "local", platformRoles), null, List.of());
    }

    private long count(String table, String organization) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE organization_id = ?",
                Long.class, organization);
    }

    private long audit(String organization, String action) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM audit_log WHERE organization_id = ? AND action = ?
                """, Long.class, organization, action);
    }

    private record Fixture(
            String organization,
            String connection,
            String group,
            Long namespaceId,
            Long globalNamespaceId,
            String namespaceSlug,
            String owner,
            String identityAdmin,
            String memberAdmin,
            String auditor,
            String alice,
            String bob,
            String bobMembership
    ) {
        String base() {
            return "/api/v1/organizations/" + organization + "/namespace-entitlements";
        }

        String employeeAccessPath(String membershipId) {
            return "/api/v1/organizations/" + organization + "/directory-employees/" + membershipId + "/access";
        }
    }
}
