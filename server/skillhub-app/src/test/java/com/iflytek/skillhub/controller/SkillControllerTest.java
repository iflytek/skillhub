package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.service.SkillDownloadService;
import com.iflytek.skillhub.domain.skill.service.SkillQueryService;
import com.iflytek.skillhub.dto.SkillSuiteReferenceResponse;
import com.iflytek.skillhub.dto.GithubSkillSourceResponse;
import com.iflytek.skillhub.repository.GithubSkillSourceQueryRepository;
import com.iflytek.skillhub.service.SkillLabelAppService;
import com.iflytek.skillhub.service.SkillSuiteAppService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SkillControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NamespaceMemberRepository namespaceMemberRepository;

    @MockitoBean
    private SkillQueryService skillQueryService;

    @MockitoBean
    private SkillDownloadService skillDownloadService;

    @MockitoBean
    private SkillLabelAppService skillLabelAppService;

    @MockitoBean
    private SkillSuiteAppService skillSuiteAppService;

    @MockitoBean
    private GithubSkillSourceQueryRepository githubSkillSourceQueryRepository;

    @Test
    void getSkillDetailShouldExposeOnlyPublishedGithubSource() throws Exception {
        when(skillQueryService.getSkillDetail(eq("team"), eq("demo"), org.mockito.ArgumentMatchers.<Long>isNull(), eq((String) null), eq(Map.of()), eq(Set.of())))
                .thenReturn(publishedGithubSkill());
        when(skillSuiteAppService.findVisibleMemberships(
                eq(1L), eq((String) null), eq(Map.of()), anySet(), eq(0), eq(20)))
                .thenReturn(new com.iflytek.skillhub.dto.PageResponse<>(List.of(), 0, 0, 20));
        when(githubSkillSourceQueryRepository.findPublishedVersion(10L))
                .thenReturn(Optional.of(new GithubSkillSourceResponse(
                        "upstream", "skills", "agents/demo", "a".repeat(40),
                        2, "PRESENT_UNCLASSIFIED", List.of(new GithubSkillSourceResponse.LicenseDocument(
                        "REPOSITORY_ROOT", "LICENSE", true)),
                        new GithubSkillSourceResponse.UpstreamTag("AFTER_TAG", "REPOSITORY", "v1.3.2",
                                "d".repeat(40), 3, null),
                        null)));

        mockMvc.perform(get("/api/web/skills/team/demo"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.webUrl").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.githubSource.ownerLogin").value("upstream"))
                .andExpect(jsonPath("$.data.githubSource.skillPath").value("agents/demo"))
                .andExpect(jsonPath("$.data.githubSource.commitSha").value("a".repeat(40)))
                .andExpect(jsonPath("$.data.githubSource.licenseDocuments[0].path").value("LICENSE"))
                .andExpect(jsonPath("$.data.githubSource.upstreamTag.status").value("AFTER_TAG"))
                .andExpect(jsonPath("$.data.githubSource.upstreamTag.scope").value("REPOSITORY"))
                .andExpect(jsonPath("$.data.githubSource.upstreamTag.tag").value("v1.3.2"))
                .andExpect(jsonPath("$.data.githubSource.upstreamTag.commitsAfterTag").value(3))
                .andExpect(jsonPath("$.data.githubSource.declaredVersion").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.githubSource.ingestionStatus").doesNotExist());
    }

    @Test
    void getSkillDetailShouldNotReadGithubSourceWhenTeamSkillIsForbidden() throws Exception {
        when(skillQueryService.getSkillDetail(eq("team"), eq("demo"), org.mockito.ArgumentMatchers.<Long>isNull(), eq((String) null), eq(Map.of()), eq(Set.of())))
                .thenThrow(new DomainForbiddenException("error.skill.access.denied", "demo"));

        mockMvc.perform(get("/api/web/skills/team/demo"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.githubSource").doesNotExist());
        verifyNoInteractions(githubSkillSourceQueryRepository);
    }

    private SkillQueryService.SkillDetailDTO publishedGithubSkill() {
        return new SkillQueryService.SkillDetailDTO(
                1L, "demo", "Demo", "owner-1", "Alice", "Synced skill",
                "PRIVATE", "ACTIVE", 0L, 0, 0, null, 0, false, 1L,
                Instant.parse("2026-03-15T10:00:00Z"),
                Instant.parse("2026-03-15T10:00:00Z"),
                false, false, true, true,
                new com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService.VersionProjection(
                        10L, "1.0.0", "PUBLISHED"),
                new com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService.VersionProjection(
                        10L, "1.0.0", "PUBLISHED"),
                null, null, "PUBLISHED", null, null);
    }

    @Test
    void getSkillDetailHandlesAHandedOverNamespaceOwnedArchivedSkill() throws Exception {
        SkillQueryService.SkillDetailDTO dto = new SkillQueryService.SkillDetailDTO(
                1L, "demo", "Demo", null, "Maintainer", "Handed over skill",
                "PRIVATE", "ARCHIVED", 0L, 0, 0, null, 0, false, 1L,
                Instant.parse("2026-03-15T10:00:00Z"),
                Instant.parse("2026-03-15T10:00:00Z"),
                true, false, true, false,
                new com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService.VersionProjection(
                        10L, "1.0.0", "PUBLISHED"),
                new com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService.VersionProjection(
                        10L, "1.0.0", "PUBLISHED"),
                null, null, "PUBLISHED", null, null);
        when(skillQueryService.getSkillDetail(eq("team"), eq("demo"), org.mockito.ArgumentMatchers.<Long>isNull(), eq((String) null), eq(Map.of()), eq(Set.of())))
                .thenReturn(dto);
        when(skillSuiteAppService.findVisibleMemberships(
                eq(1L), eq((String) null), eq(Map.of()), anySet(), eq(0), eq(20)))
                .thenReturn(new com.iflytek.skillhub.dto.PageResponse<>(List.of(), 0, 0, 20));

        mockMvc.perform(get("/api/web/skills/team/demo"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ARCHIVED"))
                .andExpect(jsonPath("$.data.ownerId").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void generatedOpenApiDescribesNativeRegistryFileAndDownloadContracts() throws Exception {
        var response = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/skills/{namespace}/{slug}/versions/{version}/file'].get.responses['200'].content['application/octet-stream'].schema.format").value("binary"))
                .andExpect(jsonPath("$.paths['/api/v1/skills/{namespace}/{slug}/versions/{version}/download'].get.responses['200'].content['application/zip'].schema.format").value("binary"))
                .andExpect(jsonPath("$.paths['/api/v1/skills/{namespace}/{slug}/versions/{version}/download'].get.responses['302'].headers.Location.schema.format").value("uri"))
                .andExpect(jsonPath("$.components.schemas.SkillDetailResponse.properties.webUrl.nullable").value(true))
                .andExpect(jsonPath("$.components.schemas.SkillDetailResponse.properties.webUrl.format").value("uri"))
                .andExpect(jsonPath("$.components.schemas.CliResolveResponse.required.length()").value(6))
                .andExpect(jsonPath("$.components.schemas.SkillVersionResponse.properties.changelog.nullable").value(true))
                .andReturn().getResponse();
        Files.writeString(Path.of("target", "registry-openapi.json"), response.getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void anonymousVersionDownloadRetainsStreamAndRedirectDelivery() throws Exception {
        byte[] archive = new byte[] {80, 75, 3, 4};
        when(skillDownloadService.downloadVersion("team", "demo", "1.0.0", null, null, Map.of(), Set.of()))
                .thenReturn(new SkillDownloadService.DownloadResult(() -> new ByteArrayInputStream(archive),
                        "demo.zip", archive.length, "application/zip", null, false));
        mockMvc.perform(get("/api/v1/skills/team/demo/versions/1.0.0/download"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/zip"))
                .andExpect(content().bytes(archive));

        when(skillDownloadService.downloadVersion("team", "demo", "1.0.0", null, null, Map.of(), Set.of()))
                .thenReturn(new SkillDownloadService.DownloadResult(() -> { throw new AssertionError("Redirect must not open content"); },
                        "demo.zip", archive.length, "application/zip", "https://storage.example/demo.zip", false));
        mockMvc.perform(get("/api/v1/skills/team/demo/versions/1.0.0/download"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://storage.example/demo.zip"))
                .andExpect(content().string(""));
    }

    @Test
    void anonymousFixedVersionFileReturnsRawUtf8ForNativeClients() throws Exception {
        byte[] markdown = "# 技能说明\nRead references/note.md.\n".getBytes(StandardCharsets.UTF_8);
        when(skillQueryService.getFileContent(
                "team", "demo", "1.0.0", "SKILL.md", null, null, Map.of()))
                .thenReturn(new ByteArrayInputStream(markdown));

        mockMvc.perform(get("/api/v1/skills/team/demo/versions/1.0.0/file")
                        .param("path", "SKILL.md")
                        .accept("text/plain"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/octet-stream"))
                .andExpect(content().bytes(markdown));
    }

    @Test
    void anonymousVersionProbePreservesPageSizeAndNullableFields() throws Exception {
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner-1");
        var pageable = org.springframework.data.domain.PageRequest.of(0, 1);
        when(skillQueryService.listVersions("team", "demo", null, null, Map.of(), pageable, false))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(version), pageable, 3));
        when(skillQueryService.isDownloadAvailable(eq(version), org.mockito.ArgumentMatchers.nullable(String.class))).thenReturn(true);

        mockMvc.perform(get("/api/v1/skills/team/demo/versions").param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(1))
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].version").value("1.0.0"))
                .andExpect(jsonPath("$.data.items[0].downloadAvailable").value(true))
                .andExpect(jsonPath("$.data.items[0]").value(org.hamcrest.Matchers.hasKey("changelog")))
                .andExpect(jsonPath("$.data.items[0].changelog").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.items[0]").value(org.hamcrest.Matchers.hasKey("publishedAt")))
                .andExpect(jsonPath("$.data.items[0].publishedAt").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void getVersionDetailShouldReturnMetadataFields() throws Exception {
        String parsedMetadata = """
                {"name":"demo","complianceSnapshot":{"schemaVersion":"1.0","items":[{"standard":"mitre-attack","version":"v19.1","controlId":"T1059","evidence":[]}],"digest":"sha256:demo"}}
                """;
        when(skillQueryService.getVersionDetail(
                eq("team"),
                eq("demo"),
                eq("1.0.0"),
                eq((Long) null),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of())))
                .thenReturn(new SkillQueryService.SkillVersionDetailDTO(
                        10L,
                        "1.0.0",
                        "PUBLISHED",
                        "initial",
                        2,
                        128L,
                        Instant.parse("2026-03-12T12:00:00Z"),
                        parsedMetadata,
                        "[{\"path\":\"SKILL.md\"}]"
                ));

        mockMvc.perform(get("/api/v1/skills/team/demo/versions/1.0.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.version").value("1.0.0"))
                .andExpect(jsonPath("$.data.parsedMetadataJson").value(parsedMetadata))
                .andExpect(jsonPath("$.data.complianceSnapshot.items[0].controlId").value("T1059"))
                .andExpect(jsonPath("$.data.manifestJson").value("[{\"path\":\"SKILL.md\"}]"))
                .andExpect(jsonPath("$.data.githubSource").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void getVersionDetailShouldExposeThatVersionsGithubSource() throws Exception {
        when(skillQueryService.getVersionDetail(eq("github"), eq("demo"), eq("0.0.0-gabc"),
                eq((Long) null), eq((String) null), eq(Map.<Long, NamespaceRole>of())))
                .thenReturn(new SkillQueryService.SkillVersionDetailDTO(
                        11L, "0.0.0-gabc", "PUBLISHED", null, 1, 10L,
                        Instant.parse("2026-11-01T00:00:00Z"), "{}", "[]"));
        when(githubSkillSourceQueryRepository.findPublishedSyncedVersion(11L))
                .thenReturn(Optional.of(new GithubSkillSourceResponse(
                        "obra", "superpowers", "skills/brainstorming", "2ce8aa15".repeat(5), 1,
                        "RECOGNIZED", List.of(),
                        new GithubSkillSourceResponse.UpstreamTag("EXACT", "REPOSITORY", "v7.0.1",
                                "2ce8aa15".repeat(5), 0, null),
                        "2.1.0")));

        mockMvc.perform(get("/api/v1/skills/github/demo/versions/0.0.0-gabc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("0.0.0-gabc"))
                .andExpect(jsonPath("$.data.githubSource.commitSha").value("2ce8aa15".repeat(5)))
                .andExpect(jsonPath("$.data.githubSource.upstreamTag.status").value("EXACT"))
                .andExpect(jsonPath("$.data.githubSource.upstreamTag.tag").value("v7.0.1"))
                .andExpect(jsonPath("$.data.githubSource.upstreamTag.commitsAfterTag").value(0))
                .andExpect(jsonPath("$.data.githubSource.declaredVersion").value("2.1.0"));
    }

    @Test
    void getVersionDetailShouldRemainUtcAcrossJvmDefaultTimeZones() throws Exception {
        when(skillQueryService.getVersionDetail(
                eq("team"),
                eq("demo"),
                eq("1.0.0"),
                eq((Long) null),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of())))
                .thenReturn(new SkillQueryService.SkillVersionDetailDTO(
                        10L,
                        "1.0.0",
                        "PUBLISHED",
                        "initial",
                        2,
                        128L,
                        Instant.parse("2026-03-12T12:00:00Z"),
                        "{\"name\":\"demo\"}",
                        "[{\"path\":\"SKILL.md\"}]"
                ));

        TimeZone original = TimeZone.getDefault();
        try {
            for (String zoneId : List.of("Asia/Shanghai", "America/Los_Angeles")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zoneId));
                mockMvc.perform(get("/api/v1/skills/team/demo/versions/1.0.0"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.publishedAt").value("2026-03-12T12:00:00Z"));
            }
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void resolveVersionShouldReturnUnifiedEnvelope() throws Exception {
        when(skillQueryService.resolveVersion(
                eq("team"),
                eq("demo"),
                eq(null),
                eq("latest"),
                eq(null),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of())))
                .thenReturn(new SkillQueryService.ResolvedVersionDTO(
                        1L,
                        "team",
                        "demo",
                        "1.2.0",
                        20L,
                        "sha256:abc",
                        null,
                        "/api/v1/skills/team/demo/versions/1.2.0/download"
                ));

        mockMvc.perform(get("/api/v1/skills/team/demo/resolve").param("tag", "latest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.namespace").value("team"))
                .andExpect(jsonPath("$.data.slug").value("demo"))
                .andExpect(jsonPath("$.data.downloadUrl").value("/api/v1/skills/team/demo/versions/1.2.0/download"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void getSkillDetailShouldExposePendingPreviewFlags() throws Exception {
        when(skillQueryService.getSkillDetail(
                eq("team"),
                eq("demo"),
                org.mockito.ArgumentMatchers.<Long>isNull(),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of()), org.mockito.ArgumentMatchers.anySet()))
                .thenReturn(new SkillQueryService.SkillDetailDTO(
                        1L,
                        "demo",
                        "Demo",
                        "owner-1",
                        "Alice",
                        "Pending preview",
                        "PUBLIC",
                        "ACTIVE",
                        10L,
                        2,
                        0,
                        null,
                        0,
                        false,
                        1L,
                        Instant.parse("2026-03-15T10:00:00Z"),
                        Instant.parse("2026-03-15T10:00:00Z"),
                        true,
                        false,
                        false,
                        false,
                        new com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService.VersionProjection(11L, "1.1.0", "PENDING_REVIEW"),
                        null,
                        new com.iflytek.skillhub.domain.skill.service.SkillLifecycleProjectionService.VersionProjection(11L, "1.1.0", "PENDING_REVIEW"),
                        null,
                        "OWNER_PREVIEW",
                        null,
                        null
                ));
        SkillSuiteReferenceResponse suiteReference = new SkillSuiteReferenceResponse(
                9L, "team", "demo-suite", "Demo Suite", "2.0.0", 3,
                true, List.of(), 0, 0);
        when(skillSuiteAppService.findVisibleMemberships(
                eq(1L), eq((String) null), eq(Map.of()), anySet(), eq(0), eq(20)))
                .thenReturn(new com.iflytek.skillhub.dto.PageResponse<>(
                        List.of(suiteReference), 1, 0, 20));

        mockMvc.perform(get("/api/web/skills/team/demo"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.ownerDisplayName").value("Alice"))
                .andExpect(jsonPath("$.data.canSubmitPromotion").value(false))
                .andExpect(jsonPath("$.data.headlineVersion.version").value("1.1.0"))
                .andExpect(jsonPath("$.data.ownerPreviewVersion.id").value(11L))
                .andExpect(jsonPath("$.data.resolutionMode").value("OWNER_PREVIEW"))
                .andExpect(jsonPath("$.data.entryForSuites[0].slug").value("demo-suite"))
                .andExpect(jsonPath("$.data.entryForSuites[0].version").value("2.0.0"))
                .andExpect(jsonPath("$.data.entryForSuites[0].memberCount").value(3))
                .andExpect(jsonPath("$.data.memberOfSuites.total").value(1))
                .andExpect(jsonPath("$.data.memberOfSuites.items[0].currentSkillEntry").value(true))
                .andExpect(jsonPath("$.data.canInteract").value(false))
                .andExpect(jsonPath("$.data.canReport").value(false));
    }

    @Test
    void getSkillDetailShouldReturnForbiddenForArchivedNamespace() throws Exception {
        when(skillQueryService.getSkillDetail(
                eq("team"),
                eq("demo"),
                org.mockito.ArgumentMatchers.<Long>isNull(),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of()), org.mockito.ArgumentMatchers.anySet()))
                .thenThrow(new DomainForbiddenException("error.namespace.archived", "team"));

        mockMvc.perform(get("/api/web/skills/team/demo"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void listFilesByTagShouldReturnUnifiedEnvelope() throws Exception {
        when(skillQueryService.listFilesByTag(
                eq("team"),
                eq("demo"),
                eq("latest"),
                eq((Long) null),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of())))
                .thenReturn(List.of(new SkillFile(20L, "README.md", 32L, "text/markdown", "hash", "key")));

        mockMvc.perform(get("/api/v1/skills/team/demo/tags/latest/files"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].filePath").value("README.md"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void downloadableVersionFilterShouldPreserveFilteredPagination() throws Exception {
        SkillVersion version = new SkillVersion(1L, "2.0.0", "owner-1");
        var pageable = org.springframework.data.domain.PageRequest.of(1, 1);
        when(skillQueryService.listVersions("team", "demo", null, null, Map.of(), pageable, true))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(version), pageable, 3));
        when(skillQueryService.isDownloadAvailable(eq(version), org.mockito.ArgumentMatchers.nullable(String.class))).thenReturn(true);

        mockMvc.perform(get("/api/v1/skills/team/demo/versions")
                        .param("downloadableOnly", "true").param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items[0].version").value("2.0.0"))
                .andExpect(jsonPath("$.data.items[0].downloadAvailable").value(true));
        verify(skillQueryService).listVersions("team", "demo", null, null, Map.of(), pageable, true);
    }

    @Test
    void listVersionsShouldExposeDownloadAvailability() throws Exception {
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner-1");
        version.setParsedMetadataJson("""
                {"complianceSnapshot":{"schemaVersion":"1.0","items":[{"standard":"mitre-attack","version":"v19.1","controlId":"T1059","evidence":[]}],"digest":"sha256:demo"}}
                """);
        when(skillQueryService.listVersions(
                eq("team"),
                eq("demo"),
                eq((Long) null),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of()),
                any(),
                eq(false)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(version)));
        when(skillQueryService.isDownloadAvailable(eq(version), org.mockito.ArgumentMatchers.nullable(String.class))).thenReturn(false);

        mockMvc.perform(get("/api/v1/skills/team/demo/versions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].downloadAvailable").value(false))
                .andExpect(jsonPath("$.data.items[0].complianceSnapshot.items[0].standard").value("mitre-attack"));
    }

    @Test
    void compareVersionsShouldReturnStructuredDiffEnvelope() throws Exception {
        when(skillQueryService.compareVersions(
                eq("team"),
                eq("demo"),
                eq("1.0.0"),
                eq("1.1.0"),
                eq((Long) null),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of())))
                .thenReturn(new SkillQueryService.SkillVersionCompareDTO(
                        "1.0.0",
                        "1.1.0",
                        new SkillQueryService.SkillVersionCompareSummaryDTO(1, 0, 1, 0, 2, 1),
                        List.of(new SkillQueryService.SkillVersionCompareFileDTO(
                                "README.md",
                                "MODIFIED",
                                10L,
                                12L,
                                false,
                                false,
                                List.of(new SkillQueryService.SkillVersionCompareHunkDTO(
                                        1,
                                        2,
                                        1,
                                        3,
                                        List.of(
                                                new SkillQueryService.SkillVersionCompareLineDTO("CONTEXT", "# Demo", 1, 1),
                                                new SkillQueryService.SkillVersionCompareLineDTO("DELETE", "old", 2, null),
                                                new SkillQueryService.SkillVersionCompareLineDTO("ADD", "new", null, 2)
                                        )))))));

        mockMvc.perform(get("/api/v1/skills/team/demo/versions/compare")
                        .param("from", "1.0.0")
                        .param("to", "1.1.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.from").value("1.0.0"))
                .andExpect(jsonPath("$.data.to").value("1.1.0"))
                .andExpect(jsonPath("$.data.summary.totalFiles").value(1))
                .andExpect(jsonPath("$.data.files[0].path").value("README.md"))
                .andExpect(jsonPath("$.data.files[0].hunks[0].lines[1].type").value("DELETE"));
    }

    @Test
    void compareVersionsShouldRejectSameVersion() throws Exception {
        when(skillQueryService.compareVersions(
                eq("team"),
                eq("demo"),
                eq("1.0.0"),
                eq("1.0.0"),
                eq((Long) null),
                eq((String) null),
                eq(Map.<Long, NamespaceRole>of())))
                .thenThrow(new DomainBadRequestException("error.skill.version.compare.same"));

        mockMvc.perform(get("/api/v1/skills/team/demo/versions/compare")
                        .param("from", "1.0.0")
                        .param("to", "1.0.0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }
}
