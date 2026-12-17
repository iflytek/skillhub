package com.iflytek.skillhub.domain.skill.service;

import com.iflytek.skillhub.domain.event.BusinessEventSnapshot;

import com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy;
import com.iflytek.skillhub.domain.review.ReviewAvatarParticipant;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.event.ReviewSubmittedEvent;
import com.iflytek.skillhub.domain.event.SkillPublishedEvent;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.namespace.SlugValidator;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.review.TeamAutoPublicationPolicy;
import com.iflytek.skillhub.domain.security.SecurityScanService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.LocalizedDomainException;
import com.iflytek.skillhub.domain.skill.*;
import com.iflytek.skillhub.domain.skill.metadata.ComplianceMetadataService;
import com.iflytek.skillhub.domain.skill.metadata.ComplianceSnapshot;
import com.iflytek.skillhub.domain.skill.metadata.SkillMetadata;
import com.iflytek.skillhub.domain.skill.metadata.SkillMetadataParser;
import com.iflytek.skillhub.domain.skill.validation.PackageEntry;
import com.iflytek.skillhub.domain.skill.validation.PrePublishValidator;
import com.iflytek.skillhub.domain.skill.validation.SkillPackageValidator;
import com.iflytek.skillhub.domain.skill.validation.ValidationResult;
import com.iflytek.skillhub.storage.ObjectStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.Yaml;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Publishes packaged skill artifacts into persisted skill and version records.
 *
 * <p>The service validates archive contents, parses metadata, stores files,
 * creates review tasks when needed, and updates the skill's lifecycle pointer.
 */
@Service
public class SkillPublishService {
    private final SkillOwnerAccessPolicy ownerAccess;
    // Optional so partially wired contexts (focused slice tests) still boot; production always
    // provides it and then every publish target check follows current responsibility.
    private final org.springframework.beans.factory.ObjectProvider<com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService> conversionRestriction;

    private static final DateTimeFormatter AUTO_VERSION_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMdd.HHmmss").withZone(ZoneId.systemDefault());
    private static final Set<SkillVersionStatus> REPLACEABLE_VERSION_STATUSES = Set.of(
            SkillVersionStatus.DRAFT,
            SkillVersionStatus.SCAN_FAILED,
            SkillVersionStatus.UPLOADED,
            SkillVersionStatus.REJECTED
    );
    private static final Logger log = LoggerFactory.getLogger(SkillPublishService.class);

    private ReviewAvatarParticipant avatarParticipant;
    private SkillVisibilityService visibilityService;
    private TeamAutoPublicationPolicy teamAutoPublicationPolicy;
    private com.iflytek.skillhub.domain.githubsync.GithubSyncAutoPublicationPolicy githubSyncAutoPublicationPolicy;

    @Autowired(required = false)
    public void setTeamAutoPublicationPolicy(TeamAutoPublicationPolicy policy) {
        this.teamAutoPublicationPolicy = policy;
    }

