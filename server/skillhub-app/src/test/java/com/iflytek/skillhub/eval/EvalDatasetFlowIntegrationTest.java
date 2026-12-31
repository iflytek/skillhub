package com.iflytek.skillhub.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.audit.AuditLogRepository;
import com.iflytek.skillhub.domain.eval.EvalDatasetRepository;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillFileRepository;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.service.eval.RecordedEvalModelClient;
import com.iflytek.skillhub.storage.ObjectMetadata;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "skillhub.discovery.enabled=true",
        "skillhub.eval.enabled=true",
        "skillhub.eval.llm.mode=recorded"
})
@Import({TestRedisConfig.class, EvalDatasetFlowIntegrationTest.EvalTestStorageConfig.class})
@Testcontainers
class EvalDatasetFlowIntegrationTest {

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

    private static final String OWNER = "eval-owner";
    private static final String NS_MEMBER = "eval-ns-member";
    private static final String NS_ADMIN = "eval-ns-admin";
    private static final String STRANGER = "eval-stranger";
    private static final String ADMIN = "eval-admin";
    private static final String NS_SLUG = "eval-flow-ns";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserAccountRepository userAccountRepository;
    @Autowired private NamespaceRepository namespaceRepository;
    @Autowired private NamespaceMemberRepository namespaceMemberRepository;
    @Autowired private SkillRepository skillRepository;
    @Autowired private SkillVersionRepository skillVersionRepository;
    @Autowired private SkillFileRepository skillFileRepository;
    @Autowired private EvalDatasetRepository evalDatasetRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ObjectStorageService objectStorageService;
    @Autowired private EvalModelClient evalModelClient;

    private Long publicSkillId;
    private Long privateSkillId;

    @TestConfiguration
    static class EvalTestStorageConfig {

        @Bean
        @Primary
        ObjectStorageService inMemoryObjectStorage() {
            return new InMemoryObjectStorage();
        }
    }

    static final class InMemoryObjectStorage implements ObjectStorageService {

        private final Map<String, byte[]> objects = new ConcurrentHashMap<>();

        @Override
        public void putObject(String key, InputStream data, long size, String contentType) {
            try {
                objects.put(key, data.readAllBytes());
            } catch (IOException exception) {
                throw new IllegalStateException(exception);
            }
        }

