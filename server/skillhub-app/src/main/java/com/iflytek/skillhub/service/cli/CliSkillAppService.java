package com.iflytek.skillhub.service.cli;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import org.springframework.transaction.annotation.Transactional;
import com.iflytek.skillhub.domain.skill.service.SkillDownloadService;
import com.iflytek.skillhub.domain.skill.service.SkillPublishService;
import com.iflytek.skillhub.domain.skill.service.SkillQueryService;
import com.iflytek.skillhub.domain.skill.validation.PackageEntry;
import com.iflytek.skillhub.dto.cli.CliDeleteResponse;
import com.iflytek.skillhub.dto.cli.CliDryRunResponse;
import com.iflytek.skillhub.dto.cli.CliNamespaceSyncItemResponse;
import com.iflytek.skillhub.dto.cli.CliNamespaceSyncResponse;
import com.iflytek.skillhub.dto.cli.CliPublishResponse;
import com.iflytek.skillhub.dto.cli.CliResolveResponse;
import com.iflytek.skillhub.repository.GithubSkillSourceQueryRepository;
import com.iflytek.skillhub.service.AuditRequestContext;
import com.iflytek.skillhub.service.SkillDeleteAppService;
import com.iflytek.skillhub.service.SkillSearchAppService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.InputStreamResource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class CliSkillAppService {

    private final SkillSearchAppService skillSearchAppService;
    private final SkillQueryService skillQueryService;
    private final SkillDownloadService skillDownloadService;
    private final SkillDeleteAppService skillDeleteAppService;
    private final SkillPublishService skillPublishService;
    private final GithubSkillSourceQueryRepository githubSkillSourceQueryRepository;
    private SkillVersionRepository versions;

    @Autowired
    public void setVersions(SkillVersionRepository versions) { this.versions = versions; }

    public CliSkillAppService(
            SkillSearchAppService skillSearchAppService,
            SkillQueryService skillQueryService,
            SkillDownloadService skillDownloadService,
            SkillDeleteAppService skillDeleteAppService,
            SkillPublishService skillPublishService) {
        this(skillSearchAppService, skillQueryService, skillDownloadService, skillDeleteAppService,
                skillPublishService, null);
    }

    @Autowired
    public CliSkillAppService(
            SkillSearchAppService skillSearchAppService,
            SkillQueryService skillQueryService,
            SkillDownloadService skillDownloadService,
            SkillDeleteAppService skillDeleteAppService,
            SkillPublishService skillPublishService,
            GithubSkillSourceQueryRepository githubSkillSourceQueryRepository) {
        this.skillSearchAppService = skillSearchAppService;
        this.skillQueryService = skillQueryService;
        this.skillDownloadService = skillDownloadService;
        this.skillDeleteAppService = skillDeleteAppService;
        this.skillPublishService = skillPublishService;
        this.githubSkillSourceQueryRepository = githubSkillSourceQueryRepository;
    }

    public record CliSearchItem(String namespace, String slug, String latestVersion, String summary) {}
    public record CliSearchResult(List<CliSearchItem> items, long total, int limit) {}

    public CliSearchResult search(String q, int limit, String userId, Map<Long, NamespaceRole> userNsRoles) {
        SkillSearchAppService.SearchResponse response = skillSearchAppService.searchInstallableLatest(
                q, null, "newest", 0, limit, userId, userNsRoles
        );

        List<CliSearchItem> items = response.items().stream()
                .map(item -> new CliSearchItem(
                        item.namespace(),
                        item.slug(),
                        item.publishedVersion().version(),
                        item.summary()
                ))
                .toList();

        return new CliSearchResult(items, response.total(), limit);
    }

    public CliResolveResponse resolve(String namespace, String slug, String version, String userId, Map<Long, NamespaceRole> userNsRoles) {
        return resolve(namespace, slug, version, null, userId, userNsRoles);
    }

    public CliResolveResponse resolve(String namespace, String slug, String version, Long skillId,
                                      String userId, Map<Long, NamespaceRole> userNsRoles) {
        SkillQueryService.ResolvedVersionDTO resolved = skillQueryService.resolveVersion(
                namespace, slug, version, null, null, skillId, userId, userNsRoles
        );

        return new CliResolveResponse(
                resolved.namespace(),
                resolved.slug(),
                resolved.version(),
                resolved.versionId(),
                resolved.fingerprint(),
                resolved.downloadUrl(),
                // resolveVersion has already authorized the viewer for this version.
                githubSkillSourceQueryRepository == null || resolved.versionId() == null ? null
                        : githubSkillSourceQueryRepository.findPublishedSyncedVersion(resolved.versionId()).orElse(null)
        );
    }

    public CliNamespaceSyncResponse listNamespaceSkills(
            String namespace,
            int page,
            int limit,
            String userId,
            Map<Long, NamespaceRole> userNsRoles) {
        Map<Long, NamespaceRole> roles = userNsRoles != null ? userNsRoles : Map.of();
        Page<Skill> skills = skillQueryService.listInstallableSkillsByNamespace(
                namespace, userId, roles, PageRequest.of(page, limit));

        List<CliNamespaceSyncItemResponse> items = skills.getContent().stream()
                .map(skill -> toNamespaceSyncItem(skill, namespace, userId, roles))
                .toList();
        String nextCursor = skills.hasNext() ? String.valueOf(page + 1) : null;
        return new CliNamespaceSyncResponse(items, nextCursor);
    }

    private CliNamespaceSyncItemResponse toNamespaceSyncItem(
            Skill skill,
            String namespace,
            String userId,
            Map<Long, NamespaceRole> userNsRoles) {
        SkillQueryService.ResolvedVersionDTO resolved = skillQueryService.resolveVersionById(
                skill.getLatestVersionId(), userId, userNsRoles, Set.of());
        if (!skill.getId().equals(resolved.skillId())) {
            throw new IllegalStateException("Published version does not belong to the listed skill");
        }
        return new CliNamespaceSyncItemResponse(
                namespace,
                skill.getSlug(),
                resolved.version(),
                resolved.versionId(),
                resolved.fingerprint(),
                skill.getUpdatedAt(),
                skill.getVisibility().name(),
                resolved.downloadUrl()
        );
    }

    public ResponseEntity<InputStreamResource> downloadLatest(String namespace, String slug, HttpServletRequest request) {
        return downloadLatest(namespace, slug, null, request);
    }

    public ResponseEntity<InputStreamResource> downloadLatest(String namespace, String slug, Long skillId, HttpServletRequest request) {
        String userId = (String) request.getAttribute("userId");
        @SuppressWarnings("unchecked")
        Map<Long, NamespaceRole> userNsRoles = (Map<Long, NamespaceRole>) request.getAttribute("userNsRoles");
        @SuppressWarnings("unchecked")
        Set<String> platformRoles = (Set<String>) request.getAttribute("platformRoles");

        SkillDownloadService.DownloadResult result = skillDownloadService.downloadLatest(
                namespace, slug, skillId, userId, userNsRoles != null ? userNsRoles : Map.of(),
                platformRoles != null ? platformRoles : Set.of()
        );

        return buildDownloadResponse(result);
    }

    public ResponseEntity<InputStreamResource> downloadVersion(String namespace, String slug, String version, HttpServletRequest request) {
        return downloadVersion(namespace, slug, version, null, request);
    }

    public ResponseEntity<InputStreamResource> downloadVersion(String namespace, String slug, String version, Long skillId, HttpServletRequest request) {
        String userId = (String) request.getAttribute("userId");
        @SuppressWarnings("unchecked")
        Map<Long, NamespaceRole> userNsRoles = (Map<Long, NamespaceRole>) request.getAttribute("userNsRoles");
        @SuppressWarnings("unchecked")
        Set<String> platformRoles = (Set<String>) request.getAttribute("platformRoles");

        SkillDownloadService.DownloadResult result = skillDownloadService.downloadVersion(
                namespace, slug, version, skillId, userId, userNsRoles != null ? userNsRoles : Map.of(),
                platformRoles != null ? platformRoles : Set.of()
        );

        return buildDownloadResponse(result);
    }

    public CliDeleteResponse deleteRemote(String namespace, String slug, PlatformPrincipal principal, AuditRequestContext auditContext) {
        SkillDeleteAppService.DeleteResult result = skillDeleteAppService.deleteSkillFromPortal(
                namespace, slug, null, principal, auditContext
        );

        return new CliDeleteResponse(
                result.deleted(),
                "remote",
                "delete",
                result.namespace(),
                result.slug()
        );
    }

    public CliDryRunResponse validatePublish(String namespace, List<PackageEntry> entries, String publisherId, SkillVisibility visibility, Set<String> platformRoles) {
        SkillPublishService.DryRunResult result = skillPublishService.validateOnly(
                namespace, entries, publisherId, visibility, platformRoles);
        return new CliDryRunResponse(
                result.valid(),
                result.errors(),
                result.warnings(),
                result.resolvedSlug(),
                result.resolvedVersion()
        );
    }

    public CliPublishResponse publish(String namespace, List<PackageEntry> entries, String publisherId, SkillVisibility visibility, Set<String> platformRoles) {
        return publish(namespace, entries, publisherId, visibility, platformRoles, null);
    }

    public CliPublishResponse publish(String namespace, List<PackageEntry> entries, String publisherId,
                                      SkillVisibility visibility, Set<String> platformRoles,
                                      Set<String> tokenCapabilities) {
        return publish(namespace, entries, publisherId, visibility, platformRoles, tokenCapabilities, null);
    }

    @Transactional
    public CliPublishResponse publish(String namespace, List<PackageEntry> entries, String publisherId,
                                      SkillVisibility visibility, Set<String> platformRoles,
                                      Set<String> tokenCapabilities, String changelog) {
        return publish(namespace, entries, publisherId, visibility, platformRoles, tokenCapabilities, changelog, null);
    }

    @Transactional
    public CliPublishResponse publish(String namespace, List<PackageEntry> entries, String publisherId,
                                      SkillVisibility visibility, Set<String> platformRoles,
                                      Set<String> tokenCapabilities, String changelog, Long skillId) {
        if (skillId != null && tokenCapabilities != null) {
            throw new DomainBadRequestException("error.skill.access.denied", "skillId");
        }
        SkillPublishService.PublishResult result = tokenCapabilities == null
                ? skillId != null
                ? skillPublishService.publishFromEntries(namespace, entries, publisherId, visibility,
                        platformRoles, false, null, null, null, false, skillId)
                : skillPublishService.publishFromEntries(namespace, entries, publisherId, visibility, platformRoles, false)
                : skillPublishService.publishCandidateFromEntries(namespace, entries, publisherId, visibility,
                        platformRoles, false, null, null, null, false, tokenCapabilities);
        if (changelog != null && !changelog.isBlank()) {
            result.version().setChangelog(changelog.strip());
            versions.save(result.version());
        }

        return new CliPublishResponse(
                namespace,
                result.slug(),
                result.version().getVersion(),
                visibility.name(),
                result.version().getStatus().name()
        );
    }

    private ResponseEntity<InputStreamResource> buildDownloadResponse(SkillDownloadService.DownloadResult result) {
        if (result.presignedUrl() != null) {
            return ResponseEntity.status(302)
                    .header(HttpHeaders.LOCATION, result.presignedUrl())
                    .build();
        }

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + result.filename() + "\"")
                .contentType(MediaType.parseMediaType(result.contentType()))
                .contentLength(result.contentLength())
                .body(new InputStreamResource(result.openContent()));
    }
}