    @Autowired(required = false)
    public void setGithubSyncAutoPublicationPolicy(
            com.iflytek.skillhub.domain.githubsync.GithubSyncAutoPublicationPolicy policy) {
        this.githubSyncAutoPublicationPolicy = policy;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setVisibilityService(SkillVisibilityService service) { this.visibilityService = service; }

    @Autowired
    public void setAvatarParticipant(ReviewAvatarParticipant participant) {
        this.avatarParticipant = participant;
    }

    private void withdrawTask(ReviewTask task) {
        if (avatarParticipant != null) { avatarParticipant.lock(task); avatarParticipant.withdraw(task); }
        reviewTaskRepository.delete(task);
    }

    public record PublishResult(
            Long skillId,
            String slug,
            SkillVersion version,
            boolean newSkill
    ) {
        public PublishResult(Long skillId, String slug, SkillVersion version) {
            this(skillId, slug, version, false);
        }
    }

    private record StagedPackageFile(
            Path path,
            String filePath,
            String storageKey,
            long size,
            String contentType,
            String sha256
    ) {}

    private final NamespaceRepository namespaceRepository;
    private final NamespaceAccessService namespaceAccessService;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SkillFileRepository skillFileRepository;
    private final ObjectStorageService objectStorageService;
    private final SkillPackageValidator skillPackageValidator;
    private final SkillMetadataParser skillMetadataParser;
    private final ComplianceMetadataService complianceMetadataService = new ComplianceMetadataService();
    private final PrePublishValidator prePublishValidator;
    private final ObjectMapper objectMapper;
    private final ReviewTaskRepository reviewTaskRepository;
    private final SecurityScanService securityScanService;
    private final SkillStorageDeletionCompensationService compensationService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public SkillPublishService(
            SkillOwnerAccessPolicy ownerAccess,
            org.springframework.beans.factory.ObjectProvider<com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService> conversionRestriction,
            NamespaceRepository namespaceRepository,
            NamespaceAccessService namespaceAccessService,
            SkillRepository skillRepository,
            SkillVersionRepository skillVersionRepository,
            SkillFileRepository skillFileRepository,
            ObjectStorageService objectStorageService,
            SkillPackageValidator skillPackageValidator,
            SkillMetadataParser skillMetadataParser,
            PrePublishValidator prePublishValidator,
            ObjectMapper objectMapper,
            ReviewTaskRepository reviewTaskRepository,
            SecurityScanService securityScanService,
            SkillStorageDeletionCompensationService compensationService,
            ApplicationEventPublisher eventPublisher,
            Clock clock) {
        this.ownerAccess = ownerAccess;
        this.conversionRestriction = conversionRestriction;
        this.namespaceRepository = namespaceRepository;
        this.namespaceAccessService = namespaceAccessService;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.skillFileRepository = skillFileRepository;
        this.objectStorageService = objectStorageService;
        this.skillPackageValidator = skillPackageValidator;
        this.skillMetadataParser = skillMetadataParser;
        this.prePublishValidator = prePublishValidator;
        this.objectMapper = objectMapper;
        this.reviewTaskRepository = reviewTaskRepository;
        this.securityScanService = securityScanService;
        this.compensationService = compensationService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    public record DryRunResult(
            boolean valid,
            List<String> errors,
            List<String> warnings,
            String resolvedSlug,
            String resolvedVersion
    ) {}

    /**
     * Validates a package without persisting anything. Used by the --dry-run CLI flow.
     *
     * <p>Warnings make the result invalid because the CLI publish flow uses
     * {@code confirmWarnings=false}, which causes real publish to reject any
     * package with warnings. Treating warnings as making the dry-run invalid
     * keeps the two flows in lockstep.
     */
    @Transactional(readOnly = true)
    public DryRunResult validateOnly(
            String namespaceSlug,
            List<PackageEntry> entries,
            String publisherId,
            SkillVisibility visibility,
            Set<String> platformRoles) {

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String resolvedSlug = null;
        String resolvedVersion = null;

        // 1. Find namespace
        var namespaceOpt = namespaceRepository.findBySlug(namespaceSlug);
        if (namespaceOpt.isEmpty()) {
            errors.add("Namespace not found: " + namespaceSlug);
            return new DryRunResult(false, errors, warnings, null, null);
        }
        Namespace namespace = namespaceOpt.get();
        if (namespace.getStatus() == NamespaceStatus.FROZEN) {
            errors.add("Namespace is frozen: " + namespaceSlug);
        }
        if (namespace.getStatus() == NamespaceStatus.ARCHIVED) {
            errors.add("Namespace is archived: " + namespaceSlug);
        }

        // 2. Check membership
        boolean isSuperAdmin = platformRoles.contains("SUPER_ADMIN");
        if (!isSuperAdmin) {
            if (!namespaceAccessService.isMember(namespace.getId(), publisherId)) {
                errors.add("Publisher is not a member of namespace: " + namespaceSlug);
            }
        }
        if (requiresSecurityScanner(visibility) && !securityScanService.isEnabled()) {
            errors.add("error.security.scanner.required");
        }

        // 3. Package validation
        ValidationResult packageValidation = skillPackageValidator.validate(entries);
        errors.addAll(packageValidation.errors());
        warnings.addAll(packageValidation.warnings());

        if (!packageValidation.passed()) {
            return new DryRunResult(false, errors, warnings, null, null);
        }

        // 4. Parse SKILL.md
        PackageEntry skillMd = entries.stream()
                .filter(e -> e.path().equals("SKILL.md"))
                .findFirst()
                .orElse(null);
        if (skillMd == null) {
            errors.add("Missing required file: SKILL.md at root");
            return new DryRunResult(false, errors, warnings, null, null);
        }

        SkillMetadata metadata;
        try {
            metadata = skillMetadataParser.parse(new String(skillMd.content(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            errors.add("Invalid SKILL.md: " + e.getMessage());
            return new DryRunResult(false, errors, warnings, null, null);
        }

        if (metadata.version() == null || metadata.version().isBlank()) {
            resolvedVersion = AUTO_VERSION_FORMATTER.format(currentTime());
        } else {
            resolvedVersion = metadata.version();
        }

        try {
            resolvedSlug = SlugValidator.slugify(metadata.name());
        } catch (Exception e) {
            errors.add("Invalid skill name for slug generation: " + e.getMessage());
            return new DryRunResult(false, errors, warnings, resolvedSlug, resolvedVersion);
        }

        // 5. Pre-publish validation (credential scan)
        PrePublishValidator.SkillPackageContext context = new PrePublishValidator.SkillPackageContext(
                entries, metadata, publisherId, namespace.getId());
        ValidationResult prePublishValidation = prePublishValidator.validate(context);
        errors.addAll(prePublishValidation.errors());
        warnings.addAll(prePublishValidation.warnings());

        // 6. Slug conflict, archived skill, and version-exists checks
        if (resolvedSlug != null && errors.isEmpty()) {
            List<Skill> existingSkills = skillRepository.findByNamespaceIdAndSlug(namespace.getId(), resolvedSlug);
            for (Skill existing : existingSkills) {
                if (publisherId.equals(existing.getOwnerId())) {
                    if (existing.getStatus() == SkillStatus.ARCHIVED) {
                        errors.add("Cannot publish to archived skill: " + resolvedSlug);
                    }
                    if (resolvedVersion != null) {
                        var existingVersion = skillVersionRepository.findBySkillIdAndVersion(existing.getId(), resolvedVersion);
                        if (existingVersion.isPresent() && existingVersion.get().getStatus() == SkillVersionStatus.PUBLISHED) {
                            errors.add("Version already published: " + resolvedVersion);
                        }
                    }
                } else {
                    boolean hasPublished = !skillVersionRepository
                            .findBySkillIdAndStatus(existing.getId(), SkillVersionStatus.PUBLISHED)
                            .isEmpty();
                    if (hasPublished) {
                        errors.add("Name conflict: slug \"" + resolvedSlug + "\" is already published by another user");
                        break;
                    }
                }
            }
        }

        // Warnings make valid=false: real publish rejects them when confirmWarnings=false,
        // which is the only mode the CLI uses today.
        boolean valid = errors.isEmpty() && warnings.isEmpty();
        return new DryRunResult(valid, errors, warnings, resolvedSlug, resolvedVersion);
    }

    /**
     * Publishes an extracted package into the target namespace.
     *
     * <p>Super administrators may auto-publish, while regular publishers
     * usually create a pending-review version.
     */
    @Transactional
    public PublishResult publishFromEntries(
            String namespaceSlug,
            List<PackageEntry> entries,
            String publisherId,
            SkillVisibility visibility,
            java.util.Set<String> platformRoles) {
        return publishFromEntries(namespaceSlug, entries, publisherId, visibility, platformRoles, false);
    }

    @Transactional
    public PublishResult publishFromEntries(
            String namespaceSlug,
            List<PackageEntry> entries,
            String publisherId,
            SkillVisibility visibility,
            java.util.Set<String> platformRoles,
            boolean confirmWarnings) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles, confirmWarnings, false, false);
    }

    @Transactional
    public PublishResult publishFromEntries(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            String displayName) {
        return publishFromEntries(namespaceSlug, entries, publisherId, visibility, platformRoles, confirmWarnings,
                displayName, null, null, false);
    }

    @Transactional
    public PublishResult publishFromEntries(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            String displayName, String shortDescription, String overview, boolean resetPresentation) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, false, false, null, null, displayName, shortDescription, overview, resetPresentation);
    }


    /**
     * Publishes into one explicitly selected record (REQ-ADDR-05).
     *
     * <p>The record must exist under the same namespace and slug, and the publisher must be allowed to
     * update it. Without an id the established rule applies: an own record is updated, otherwise a new
     * record is created unless the publication-coordinate rules refuse it.
     */
    @Transactional
    public PublishResult publishFromEntries(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            String displayName, String shortDescription, String overview, boolean resetPresentation,
            Long requestedSkillId) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, false, false, null, null, displayName, shortDescription, overview,
                resetPresentation, null, false, requestedSkillId);
    }

    /** Publishes a request carrying an explicit Token capability ceiling. */
    @Transactional
    public PublishResult publishCandidateFromEntries(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            String displayName, String shortDescription, String overview, boolean resetPresentation,
            Set<String> tokenCapabilities) {
        return publishCandidateFromEntries(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, displayName, shortDescription, overview, resetPresentation, tokenCapabilities,
                null);
    }

    /**
     * Publishes a Token request into one explicitly selected record, or by slug when no id is given.
     *
     * <p>The Token capabilities and the publisher's right to update the selected record both apply
     * (REQ-ADDR-02, REQ-ADDR-05).
     */
    @Transactional
    public PublishResult publishCandidateFromEntries(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            String displayName, String shortDescription, String overview, boolean resetPresentation,
            Set<String> tokenCapabilities, Long requestedSkillId) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, false, false, null, null, displayName, shortDescription, overview,
                resetPresentation, tokenCapabilities, false, requestedSkillId);
    }

    /** Publishes a validated GitHub package into the dedicated sync review queue. */
    @Transactional
    public PublishResult publishGithubSyncFromEntries(
            String namespaceSlug, List<PackageEntry> entries, SkillVisibility visibility,
            UUID ingestionId, String contentSha256, Long expectedSkillId, Long sourceId) {
        if (ingestionId == null || contentSha256 == null || !contentSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Validated GitHub ingestion and content digest are required");
        }
        if (visibility != SkillVisibility.PUBLIC && visibility != SkillVisibility.NAMESPACE_ONLY) {
            throw new IllegalArgumentException("GitHub sync requires a reviewable visibility");
        }
        PublishResult result = publishFromEntriesInternal(namespaceSlug, entries, "github-sync-publisher", visibility,
                Set.of(), true, false, true, null,
                new GithubSyncPublicationTarget(expectedSkillId, ingestionId, contentSha256, sourceId), null);
        // The publication repository assigns the revision with JDBC in the same transaction.
        // Flush pending JPA updates (including SCANNING) first so they cannot overwrite it.
        skillVersionRepository.flush();
        return result;
    }

    /**
     * Publishes one package that was explicitly bound by a confirmed Suite Bundle plan.
     *
     * <p>Unlike the interactive single-Skill path, this entry point never withdraws a pending
     * review and never replaces an existing unpublished version. The expected identity is checked
     * again in the write transaction so a stale Bundle plan cannot target a different Skill or
     * version after confirmation.
     */
    @Transactional
    public PublishResult publishBundleMemberFromEntries(
            String namespaceSlug,
            Long expectedSkillId,
            String expectedSkillSlug,
            String expectedVersion,
            List<PackageEntry> entries,
            Map<String, String> stagedSha256,
            String publisherId,
            SkillVisibility visibility,
            Map<Long, NamespaceRole> userNamespaceRoles,
            Set<String> platformRoles,
            boolean confirmWarnings
    ) {
        return publishBundleMemberFromEntries(namespaceSlug, expectedSkillId, expectedSkillSlug,
                expectedVersion, entries, stagedSha256, publisherId, visibility, userNamespaceRoles,
                platformRoles, confirmWarnings, null);
    }

    @Transactional
    public PublishResult publishBundleMemberFromEntries(
            String namespaceSlug, Long expectedSkillId, String expectedSkillSlug, String expectedVersion,
            List<PackageEntry> entries, Map<String, String> stagedSha256, String publisherId,
            SkillVisibility visibility, Map<Long, NamespaceRole> userNamespaceRoles,
            Set<String> platformRoles, boolean confirmWarnings, Set<String> tokenCapabilities) {
        BundlePublicationTarget target = new BundlePublicationTarget(
                expectedSkillId, expectedSkillSlug, expectedVersion,
                userNamespaceRoles == null ? Map.of() : Map.copyOf(userNamespaceRoles),
                stagedSha256 == null ? Map.of() : Map.copyOf(stagedSha256));
        return publishFromEntriesInternal(
                namespaceSlug, entries, publisherId, visibility,
                platformRoles == null ? Set.of() : platformRoles,
                confirmWarnings, false, false, target, null, null, null, null, false, tokenCapabilities);
    }

    /**
     * Rebuilds a new version from an already published version by copying its
     * stored files and rewriting the embedded metadata version field.
     */
    @Transactional
    public PublishResult rereleasePublishedVersion(
            Long skillId,
            String sourceVersion,
            String targetVersion,
            String publisherId,
            Map<Long, NamespaceRole> userNamespaceRoles,
            boolean confirmWarnings) {
        return rereleasePublishedVersion(skillId, sourceVersion, targetVersion, publisherId, userNamespaceRoles, confirmWarnings, java.util.Set.of());
    }

    @Transactional
    public PublishResult rereleasePublishedVersion(
            Long skillId,
            String sourceVersion,
            String targetVersion,
            String publisherId,
            Map<Long, NamespaceRole> userNamespaceRoles,
            boolean confirmWarnings, java.util.Set<String> platformRoles) {
        return rereleasePublishedVersion(skillId, sourceVersion, targetVersion, publisherId,
                userNamespaceRoles, confirmWarnings, platformRoles, null);
    }

    @Transactional
    public PublishResult rereleasePublishedVersion(
            Long skillId, String sourceVersion, String targetVersion, String publisherId,
            Map<Long, NamespaceRole> userNamespaceRoles, boolean confirmWarnings,
            Set<String> platformRoles, Set<String> tokenCapabilities) {
        Skill skill = skillRepository.findById(skillId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillId));
        if (skill.isGithubSyncManaged()) {
            throw new DomainBadRequestException("review.submit.githubSyncManaged", skillId);
        }
        assertCanManageLifecycle(skill, publisherId, userNamespaceRoles, platformRoles);

        SkillVersion publishedVersion = skillVersionRepository.findBySkillIdAndVersion(skillId, sourceVersion)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.version.notFound", sourceVersion));
        if (publishedVersion.getGithubSyncIngestionId() != null) {
            throw new DomainBadRequestException("review.submit.githubSyncManaged", publishedVersion.getId());
        }
        if (publishedVersion.getStatus() != SkillVersionStatus.PUBLISHED) {
            throw new DomainBadRequestException("error.skill.version.notPublished", sourceVersion);
        }
        if (skillVersionRepository.findBySkillIdAndVersion(skillId, targetVersion).isPresent()) {
            throw new DomainBadRequestException("error.skill.version.exists", targetVersion);
        }

        List<PackageEntry> entries = rebuildEntriesForRerelease(skillId, publishedVersion.getId(), targetVersion);

        // Rerelease follows the same visibility-based workflow as normal publish:
        // - PRIVATE skills go to UPLOADED status
        // - PUBLIC/NAMESPACE_ONLY skills go to PENDING_REVIEW (or UPLOADED after scan)
        return publishFromEntriesInternal(
                resolveNamespaceSlug(skill.getNamespaceId()),
                entries,
                publisherId,
                skill.getVisibility(),
                Set.of(),
                confirmWarnings,  // confirmWarnings: honour caller's choice for rerelease
                false,  // forceAutoPublish=false: respect visibility rules
                true,
                null,
                null,
                displayNameOverrideForRerelease(publishedVersion),
                presentationOverrideForRerelease(publishedVersion, "shortDescriptionOverride"),
                presentationOverrideForRerelease(publishedVersion, "overviewOverride"),
                presentationOverrideForRerelease(publishedVersion, "shortDescriptionOverride") == null
                        && presentationOverrideForRerelease(publishedVersion, "overviewOverride") == null,
                tokenCapabilities, true, null
        );
    }

    private boolean hasPackagePresentation(SkillMetadata metadata) {
        if (metadata.frontmatter() == null || !(metadata.frontmatter().get("metadata") instanceof Map<?, ?> values)) {
            return false;
        }
        return values.get("short-description") instanceof String shortText && !shortText.isBlank()
                || values.get("overview") instanceof String overviewText && !overviewText.isBlank();
    }

    private String presentationOverrideForRerelease(SkillVersion source, String field) {
        if (source.getParsedMetadataJson() == null) return null;
        try {
            return objectMapper.readTree(source.getParsedMetadataJson()).path(field).textValue();
        } catch (java.io.IOException ignored) {
            return null;
        }
    }

    private String displayNameOverrideForRerelease(SkillVersion source) {
        if (source.getParsedMetadataJson() == null) {
            return null;
        }
        try {
            String override = objectMapper.readTree(source.getParsedMetadataJson()).path("displayNameOverride").textValue();
            return override != null && override.strip().length() <= 200 ? override : null;
        } catch (java.io.IOException ignored) {
            return null;
        }
    }

    private PublishResult publishFromEntriesInternal(
            String namespaceSlug,
            List<PackageEntry> entries,
            String publisherId,
            SkillVisibility visibility,
            Set<String> platformRoles,
            boolean confirmWarnings,
            boolean forceAutoPublish,
            boolean bypassMembershipCheck) {
        return publishFromEntriesInternal(
                namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, forceAutoPublish, bypassMembershipCheck, null);
    }

    private PublishResult publishFromEntriesInternal(
            String namespaceSlug,
            List<PackageEntry> entries,
            String publisherId,
            SkillVisibility visibility,
            Set<String> platformRoles,
            boolean confirmWarnings,
            boolean forceAutoPublish,
            boolean bypassMembershipCheck,
            BundlePublicationTarget bundleTarget) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, forceAutoPublish, bypassMembershipCheck, bundleTarget, null, null);
    }

    private PublishResult publishFromEntriesInternal(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            boolean forceAutoPublish, boolean bypassMembershipCheck,
            BundlePublicationTarget bundleTarget, GithubSyncPublicationTarget syncTarget, String displayName) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, forceAutoPublish, bypassMembershipCheck, bundleTarget, syncTarget, displayName,
                null, null, false);
    }

    private PublishResult publishFromEntriesInternal(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            boolean forceAutoPublish, boolean bypassMembershipCheck,
            BundlePublicationTarget bundleTarget, GithubSyncPublicationTarget syncTarget, String displayName,
            String shortDescription, String overview, boolean resetPresentation) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, forceAutoPublish, bypassMembershipCheck, bundleTarget, syncTarget,
                displayName, shortDescription, overview, resetPresentation, null);
    }

    private PublishResult publishFromEntriesInternal(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            boolean forceAutoPublish, boolean bypassMembershipCheck,
            BundlePublicationTarget bundleTarget, GithubSyncPublicationTarget syncTarget, String displayName,
            String shortDescription, String overview, boolean resetPresentation, Set<String> tokenCapabilities) {
        return publishFromEntriesInternal(namespaceSlug, entries, publisherId, visibility, platformRoles,
                confirmWarnings, forceAutoPublish, bypassMembershipCheck, bundleTarget, syncTarget,
                displayName, shortDescription, overview, resetPresentation, tokenCapabilities, false, null);
    }

    private PublishResult publishFromEntriesInternal(
            String namespaceSlug, List<PackageEntry> entries, String publisherId,
            SkillVisibility visibility, Set<String> platformRoles, boolean confirmWarnings,
            boolean forceAutoPublish, boolean bypassMembershipCheck,
            BundlePublicationTarget bundleTarget, GithubSyncPublicationTarget syncTarget, String displayName,
            String shortDescription, String overview, boolean resetPresentation,
            Set<String> tokenCapabilities, boolean rerelease, Long requestedSkillId) {

        // 1. Find namespace by slug
        Namespace namespace = namespaceRepository.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", namespaceSlug));
        assertNamespaceWritable(namespace);
        if (syncTarget != null && namespace.getType() != NamespaceType.CATALOG
                && namespace.getType() != NamespaceType.TEAM) {
            throw new DomainBadRequestException("error.skill.publish.githubSync.namespaceInvalid");
        }
        if (syncTarget != null
                && namespace.getType() == NamespaceType.CATALOG
                && visibility != SkillVisibility.PUBLIC) {
            throw new DomainBadRequestException("error.skill.publish.githubSync.namespaceInvalid");
        }

        boolean isSuperAdmin = platformRoles.contains("SUPER_ADMIN");

        // 2. Check publisher is member unless SUPER_ADMIN short-circuits permission checks
        if (!isSuperAdmin && !bypassMembershipCheck) {
            if (!namespaceAccessService.isMember(namespace.getId(), publisherId)) {
                throw new DomainBadRequestException(
                        "error.skill.publish.publisher.notMember", namespaceSlug);
            }
        }

        // 3. Validate package
        ValidationResult packageValidation = skillPackageValidator.validate(entries);
        if (!packageValidation.passed()) {
            throw new DomainBadRequestException(
                    "error.skill.publish.package.invalid",
                    String.join(", ", packageValidation.errors()));
        }

        // 4. Parse SKILL.md
        PackageEntry skillMd = entries.stream()
                .filter(e -> e.path().equals("SKILL.md"))
                .findFirst()
                .orElseThrow(() -> new DomainBadRequestException("error.skill.publish.skillMd.notFound"));

        String skillMdContent = new String(skillMd.content());
        SkillMetadata metadata = skillMetadataParser.parse(skillMdContent).withDisplayNameOverride(displayName);
        metadata = metadata.withPresentation(resetPresentation ? null : shortDescription,
                resetPresentation ? null : overview, null, skillMetadataParser.getMaxOverviewLength());
        String upstreamVersion = syncTarget == null ? null : metadata.version();
        if (syncTarget != null) {
            // A reverted upstream package is a new review target after an intervening update.
            // The ingestion suffix keeps that version distinct without using the commit as identity.
            String syncVersion = "0.0.0-g" + syncTarget.contentSha256().substring(0, 40)
                    + "-" + syncTarget.ingestionId().toString().replace("-", "").substring(0, 16);
            metadata = new SkillMetadata(metadata.name(), metadata.description(), syncVersion,
                    metadata.body(), metadata.frontmatter(), metadata.displayNameOverride(),
                    metadata.shortDescriptionOverride(), metadata.overviewOverride(), null);
        } else if (metadata.version() == null || metadata.version().isBlank()) {
            String autoVersion = AUTO_VERSION_FORMATTER.format(currentTime());
            metadata = new SkillMetadata(metadata.name(), metadata.description(), autoVersion,
                    metadata.body(), metadata.frontmatter(), metadata.displayNameOverride(),
                    metadata.shortDescriptionOverride(), metadata.overviewOverride(), null);
        }
        String skillSlug = SlugValidator.slugify(metadata.name());
        if (bundleTarget != null
                && (!bundleTarget.expectedSkillSlug().equals(skillSlug)
                || !bundleTarget.expectedVersion().equals(metadata.version()))) {
            throw bundleStateChanged();
        }
        if (bundleTarget != null && !bundleTarget.stagedSha256().keySet().equals(
                entries.stream().map(PackageEntry::path).collect(Collectors.toSet()))) {
            throw bundleStateChanged();
        }

        // 5. Run PrePublishValidator
        PrePublishValidator.SkillPackageContext context = new PrePublishValidator.SkillPackageContext(
                entries, metadata, publisherId, namespace.getId());
        ValidationResult prePublishValidation = prePublishValidator.validate(context);
        if (!prePublishValidation.passed()) {
            throw new DomainBadRequestException(
                    "error.skill.publish.precheck.failed",
                    String.join(", ", prePublishValidation.errors()));
        }
        List<String> publishWarnings = new ArrayList<>(packageValidation.warnings());
        publishWarnings.addAll(prePublishValidation.warnings());
        if (!confirmWarnings && !publishWarnings.isEmpty()) {
            throw new DomainBadRequestException(
                    "error.skill.publish.precheck.confirmRequired",
                    formatValidationMessages(publishWarnings));
        }
        if (!rerelease && requiresSecurityScanner(visibility) && !securityScanService.isEnabled()) {
            throw new DomainBadRequestException("error.security.scanner.required");
        }

        // 6. Find or create Skill record (with owner isolation)
        List<Skill> existingSkills = skillRepository.findByNamespaceIdAndSlug(namespace.getId(), skillSlug);
        Long selectedSkillId = null;
        boolean updatesPublishedRecord = false;
        if (requestedSkillId != null) {
            // A record the publisher may not update fails like a missing one, so an id confirms
            // nothing about records the caller cannot use (REQ-ADDR-02).
            Skill requested = existingSkills.stream()
                    .filter(existing -> Objects.equals(existing.getId(), requestedSkillId))
                    .filter(existing -> isResponsiblePublisher(existing, publisherId))
                    .findFirst()
                    .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillSlug));
            selectedSkillId = requested.getId();
            // Updating a record that already holds a published version, without changing its
            // visibility, claims no new publication coordinate, so other same-slug records do not
            // block it (REQ-ADDR-01, REQ-ADDR-05).
            updatesPublishedRecord = requested.getVisibility() == visibility
                    && !skillVersionRepository.findBySkillIdAndStatus(
                            requested.getId(), SkillVersionStatus.PUBLISHED).isEmpty();
        }
        List<Skill> publishedWithoutPersonalRecord = new ArrayList<>();
        DomainBadRequestException slugOnlyConflict = null;
        boolean exactBoundSkill = syncTarget != null && syncTarget.expectedSkillId() != null
                && existingSkills.stream().anyMatch(existing ->
                        Objects.equals(existing.getId(), syncTarget.expectedSkillId()));
        if (syncTarget != null) {
            if ((!existingSkills.isEmpty() && !exactBoundSkill)
                    || (syncTarget.expectedSkillId() != null && !exactBoundSkill)) {
                throw new DomainBadRequestException("error.skill.publish.githubSync.slugConflict", skillSlug);
            }
        }

        // Check if any other owner's skill has published versions
        // Only PUBLISHED status blocks same-name publishing (UPLOADED/PENDING_REVIEW allowed)
        for (Skill existing : existingSkills) {
            if (syncTarget == null && existing.isGithubSyncManaged()) {
                throw new DomainBadRequestException(
                        "error.skill.publish.githubSync.slugConflict", skillSlug);
            }
            boolean isBoundTarget = (bundleTarget != null
                    && Objects.equals(existing.getId(), bundleTarget.expectedSkillId()))
                    || (syncTarget != null
                    && Objects.equals(existing.getId(), syncTarget.expectedSkillId()));
            if (syncTarget != null && exactBoundSkill && !isBoundTarget) {
                continue;
            }
            if (Objects.equals(existing.getId(), selectedSkillId)) {
                continue;
            }
            if (!publisherId.equals(existing.getOwnerId()) && !isBoundTarget) {
                if ("github-sync-publisher".equals(existing.getOwnerId())) {
                    throw new DomainBadRequestException(
                            "error.skill.publish.githubSync.slugConflict", skillSlug);
                }
                boolean hasPublished = !skillVersionRepository
                        .findBySkillIdAndStatus(existing.getId(), SkillVersionStatus.PUBLISHED)
                        .isEmpty();
                if (hasPublished) {
                    if (updatesPublishedRecord) {
                        continue;
                    }
                    if (requestedSkillId == null && isResponsiblePublisher(existing, publisherId)) {
                        // A namespace-owned record the caller now maintains: a slug-only upload cannot
                        // choose between it and any personal record, so it asks for an explicit id.
                        publishedWithoutPersonalRecord.add(existing);
                        continue;
                    }
                    // Distinguish between PRIVATE and PUBLIC/NAMESPACE_ONLY conflicts
                    DomainBadRequestException conflict = existing.getVisibility() == SkillVisibility.PRIVATE
                            ? new DomainBadRequestException("error.skill.publish.nameConflict.private", skillSlug)
                            : new DomainBadRequestException("error.skill.publish.nameConflict", skillSlug);
                    if (requestedSkillId != null) {
                        throw conflict;
                    }
                    // A slug-only upload may still be meant for a record the caller maintains; that
                    // case asks for a selection below, otherwise this conflict stands.
                    if (slugOnlyConflict == null) {
                        slugOnlyConflict = conflict;
                    }
                }
            }
        }

        if (requestedSkillId == null
                && !publishedWithoutPersonalRecord.isEmpty()
                && skillRepository.findByNamespaceIdAndSlugAndOwnerId(namespace.getId(), skillSlug, publisherId).isEmpty()) {
            throw new SkillSelectionRequiredException(skillSlug, publishedWithoutPersonalRecord);
        }
        if (slugOnlyConflict != null) {
            throw slugOnlyConflict;
        }

        Skill skill;
        boolean newSkill = false;
        if (syncTarget != null && syncTarget.expectedSkillId() != null) {
            skill = existingSkills.stream()
                    .filter(existing -> Objects.equals(existing.getId(), syncTarget.expectedSkillId()))
                    .findFirst().orElseThrow();
        } else if (bundleTarget == null) {
            if (requestedSkillId != null) {
                // An explicitly selected record is updated or refused; a wrong id never falls back to
                // creating a new record (REQ-ADDR-05).
                skill = existingSkills.stream()
                        .filter(existing -> Objects.equals(existing.getId(), requestedSkillId))
                        .findFirst()
                        .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillSlug));
            } else {
                var owned = skillRepository.findByNamespaceIdAndSlugAndOwnerId(
                        namespace.getId(), skillSlug, publisherId);
                if (owned.isPresent()) {
                    skill = owned.get();
                } else {
                    skill = createSkill(namespace, skillSlug, publisherId, visibility);
                    newSkill = true;
                }
            }
        } else {
            skill = resolveBundleTargetSkill(namespace, existingSkills, publisherId, visibility,
                    platformRoles, bundleTarget);
            newSkill = bundleTarget.expectedSkillId() == null;
        }

        if (!newSkill && skill.getVisibility() != visibility) {
            SkillTokenCapabilityPolicy.require(tokenCapabilities, SkillTokenCapabilityPolicy.MANAGE);
        }

        if (!newSkill && skill.getLatestVersionId() != null && !resetPresentation
                && shortDescription == null && overview == null && !hasPackagePresentation(metadata)) {
            SkillVersion published = skillVersionRepository.findBySkillIdAndStatus(
                            skill.getId(), SkillVersionStatus.PUBLISHED).stream()
                    .max(java.util.Comparator.comparing(SkillVersion::getPublishedAt,
                                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                            .thenComparing(SkillVersion::getCreatedAt,
                                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                            .thenComparing(SkillVersion::getId,
                                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                    .orElse(null);
            if (published != null && published.getParsedMetadataJson() != null) {
                try {
                    SkillMetadata previous = objectMapper.readerFor(SkillMetadata.class)
                            .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                            .readValue(published.getParsedMetadataJson());
                    if (previous.shortDescriptionOverride() != null || previous.overviewOverride() != null) {
                        metadata = metadata.withPresentation(previous.shortDescriptionOverride(),
                                previous.overviewOverride(), published.getVersion(),
                                skillMetadataParser.getMaxOverviewLength());
                    }
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("Failed to deserialize published skill metadata", e);
                }
            }
        }

        if (visibilityService != null) {
            Skill locked = visibilityService.lockedSkill(skill.getId());
            if (tokenCapabilities != null && !newSkill && locked != null && locked.getVisibility() != visibility) {
                SkillTokenCapabilityPolicy.require(tokenCapabilities, SkillTokenCapabilityPolicy.MANAGE);
            }
            if (rerelease && locked != null) {
                // Rerelease carries current visibility; it never requests a visibility change.
                visibility = locked.getVisibility();
                if (requiresSecurityScanner(visibility) && !securityScanService.isEnabled()) {
                    throw new DomainBadRequestException("error.security.scanner.required");
                }
            }
            visibilityService.assertNoPendingVisibility(skill.getId());
        }
        if (skill.isHidden() || skill.getStatus() == SkillStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.skill.publish.archived", skillSlug);
        }

        // 6c. Auto-withdraw pending review versions
        // When publishing a new version, existing PENDING_REVIEW versions are withdrawn to UPLOADED status
        List<SkillVersion> pendingVersions = skillVersionRepository
                .findBySkillIdAndStatus(skill.getId(), SkillVersionStatus.PENDING_REVIEW);
        if (bundleTarget != null && !pendingVersions.isEmpty()) {
            throw bundleStateChanged();
        }
        if (syncTarget != null) {
            for (ReviewTask task : reviewTaskRepository.findBySkillIdAndStatus(
                    skill.getId(), ReviewTaskStatus.PENDING)) {
                if (task.getGithubSyncIngestionId() == null) {
                    throw new DomainBadRequestException(
                            "error.skill.publish.githubSync.pendingUserReview", skillSlug);
                }
                int updated = reviewTaskRepository.updateStatusWithVersion(
                        task.getId(), ReviewTaskStatus.SUPERSEDED,
                        publisherId, "Newer GitHub content received", task.getVersion());
                if (updated != 1) {
                    throw new DomainBadRequestException(
                            "error.skill.publish.concurrentConflict", skillSlug);
                }
                SkillVersion previous = skillVersionRepository.findById(task.getSkillVersionId())
                        .orElseThrow(() -> new IllegalStateException("Sync review has no Skill version"));
                if (previous.getStatus() == SkillVersionStatus.PENDING_REVIEW
                        || previous.getStatus() == SkillVersionStatus.SCANNING) {
                    previous.setStatus(SkillVersionStatus.UPLOADED);
                    skillVersionRepository.save(previous);
                }
            }
        } else if (bundleTarget == null) {
            for (SkillVersion pending : pendingVersions) {
                reviewTaskRepository.findBySkillVersionIdAndStatus(pending.getId(), ReviewTaskStatus.PENDING)
                        .ifPresent(this::withdrawTask);
                pending.setStatus(SkillVersionStatus.UPLOADED);
                skillVersionRepository.save(pending);
            }
        }

        // 7. Check version doesn't already exist
        java.util.Optional<SkillVersion> existingVersion = skillVersionRepository.findBySkillIdAndVersion(skill.getId(), metadata.version());
        if (existingVersion.isPresent()) {
            if (syncTarget != null) {
                throw new DomainBadRequestException("error.skill.publish.githubSync.versionExists", skillSlug);
            }
            if (bundleTarget != null) {
                throw bundleStateChanged();
            }
            SkillVersion matchedVersion = existingVersion.get();
            if (matchedVersion.getStatus() == SkillVersionStatus.PUBLISHED) {
                throw new DomainBadRequestException("error.skill.version.exists", metadata.version());
            }
            deleteReplaceableVersionArtifacts(skill, matchedVersion, namespaceSlug);
        }

        // 8. Create SkillVersion
        SkillVersion version = new SkillVersion(skill.getId(), metadata.version(), publisherId);
        version.setRequestedVisibility(visibility);
        if (syncTarget != null) {
            version.setGithubSyncIngestionId(syncTarget.ingestionId());
        }
        boolean autoPublish = tokenCapabilities == null && (forceAutoPublish || isSuperAdmin);
        if (autoPublish) {
            version.setStatus(SkillVersionStatus.PUBLISHED);
            version.setPublishedAt(currentTime());
        } else if (visibility == SkillVisibility.PRIVATE) {
            // PRIVATE skill goes to UPLOADED status, no review task created
            version.setStatus(SkillVersionStatus.UPLOADED);
            version.setPublishedAt(currentTime());
        } else {
            version.setStatus(SkillVersionStatus.PENDING_REVIEW);
        }

        ComplianceSnapshot complianceSnapshot = complianceMetadataService.buildSnapshot(metadata.frontmatter(), entries);

        // Store metadata as JSON
        try {
            String metadataJson = objectMapper.writeValueAsString(
                    buildParsedMetadata(metadata, complianceSnapshot, syncTarget, upstreamVersion));
            version.setParsedMetadataJson(metadataJson);
            version.setManifestJson(objectMapper.writeValueAsString(buildManifest(entries)));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize metadata", e);
        }

        try {
            version = skillVersionRepository.save(version);
            // Detect the version-coordinate race before object storage writes begin.
            skillVersionRepository.flush();
        } catch (DataIntegrityViolationException ex) {
            // A concurrent publish inserted the same (skillId, version) coordinate first and won the
            // unique-constraint race. Surface a deterministic business conflict rather than an HTTP 500.
            throw new DomainBadRequestException("error.skill.publish.concurrentConflict", skillSlug);
        }

        // 9. Upload each file to storage and compute SHA-256
        List<SkillFile> skillFiles = new ArrayList<>();
        List<String> uploadedKeys = new ArrayList<>();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int result) {
                    if (result != STATUS_COMMITTED && !uploadedKeys.isEmpty()) {
                        try {
                            objectStorageService.deleteObjects(List.copyOf(uploadedKeys));
                        } catch (RuntimeException failure) {
                            // Keys contain fresh version IDs only. A failed cleanup must never expose provider secrets.
                            try {
                                compensationService.recordRollbackFailure(namespaceSlug, skill.getSlug(),
                                        List.copyOf(uploadedKeys), failure.getClass().getSimpleName());
                            } catch (RuntimeException compensationFailure) {
                                log.warn("Failed to record rolled-back publication cleanup, failureType={}",
                                        compensationFailure.getClass().getSimpleName());
                            }
                            log.warn("Failed to clean rolled-back publication objects, failureType={}",
                                    failure.getClass().getSimpleName());
                        }
                    }
                }
            });
        }
        long totalSize = 0;

        Path bundleZip = null;
        List<StagedPackageFile> stagedFiles = new ArrayList<>();
        List<Path> temporaryEntryFiles = new ArrayList<>();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            HexFormat hexFormat = HexFormat.of();
            bundleZip = Files.createTempFile("skillhub-package-", ".zip");
            try (OutputStream bundleOutput = Files.newOutputStream(bundleZip);
                 ZipOutputStream zipOutput = new ZipOutputStream(bundleOutput)) {
                for (PackageEntry entry : entries) {
                    String storageKey = String.format(
                            "skills/%d/%d/%s", skill.getId(), version.getId(), entry.path());
                    Path stagedFile = Files.createTempFile("skillhub-package-entry-", ".tmp");
                    temporaryEntryFiles.add(stagedFile);
                    ZipEntry zipEntry = new ZipEntry(entry.path());
                    zipOutput.putNextEntry(zipEntry);
                    long actualSize = 0;
                    digest.reset();
                    try (InputStream input = entry.openStream();
                         OutputStream stagedOutput = Files.newOutputStream(stagedFile)) {
                        byte[] buffer = new byte[64 * 1024];
                        int read;
                        while ((read = input.read(buffer)) != -1) {
                            stagedOutput.write(buffer, 0, read);
                            zipOutput.write(buffer, 0, read);
                            digest.update(buffer, 0, read);
                            actualSize += read;
                        }
                    }
                    zipOutput.closeEntry();
                    if (actualSize != entry.size()) {
                        throw new DomainBadRequestException(
                                "error.suite.bundle.member.stateChanged");
                    }
                    String sha256 = hexFormat.formatHex(digest.digest());
                    String expectedSha256 = bundleTarget == null
                            ? null
                            : bundleTarget.stagedSha256().get(entry.path());
                    if (expectedSha256 != null && !expectedSha256.equalsIgnoreCase(sha256)) {
                        throw new DomainBadRequestException(
                                "error.suite.bundle.member.stateChanged");
                    }
                    stagedFiles.add(new StagedPackageFile(
                            stagedFile, entry.path(), storageKey, actualSize, entry.contentType(), sha256));
                }
                zipOutput.finish();
            }
            for (StagedPackageFile staged : stagedFiles) {
                uploadedKeys.add(staged.storageKey());
                try (InputStream stagedInput = Files.newInputStream(staged.path())) {
                    objectStorageService.putObject(
                            staged.storageKey(), stagedInput, staged.size(), staged.contentType());
                }
                skillFiles.add(new SkillFile(
                        version.getId(), staged.filePath(), staged.size(),
                        staged.contentType(), staged.sha256(), staged.storageKey()));
                totalSize += staged.size();
            }
            String bundleKey = String.format("packages/%d/%d/bundle.zip", skill.getId(), version.getId());
            long bundleSize = Files.size(bundleZip);
            uploadedKeys.add(bundleKey);
            try (InputStream bundleInput = Files.newInputStream(bundleZip)) {
                objectStorageService.putObject(
                        bundleKey, bundleInput, bundleSize, "application/zip");
            }
        } catch (LocalizedDomainException exception) {
            throw exception;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to process files", e);
        } finally {
            temporaryEntryFiles.forEach(this::deleteTemporaryFile);
            deleteTemporaryFile(bundleZip);
        }

        // 10. Save SkillFile records
        skillFileRepository.saveAll(skillFiles);

        // 11. Update version stats
        version.setFileCount(skillFiles.size());
        version.setTotalSize(totalSize);
        version.setBundleReady(true);
        version.setDownloadReady(!skillFiles.isEmpty());
        skillVersionRepository.save(version);

        // Create review task for PUBLIC/NAMESPACE_ONLY (not PRIVATE)
        if (!autoPublish && visibility != SkillVisibility.PRIVATE) {
            ReviewTask reviewTask = syncTarget == null
                    ? new ReviewTask(version.getId(), skill.getId(), namespace.getId(),
                            version.getVersion(), publisherId)
                    : ReviewTask.forGithubSyncSkillVersion(version.getId(), skill.getId(),
                            namespace.getId(), version.getVersion(), publisherId,
                            syncTarget.ingestionId());
            reviewTask.captureOwnershipRevision(skill.getOwnershipRevision());
            // Only ordinary single-Skill submissions may capture team-only automatic eligibility.
            // Privileged direct publish, GitHub sync and Bundle orchestration keep their own rules.
            boolean maySubmit = tokenCapabilities == null
                    || tokenCapabilities.contains(SkillTokenCapabilityPolicy.SUBMIT);
            Optional<UUID> autoPublicationGrant = Optional.empty();
            if (syncTarget != null && githubSyncAutoPublicationPolicy != null) {
                UUID githubGrant = githubSyncAutoPublicationPolicy.grantForSubmission(
                        syncTarget.sourceId(), skill, newSkill, visibility);
                autoPublicationGrant = Optional.ofNullable(githubGrant);
            } else if (syncTarget == null && bundleTarget == null && teamAutoPublicationPolicy != null) {
                autoPublicationGrant = teamAutoPublicationPolicy.grantForSubmission(
                        namespace, skill, newSkill, visibility, publisherId, maySubmit);
            }
            autoPublicationGrant.ifPresent(grantId -> reviewTask.captureAutoPublicationEligibility(grantId, maySubmit));
            ReviewTask savedReviewTask = reviewTaskRepository.save(reviewTask);
            // Eligible tasks announce themselves to reviewers only if they fall back to normal review.
            if (autoPublicationGrant.isEmpty()) {
                eventPublisher.publishEvent(new ReviewSubmittedEvent(
                        savedReviewTask.getId(),
                        skill.getId(),
                        version.getId(),
                        savedReviewTask.getSubmittedBy(),
                        savedReviewTask.getNamespaceId()
                ));
            }
        }

        // Trigger security scan for all versions (including auto-publish)
        if (securityScanService.isEnabled()) {
            securityScanService.triggerScan(version.getId(), entries, publisherId);
        }

        // 12. Update skill metadata and move the published pointer for auto-publish flows
        // A pending update must not replace the currently published title or summary.
        if (autoPublish || visibility == SkillVisibility.PRIVATE || skill.getLatestVersionId() == null) {
            skill.setDisplayName(metadata.displayName());
            skill.setSummary(metadata.shortDescription());
        }
        if (syncTarget != null) {
            skill.assignGithubSyncOwnership(publisherId);
        }
        if (autoPublish || visibility == SkillVisibility.PRIVATE) {
            // Update latestVersionId for autoPublish or PRIVATE skill (UPLOADED status)
            skill.setLatestVersionId(version.getId());
            skill.setVisibility(visibility);
        }
        skill.setUpdatedBy(publisherId);
        skillRepository.save(skill);

        if (autoPublish) {
            eventPublisher.publishEvent(new SkillPublishedEvent(skill.getId(), version.getId(), publisherId,
                    BusinessEventSnapshot.capture(skill, publisherId,
                            forceAutoPublish ? "system" : "user", "auto_publish")));
        }

        // 13. Return identifiers for the created version
        return new PublishResult(skill.getId(), skill.getSlug(), version, newSkill);
    }

    private Skill resolveBundleTargetSkill(
            Namespace namespace,
            List<Skill> coordinateSkills,
            String publisherId,
            SkillVisibility visibility,
            Set<String> platformRoles,
            BundlePublicationTarget target
    ) {
        if (target.expectedSkillId() == null) {
            if (!coordinateSkills.isEmpty()) {
                throw bundleStateChanged();
            }
            return createSkill(namespace, target.expectedSkillSlug(), publisherId, visibility);
        }
        Skill skill = coordinateSkills.stream()
                .filter(candidate -> Objects.equals(candidate.getId(), target.expectedSkillId()))
                .findFirst()
                .orElseThrow(this::bundleStateChanged);
        if (!Objects.equals(skill.getNamespaceId(), namespace.getId())
                || !skill.getSlug().equals(target.expectedSkillSlug())
                || skill.getVisibility() != visibility) {
            throw bundleStateChanged();
        }
        assertCanManageLifecycle(skill, publisherId, target.userNamespaceRoles(), platformRoles);
        return skill;
    }

    private Skill createSkill(
            Namespace namespace,
            String skillSlug,
            String publisherId,
            SkillVisibility visibility
    ) {
        Skill newSkill = new Skill(namespace.getId(), skillSlug, publisherId, visibility);
        newSkill.setCreatedBy(publisherId);
        try {
            Skill savedSkill = skillRepository.save(newSkill);
            // save() may defer the unique-constraint check until transaction commit.
            skillRepository.flush();
            return savedSkill;
        } catch (DataIntegrityViolationException ex) {
            throw new DomainBadRequestException("error.skill.publish.concurrentConflict", skillSlug);
        }
    }

    private DomainBadRequestException bundleStateChanged() {
        return new DomainBadRequestException("error.suite.bundle.member.stateChanged");
    }

    private void deleteReplaceableVersionArtifacts(Skill skill, SkillVersion version, String namespaceSlug) {
        if (!REPLACEABLE_VERSION_STATUSES.contains(version.getStatus())) {
            throw new DomainBadRequestException("error.skill.version.exists", version.getVersion());
        }

        // PostgreSQL prevents deleting a skill_version while skill.latest_version_id still references it.
        if (version.getId().equals(skill.getLatestVersionId())) {
            skill.setLatestVersionId(null);
            skillRepository.save(skill);
            skillRepository.flush();
        }

        // A replaceable version may still have one obsolete pending task, but settled attempts are
        // durable governance history. The database detaches those settled attempts from the
        // replaced version while retaining their skill/version snapshot.
        reviewTaskRepository.findBySkillVersionIdAndStatus(version.getId(), ReviewTaskStatus.PENDING)
                .ifPresent(this::withdrawTask);

        List<SkillFile> files = skillFileRepository.findByVersionId(version.getId());
        List<String> storageKeys = new ArrayList<>();
        files.stream()
                .map(SkillFile::getStorageKey)
                .filter(key -> key != null && !key.isBlank())
                .forEach(storageKeys::add);
        storageKeys.add(buildBundleStorageKey(skill.getId(), version.getId()));
        deleteStorageAfterCommit(skill, namespaceSlug, storageKeys);
        skillFileRepository.deleteByVersionId(version.getId());
        securityScanService.softDeleteByVersionId(version.getId());
        skillVersionRepository.delete(version);
        skillVersionRepository.flush();
    }

    private boolean requiresSecurityScanner(SkillVisibility visibility) {
        return visibility == SkillVisibility.PUBLIC || visibility == SkillVisibility.NAMESPACE_ONLY;
    }

    private String resolveNamespaceSlug(Long namespaceId) {
        return namespaceRepository.findById(namespaceId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.notFound", namespaceId))
                .getSlug();
    }

    private void deleteStorageAfterCommit(Skill skill, String namespaceSlug, List<String> storageKeys) {
        if (storageKeys.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteStorageWithCompensation(skill, namespaceSlug, storageKeys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteStorageWithCompensation(skill, namespaceSlug, storageKeys);
            }
        });
    }

    private void deleteStorageWithCompensation(Skill skill, String namespaceSlug, List<String> storageKeys) {
        try {
            objectStorageService.deleteObjects(storageKeys);
        } catch (RuntimeException ex) {
            compensationService.recordFailure(
                    skill.getId(),
                    namespaceSlug,
                    skill.getSlug(),
                    storageKeys,
                    ex.getMessage()
            );
            log.error("Failed to delete replaced version storage after commit [skillId={}, versionKeys={}]",
                    skill.getId(), storageKeys, ex);
        }
    }

    private String buildBundleStorageKey(Long skillId, Long versionId) {
        return String.format("packages/%d/%d/bundle.zip", skillId, versionId);
    }

    /** The owner, or the maintainer of a namespace-owned record, may update it. */
    private boolean isResponsiblePublisher(Skill skill, String publisherId) {
        // Responsibility, not the historical owner id: membership decides, and a pending removal
        // conversion keeps the recorded user out even after they rejoin (REQ-OWN-02, REQ-DEP-09).
        if (!ownerAccess.isResponsible(skill, publisherId)) {
            return false;
        }
        var conversion = conversionRestriction.getIfAvailable();
        return conversion == null || !conversion.isRestricted(skill, publisherId);
    }

    private String formatValidationMessages(List<String> warnings) {
        return warnings.stream()
                .map(warning -> "- " + warning)
                .reduce("", (left, right) -> left.isEmpty() ? right : left + "\n" + right);
    }

    private void assertNamespaceWritable(Namespace namespace) {
        if (namespace.getStatus() == NamespaceStatus.FROZEN) {
            throw new DomainBadRequestException("error.namespace.frozen", namespace.getSlug());
        }
        if (namespace.getStatus() == NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.archived", namespace.getSlug());
        }
    }

    private void assertCanManageLifecycle(Skill skill,
                                          String actorUserId,
                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                          Set<String> platformRoles) {
        ownerAccess.assertCanWrite(skill, actorUserId, platformRoles);
        NamespaceRole namespaceRole = userNamespaceRoles.get(skill.getNamespaceId());
        boolean canManage = (actorUserId != null && actorUserId.equals(skill.getOwnerId()))
                || ownerAccess.isResponsible(skill, actorUserId)
                || namespaceRole == NamespaceRole.ADMIN
                || namespaceRole == NamespaceRole.OWNER
                || platformRoles.contains("SUPER_ADMIN");
        if (!canManage) {
            throw new DomainForbiddenException("error.skill.lifecycle.noPermission");
        }
    }

    private record BundlePublicationTarget(
            Long expectedSkillId,
            String expectedSkillSlug,
            String expectedVersion,
            Map<Long, NamespaceRole> userNamespaceRoles,
            Map<String, String> stagedSha256
    ) {
        private BundlePublicationTarget {
            if (expectedSkillSlug == null || expectedSkillSlug.isBlank()
                    || expectedVersion == null || expectedVersion.isBlank()) {
                throw new IllegalArgumentException("Bundle publication target must include slug and version");
            }
            if (stagedSha256.values().stream().anyMatch(
                    hash -> hash == null || !hash.matches("[0-9a-f]{64}"))) {
                throw new IllegalArgumentException("Bundle staged hashes must be lowercase SHA-256 values");
            }
        }
    }

    private record GithubSyncPublicationTarget(Long expectedSkillId, UUID ingestionId,
                                               String contentSha256, Long sourceId) {}

    private Instant currentTime() {
        return Instant.now(clock);
    }

    private List<PackageEntry> rebuildEntriesForRerelease(Long skillId, Long versionId, String targetVersion) {
        List<SkillFile> files = skillFileRepository.findByVersionId(versionId).stream()
                .sorted(Comparator.comparing(SkillFile::getFilePath))
                .toList();
        List<PackageEntry> entries = new ArrayList<>(files.size());
        for (SkillFile file : files) {
            byte[] content = readAllBytes(objectStorageService.getObject(file.getStorageKey()));
            if ("SKILL.md".equals(file.getFilePath())) {
                content = rewriteSkillMdVersion(content, targetVersion);
            }
            entries.add(new PackageEntry(
                    file.getFilePath(),
                    content,
                    content.length,
                    file.getContentType() != null ? file.getContentType() : "application/octet-stream"
            ));
        }
        return entries;
    }

    private byte[] readAllBytes(InputStream inputStream) {
        try (InputStream in = inputStream) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read stored skill file", e);
        }
    }

    private byte[] rewriteSkillMdVersion(byte[] content, String targetVersion) {
        String skillMdContent = new String(content);
        SkillMetadata metadata = skillMetadataParser.parse(skillMdContent);
        Map<String, Object> frontmatter = new LinkedHashMap<>(metadata.frontmatter());
        frontmatter.put("version", targetVersion);
        String rewritten = "---\n"
                + new Yaml().dump(frontmatter).trim()
                + "\n---\n"
                + metadata.body();
        return rewritten.getBytes();
    }

    private List<Map<String, Object>> buildManifest(List<PackageEntry> entries) {
        return entries.stream()
                .map(entry -> Map.<String, Object>of(
                        "path", entry.path(),
                        "size", entry.size(),
                        "contentType", entry.contentType()))
                .toList();
    }

    private Map<String, Object> buildParsedMetadata(SkillMetadata metadata,
                                                     ComplianceSnapshot complianceSnapshot,
                                                     GithubSyncPublicationTarget syncTarget,
                                                     String upstreamVersion) {
        Map<String, Object> parsedMetadata = new LinkedHashMap<>();
        parsedMetadata.put("name", metadata.name());
        parsedMetadata.put("description", metadata.description());
        parsedMetadata.put("version", metadata.version());
        parsedMetadata.put("body", metadata.body());
        parsedMetadata.put("frontmatter", metadata.frontmatter());
        parsedMetadata.put("displayNameOverride", metadata.displayNameOverride());
        parsedMetadata.put("shortDescriptionOverride", metadata.shortDescriptionOverride());
        parsedMetadata.put("overviewOverride", metadata.overviewOverride());
        parsedMetadata.put("presentationInheritedFrom", metadata.presentationInheritedFrom());
        if (syncTarget != null) {
            parsedMetadata.put("upstreamVersion", upstreamVersion);
            parsedMetadata.put("githubContentSha256", syncTarget.contentSha256());
        }

        parsedMetadata.put(ComplianceMetadataService.SNAPSHOT_FIELD_NAME, complianceSnapshot);
        return parsedMetadata;
    }

    private void deleteTemporaryFile(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            log.warn("Failed to delete temporary package file {}", path, exception);
        }
    }
}
