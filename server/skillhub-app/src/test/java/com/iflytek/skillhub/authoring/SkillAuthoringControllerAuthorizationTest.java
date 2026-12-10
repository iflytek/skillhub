package com.iflytek.skillhub.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.support.PostgresTestImage;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.authoring.SkillDraft;
import com.iflytek.skillhub.domain.authoring.service.SkillDraftService;
import com.iflytek.skillhub.domain.authoring.service.ValidationRunService;
import com.iflytek.skillhub.domain.authoring.validation.FindingDraft;
import com.iflytek.skillhub.domain.authoring.validation.ValidationFinding;
import com.iflytek.skillhub.domain.authoring.validation.ValidationLayer;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRun;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import java.util.List;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.http.MediaType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-level authorization for the draft-authoring endpoints: only the draft
 * owner (or a SUPER_ADMIN) may list a draft's files and validation runs.
 * Every case runs against both route prefixes (/api/v1/authoring and
 * /api/web/authoring), covering owner success, admin success and the
 * authenticated non-owner rejection.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestRedisConfig.class, SkillAuthoringControllerAuthorizationTest.InMemoryStorageConfig.class})
@Testcontainers
class SkillAuthoringControllerAuthorizationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    private static final String OWNER = "auth-owner";
    private static final String OTHER_USER = "auth-other";
    private static final String ADMIN = "auth-admin";
    private static final String NS_SLUG = "authoring-auth-ns";

    @Autowired private MockMvc mockMvc;
    @Autowired private SkillDraftService draftService;
    @Autowired private ValidationRunService runService;
    @Autowired private NamespaceRepository namespaceRepository;
    @Autowired private NamespaceMemberRepository namespaceMemberRepository;
    @Autowired private UserAccountRepository userAccountRepository;

    @TestConfiguration
    static class InMemoryStorageConfig {

        @Bean
        @Primary
        com.iflytek.skillhub.storage.ObjectStorageService inMemoryObjectStorage() {
            return new AuthoringDraftFlowIntegrationTest.InMemoryObjectStorage();
        }
    }

    @BeforeEach
    void setUpUsersAndNamespace() {
        ensureUser(OWNER);
        ensureUser(OTHER_USER);
        ensureUser(ADMIN);
        if (namespaceRepository.findBySlug(NS_SLUG).isEmpty()) {
            Namespace namespace = new Namespace(NS_SLUG, "Auth Test", OWNER);
            namespace.setStatus(com.iflytek.skillhub.domain.namespace.NamespaceStatus.ACTIVE);
            Namespace saved = namespaceRepository.save(namespace);
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), OWNER, NamespaceRole.MEMBER));
        }
    }

    private void ensureUser(String userId) {
        if (userAccountRepository.findById(userId).isEmpty()) {
            userAccountRepository.save(new UserAccount(userId, userId, userId + "@example.com", null));
        }
    }

    private static RequestPostProcessor asUser(String userId, String... platformRoles) {
        PlatformPrincipal principal = new PlatformPrincipal(
                userId, userId, userId + "@example.com", null, "local", Set.of(platformRoles));
        List<SimpleGrantedAuthority> authorities = platformRoles.length == 0
                ? List.of()
                : List.of(new SimpleGrantedAuthority("ROLE_" + String.join("_", platformRoles)));
        return authentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
    }

    @Test
    void fileListRequiresOwnershipOnBothPrefixes() throws Exception {
        Long draftId = draftService.createDraft(NS_SLUG, OWNER, "authz-files", null, null).getId();

        for (String prefix : new String[] {"/api/v1/authoring", "/api/web/authoring"}) {
            // the owner may list the files...
            mockMvc.perform(get(prefix + "/drafts/" + draftId + "/files")
                            .with(asUser(OWNER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
            // ...and so may a super admin...
            mockMvc.perform(get(prefix + "/drafts/" + draftId + "/files")
                            .with(asUser(ADMIN, "SUPER_ADMIN")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
            // ...but another authenticated user may not
            mockMvc.perform(get(prefix + "/drafts/" + draftId + "/files")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void runListRequiresOwnershipOnBothPrefixes() throws Exception {
        SkillDraft draft = draftService.createDraft(NS_SLUG, OWNER, "authz-runs", null, null);

        for (String prefix : new String[] {"/api/v1/authoring", "/api/web/authoring"}) {
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/runs")
                            .with(asUser(OWNER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/runs")
                            .with(asUser(ADMIN, "SUPER_ADMIN")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/runs")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void revisionEndpointsRequireOwnershipOnBothPrefixes() throws Exception {
        SkillDraft draft = draftService.createDraft(NS_SLUG, OWNER, "authz-revisions", null, null);

        for (String prefix : new String[] {"/api/v1/authoring", "/api/web/authoring"}) {
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/revisions")
                            .with(asUser(OWNER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/revisions")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/revisions/1/files")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/revisions/1/files/content")
                            .param("path", "SKILL.md")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(prefix + "/drafts/" + draft.getId() + "/revisions/diff")
                            .param("from", "1").param("to", "1")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post(prefix + "/drafts/" + draft.getId() + "/revisions/1/restore")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void fixAndSubmitEndpointsRequireOwnershipAndValidateVisibility() throws Exception {
        SkillDraft draft = draftService.createDraft(NS_SLUG, OWNER, "authz-fix-submit", null, null);
        ValidationRun run = runService.startRun(draft.getId(), OWNER, null);
        ValidationFinding finding = runService.recordFinding(run.getId(),
                FindingDraft.warning(ValidationLayer.STRUCTURE, "TEST_WARN", "SKILL.md", "warn"));

        for (String prefix : new String[] {"/api/v1/authoring", "/api/web/authoring"}) {
            mockMvc.perform(post(prefix + "/runs/" + run.getId() + "/findings/" + finding.getId() + "/apply")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post(prefix + "/runs/" + run.getId() + "/findings/" + finding.getId() + "/dismiss")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post(prefix + "/drafts/" + draft.getId() + "/submit")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"visibility\":\"PRIVATE\"}")
                            .with(asUser(OTHER_USER)).with(csrf()))
                    .andExpect(status().isForbidden());
        }

        // Invalid visibility returns 400 Bad Request rather than 500
        mockMvc.perform(post("/api/v1/authoring/drafts/" + draft.getId() + "/submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"visibility\":\"INVALID_VIS\"}")
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void openApiDescribesBinarySafeDraftContent() throws Exception {
        String schema = mockMvc.perform(get("/v3/api-docs").with(asUser(ADMIN, "SUPER_ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode root = new ObjectMapper().readTree(schema);
        JsonNode schemas = root.path("components").path("schemas");
        assertThat(schemas.path("DraftFileContentResponse").path("properties").has("encoding")).isTrue();
        assertThat(schemas.has("DraftRevisionResponse")).isTrue();
        assertThat(schemas.has("DraftRevisionFileResponse")).isTrue();
        assertThat(schemas.has("DraftRevisionDiffResponse")).isTrue();
        assertThat(schemas.has("RestoreDraftRevisionRequest")).isTrue();
        assertThat(schemas.has("RestoreDraftRevisionResponse")).isTrue();
        assertThat(schemas.has("RuntimeBindingRequest")).isTrue();
        assertThat(schemas.has("RuntimeBindingResponse")).isTrue();
        JsonNode paths = root.path("paths");
        for (String prefix : new String[] {"/api/v1/authoring", "/api/web/authoring"}) {
            assertThat(paths.path(prefix + "/drafts/{draftId}/revisions")
                    .path("get").path("operationId").asText())
                    .startsWith("listDraftRevisions");
            assertThat(paths.path(prefix + "/drafts/{draftId}/revisions/{revision}/files")
                    .path("get").path("operationId").asText())
                    .startsWith("listDraftRevisionFiles");
            assertThat(paths.path(prefix + "/drafts/{draftId}/revisions/{revision}/files/content")
                    .path("get").path("operationId").asText())
                    .startsWith("readDraftRevisionFile");
            assertThat(paths.path(prefix + "/drafts/{draftId}/revisions/diff")
                    .path("get").path("operationId").asText())
                    .startsWith("diffDraftRevisions");
            assertThat(paths.path(prefix + "/drafts/{draftId}/revisions/{revision}/restore")
                    .path("post").path("operationId").asText())
                    .startsWith("restoreDraftRevision");
            JsonNode runtimePath = paths.path(prefix + "/drafts/{draftId}/runtime");
            assertThat(runtimePath.path("get").path("operationId").asText())
                    .as("%s GET operationId", prefix)
                    .startsWith("getDraftRuntimeBinding");
            assertThat(runtimePath.path("put").path("operationId").asText())
                    .as("%s PUT operationId", prefix)
                    .startsWith("saveDraftRuntimeBinding");
        }
        assertThat(schemas.has("SubmitDraftRequest")).isTrue();
        assertThat(schemas.path("SubmitDraftRequest").path("properties").has("platformRoles")).isFalse();
        assertThat(schemas.has("SubmitDraftResponse")).isTrue();
        for (String prefix : new String[] {"/api/v1/authoring", "/api/web/authoring"}) {
            assertThat(paths.path(prefix + "/runs/{runId}/findings/{findingId}/apply")
                    .path("post").path("operationId").asText())
                    .startsWith("applyFindingFix");
            assertThat(paths.path(prefix + "/runs/{runId}/findings/{findingId}/dismiss")
                    .path("post").path("operationId").asText())
                    .startsWith("dismissFindingFix");
            assertThat(paths.path(prefix + "/drafts/{draftId}/submit")
                    .path("post").path("operationId").asText())
                    .startsWith("submitValidatedDraft");
        }
        Files.writeString(Path.of("target", "authoring-openapi.json"), schema);
    }
}