        @Override
        public InputStream getObject(String key) {
            byte[] data = objects.get(key);
            if (data == null) {
                throw new IllegalArgumentException("Missing object: " + key);
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public void deleteObject(String key) {
            objects.remove(key);
        }

        @Override
        public void deleteObjects(List<String> keys) {
            keys.forEach(objects::remove);
        }

        @Override
        public boolean exists(String key) {
            return objects.containsKey(key);
        }

        @Override
        public ObjectMetadata getMetadata(String key) {
            byte[] data = objects.get(key);
            return new ObjectMetadata(data == null ? 0L : data.length, "application/octet-stream", Instant.now());
        }

        @Override
        public String generatePresignedUrl(String key, Duration expiry, String downloadFilename) {
            return "http://localhost/storage/" + key;
        }
    }

    @BeforeEach
    void setUpFixtures() {
        ensureUser(OWNER);
        ensureUser(NS_MEMBER);
        ensureUser(NS_ADMIN);
        ensureUser(STRANGER);
        ensureUser(ADMIN);

        Namespace namespace = namespaceRepository.findBySlug(NS_SLUG).orElseGet(() -> {
            Namespace ns = new Namespace(NS_SLUG, "Eval Flow NS", OWNER);
            ns.setStatus(NamespaceStatus.ACTIVE);
            Namespace saved = namespaceRepository.save(ns);
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), OWNER, NamespaceRole.OWNER));
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), NS_MEMBER, NamespaceRole.MEMBER));
            namespaceMemberRepository.save(new NamespaceMember(saved.getId(), NS_ADMIN, NamespaceRole.ADMIN));
            return saved;
        });

        if (publicSkillId == null) {
            publicSkillId = seedPublishedSkill(namespace.getId(), "eval-public-skill", SkillVisibility.PUBLIC);
            privateSkillId = seedPublishedSkill(namespace.getId(), "eval-private-skill", SkillVisibility.PRIVATE);
        }
        if (evalModelClient instanceof RecordedEvalModelClient recorded) {
            recorded.clearFixtures();
        }
    }

    @Test
    void customAndAutoDatasetsValidateFreezeSnapshotAndHideInternalStorageKeys() throws Exception {
        String validCustomJson = """
                {
                  "schemaVersion": "v1",
                  "cases": [
                    {
                      "caseId": "custom-1",
                      "input": "Summarize release notes",
                      "rule": {
                        "type": "CONTAINS",
                        "expected": "v1.0.0",
                        "weight": 1.0
                      }
                    }
                  ]
                }
                """;

        String createCustomBody = objectMapper.writeValueAsString(Map.of(
                "skillId", publicSkillId,
                "name", "custom-smoke",
                "datasetJson", validCustomJson
        ));

        String customResp = mockMvc.perform(post("/api/v1/eval/datasets/custom")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createCustomBody)
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.source").value("USER_PROVIDED"))
                .andExpect(jsonPath("$.data.displayType").value("custom"))
                .andExpect(jsonPath("$.data.status").value("FROZEN"))
                .andExpect(jsonPath("$.data.frozen").value(true))
                .andExpect(jsonPath("$.data.snapshotUri").doesNotExist())
                .andExpect(jsonPath("$.data.caseCount").value(1))
                .andReturn().getResponse().getContentAsString();
        long customDatasetId = objectMapper.readTree(customResp).path("data").path("id").asLong();

        // Auto generation on /api/web/eval/datasets/auto by namespace ADMIN
        String createAutoBody = objectMapper.writeValueAsString(Map.of(
                "skillId", publicSkillId,
                "name", "auto-smoke",
                "caseCount", 3
        ));

        String autoResp = mockMvc.perform(post("/api/web/eval/datasets/auto")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createAutoBody)
                        .with(asUser(NS_ADMIN)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.source").value("MODEL_GENERATED"))
                .andExpect(jsonPath("$.data.displayType").value("auto"))
                .andExpect(jsonPath("$.data.status").value("FROZEN"))
                .andExpect(jsonPath("$.data.frozen").value(true))
                .andExpect(jsonPath("$.data.caseCount").value(3))
                .andReturn().getResponse().getContentAsString();
        long autoDatasetId = objectMapper.readTree(autoResp).path("data").path("id").asLong();

        // Plain namespace MEMBER can read datasets & snapshots for visible skill
        mockMvc.perform(get("/api/v1/eval/datasets/" + autoDatasetId + "/snapshot")
                        .with(asUser(NS_MEMBER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dataset.id").value(autoDatasetId))
                .andExpect(jsonPath("$.data.snapshot.schemaVersion").value("v1"))
                .andExpect(jsonPath("$.data.snapshot.cases.length()").value(3));

        // Verify audit trail captured creates
        var ownerAudits = auditLogRepository.search(OWNER, "EVAL_DATASET_CREATE", PageRequest.of(0, 10));
        assertThat(ownerAudits.getContent())
                .extracting(log -> log.getTargetId())
                .contains(customDatasetId);
    }

    @Test
    void invalidCustomPayloadAndInvalidAutoModelOutputAreRejectedWithoutPersisting() throws Exception {
        int beforeCount = evalDatasetRepository.findBySkillIdOrderByCreatedAtDesc(publicSkillId).size();

        String badCustomBody = objectMapper.writeValueAsString(Map.of(
                "skillId", publicSkillId,
                "name", "bad-custom",
                "datasetJson", "{\"schemaVersion\":\"v1\",\"cases\":[]}"
        ));
        mockMvc.perform(post("/api/v1/eval/datasets/custom")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badCustomBody)
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isBadRequest());

        RecordedEvalModelClient recorded = (RecordedEvalModelClient) evalModelClient;
        recorded.registerFixture("eval-public-skill", "{\"schemaVersion\":\"v99\",\"cases\":[]}");

        String badAutoBody = objectMapper.writeValueAsString(Map.of(
                "skillId", publicSkillId,
                "name", "bad-auto",
                "caseCount", 2
        ));
        mockMvc.perform(post("/api/v1/eval/datasets/auto")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badAutoBody)
                        .with(asUser(OWNER)).with(csrf()))
                .andExpect(status().isBadRequest());

        assertThat(evalDatasetRepository.findBySkillIdOrderByCreatedAtDesc(publicSkillId))
                .hasSize(beforeCount);
    }

    @Test
    void authorizationRunsBeforePayloadParsingAndBlocksPlainMembersAndStrangersOnWrites() throws Exception {
        // Invalid JSON sent by unauthorized user must return 403 Forbidden (auth runs BEFORE JSON parsing)
        String unauthorizedInvalidJsonBody = objectMapper.writeValueAsString(Map.of(
                "skillId", publicSkillId,
                "name", "unauth-malformed",
                "datasetJson", "{malformed-json-should-not-even-be-parsed"
        ));
        mockMvc.perform(post("/api/v1/eval/datasets/custom")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unauthorizedInvalidJsonBody)
                        .with(asUser(STRANGER)).with(csrf()))
                .andExpect(status().isForbidden());

        // Plain namespace MEMBER (not skill owner, not namespace ADMIN/OWNER) cannot trigger /custom or /auto
        mockMvc.perform(post("/api/v1/eval/datasets/custom")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unauthorizedInvalidJsonBody)
                        .with(asUser(NS_MEMBER)).with(csrf()))
                .andExpect(status().isForbidden());

        String autoBody = objectMapper.writeValueAsString(Map.of(
                "skillId", publicSkillId,
                "name", "member-auto-attempt",
                "caseCount", 2
        ));
        for (String prefix : new String[]{"/api/v1/eval/datasets", "/api/web/eval/datasets"}) {
            mockMvc.perform(post(prefix + "/auto")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(autoBody)
                            .with(asUser(NS_MEMBER)).with(csrf()))
                    .andExpect(status().isForbidden());

            mockMvc.perform(get(prefix)
                            .param("skillId", String.valueOf(privateSkillId))
                            .with(asUser(STRANGER)))
                    .andExpect(status().isForbidden());
        }

        // SUPER_ADMIN can generate datasets even on private skills
        mockMvc.perform(post("/api/v1/eval/datasets/auto")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skillId", privateSkillId,
                                "name", "admin-private-auto",
                                "caseCount", 2
                        )))
                        .with(asUser(ADMIN, "SUPER_ADMIN")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FROZEN"));
    }

    @Test
    void openApiExposesEvalDatasetContractsWithoutSnapshotUriAndExportsSpec() throws Exception {
        String schema = mockMvc.perform(get("/v3/api-docs").with(asUser(ADMIN, "SUPER_ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode root = objectMapper.readTree(schema);
        JsonNode schemas = root.path("components").path("schemas");
        assertThat(schemas.has("CreateCustomEvalDatasetRequest")).isTrue();
        assertThat(schemas.has("GenerateAutoEvalDatasetRequest")).isTrue();
        assertThat(schemas.has("EvalDatasetResponse")).isTrue();
        assertThat(schemas.path("EvalDatasetResponse").path("properties").has("snapshotUri")).isFalse();
        assertThat(schemas.path("EvalDatasetResponse").path("properties").has("frozen")).isTrue();
        assertThat(schemas.has("EvalDatasetSnapshotResponse")).isTrue();

        JsonNode paths = root.path("paths");
        for (String prefix : new String[]{"/api/v1/eval/datasets", "/api/web/eval/datasets"}) {
            assertThat(paths.path(prefix + "/custom").path("post").path("operationId").asText())
                    .startsWith("createCustomEvalDataset");
            assertThat(paths.path(prefix + "/auto").path("post").path("operationId").asText())
                    .startsWith("generateAutoEvalDataset");
            assertThat(paths.path(prefix).path("get").path("operationId").asText())
                    .startsWith("listEvalDatasets");
            assertThat(paths.path(prefix + "/{datasetId}").path("get").path("operationId").asText())
                    .startsWith("getEvalDataset");
            assertThat(paths.path(prefix + "/{datasetId}/snapshot").path("get").path("operationId").asText())
                    .startsWith("getEvalDatasetSnapshot");
        }
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "eval-openapi.json"), schema, StandardCharsets.UTF_8);
    }

    private Long seedPublishedSkill(Long namespaceId, String slug, SkillVisibility visibility) {
        List<Skill> existing = skillRepository.findByNamespaceIdAndSlug(namespaceId, slug);
        if (!existing.isEmpty()) {
            return existing.get(0).getId();
        }
        Skill skill = skillRepository.save(new Skill(namespaceId, slug, OWNER, visibility));
        SkillVersion version = new SkillVersion(skill.getId(), "1.0.0", OWNER);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        version = skillVersionRepository.save(version);

        skill.setLatestVersionId(version.getId());
        skillRepository.save(skill);

        String skillMd = "---\nname: " + slug + "\ndescription: Demo skill\n---\n# " + slug + "\n";
        byte[] bytes = skillMd.getBytes(StandardCharsets.UTF_8);
        String storageKey = "skills/" + skill.getId() + "/" + version.getId() + "/SKILL.md";
        objectStorageService.putObject(storageKey, new ByteArrayInputStream(bytes), bytes.length, "text/markdown");
        skillFileRepository.save(new SkillFile(
                version.getId(), "SKILL.md", (long) bytes.length, "text/markdown", "sha256-demo", storageKey));
        return skill.getId();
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
}
