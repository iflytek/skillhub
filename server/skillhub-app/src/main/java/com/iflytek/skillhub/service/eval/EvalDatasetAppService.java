package com.iflytek.skillhub.service.eval;

import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.eval.DatasetSource;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalDatasetRepository;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient.DatasetGenerationPrompt;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillFileRepository;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.VisibilityChecker;
import com.iflytek.skillhub.domain.skill.validation.SkillPackagePolicy;
import com.iflytek.skillhub.dto.CreateCustomEvalDatasetRequest;
import com.iflytek.skillhub.dto.EvalDatasetResponse;
import com.iflytek.skillhub.dto.EvalDatasetSnapshotResponse;
import com.iflytek.skillhub.dto.GenerateAutoEvalDatasetRequest;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Orchestrates {@code custom} ({@code USER_PROVIDED}) import and {@code auto}
 * ({@code MODEL_GENERATED}) generation, validation, and immutable snapshot freezing
 * for evaluation datasets.
 */
@Service
@ConditionalOnProperty(prefix = "skillhub.eval", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EvalDatasetAppService {

    private static final Logger log = LoggerFactory.getLogger(EvalDatasetAppService.class);
    private static final String SUPER_ADMIN = "SUPER_ADMIN";
    private static final int MAX_NAME_LENGTH = 128;
    private static final int MAX_SKILL_MD_BYTES = 1024 * 1024;

    public record AuditContext(String requestId, String clientIp, String userAgent) {
    }

    private record AutoPrepContext(Long namespaceId, Long skillId, String skillSlug,
                                   Long skillVersionId, String skillVersion, String skillMdStorageKey) {
    }

    private final EvalDatasetRepository datasetRepository;
    private final EvalDatasetValidator validator;
    private final EvalModelClient modelClient;
    private final EvalProperties evalProperties;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SkillFileRepository skillFileRepository;
    private final NamespaceRepository namespaceRepository;
    private final VisibilityChecker visibilityChecker;
    private final ObjectStorageService objectStorageService;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;
    private final Semaphore autoGenerationSlots;

    public EvalDatasetAppService(EvalDatasetRepository datasetRepository,
                                 EvalDatasetValidator validator,
                                 EvalModelClient modelClient,
                                 EvalProperties evalProperties,
                                 SkillRepository skillRepository,
                                 SkillVersionRepository skillVersionRepository,
                                 SkillFileRepository skillFileRepository,
                                 NamespaceRepository namespaceRepository,
                                 VisibilityChecker visibilityChecker,
                                 ObjectStorageService objectStorageService,
                                 AuditLogService auditLogService,
                                 Clock clock,
                                 PlatformTransactionManager transactionManager) {
        this.datasetRepository = datasetRepository;
        this.validator = validator;
        this.modelClient = modelClient;
        this.evalProperties = evalProperties;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.skillFileRepository = skillFileRepository;
        this.namespaceRepository = namespaceRepository;
        this.visibilityChecker = visibilityChecker;
        this.objectStorageService = objectStorageService;
        this.auditLogService = auditLogService;
        this.clock = clock;
        this.writeTx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.autoGenerationSlots = new Semaphore(
                Math.max(1, evalProperties.getMaxConcurrentAutoGenerations()));
    }

    /**
     * Authorizes the caller first, validates a user-uploaded {@code custom} dataset against
     * Schema v1 within the configured byte budget, and freezes its canonical snapshot.
     */
    public EvalDataset importCustomDataset(CreateCustomEvalDatasetRequest request,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           Set<String> platformRoles,
                                           AuditContext audit) {
        String normalizedName = validateName(request.name());
        Long namespaceId = Objects.requireNonNull(readTx.execute(status -> {
            Skill skill = loadSkillOrThrow(request.skillId());
            Namespace namespace = loadNamespaceOrThrow(skill.getNamespaceId());
            assertCanWriteEvalDataset(skill, namespace, userId, userNsRoles, platformRoles);
            return namespace.getId();
        }));

        int maxBytes = effectiveMaxDatasetBytes();
        EvalDatasetSpec validatedSpec = validator.parseAndValidate(request.datasetJson(), maxBytes);
        byte[] snapshotBytes = serializeWithinBudget(validatedSpec, maxBytes);

        return persistAndFreeze(
                namespaceId,
                request.skillId(),
                normalizedName,
                DatasetSource.USER_PROVIDED,
                validatedSpec,
                snapshotBytes,
                userId,
                audit
        );
    }

    /**
     * Authorizes the caller, acquires a bounded concurrency slot, reads the target Skill
     * version's {@code SKILL.md}, invokes {@link EvalModelClient} outside database
     * transactions, validates the generated Schema v1 payload, and freezes an immutable snapshot.
     */
    public EvalDataset generateAutoDataset(GenerateAutoEvalDatasetRequest request,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           Set<String> platformRoles,
                                           AuditContext audit) {
        String normalizedName = validateName(request.name());
        int targetCases = request.caseCount() != null
                ? request.caseCount()
                : evalProperties.getLlm().getDefaultCaseCount();
        if (targetCases <= 0 || targetCases > EvalDatasetValidator.MAX_CASES) {
            throw new DomainBadRequestException("error.eval.dataset.tooManyCases",
                    EvalDatasetValidator.MAX_CASES);
        }

        AutoPrepContext prep = Objects.requireNonNull(readTx.execute(status -> {
            Skill skill = loadSkillOrThrow(request.skillId());
            Namespace namespace = loadNamespaceOrThrow(skill.getNamespaceId());
            assertCanWriteEvalDataset(skill, namespace, userId, userNsRoles, platformRoles);
            SkillVersion version = resolveTargetVersion(skill, request.skillVersion());
            SkillFile skillMd = skillFileRepository
                    .findByVersionIdAndFilePath(version.getId(), SkillPackagePolicy.SKILL_MD_PATH)
                    .orElseThrow(() -> new DomainBadRequestException(
                            "error.eval.dataset.skillMdMissing", version.getVersion()));
            return new AutoPrepContext(
                    namespace.getId(),
                    skill.getId(),
                    skill.getSlug(),
                    version.getId(),
                    version.getVersion(),
                    skillMd.getStorageKey()
            );
        }));

        return executeAutoDatasetGeneration(prep, normalizedName, targetCases, userId, audit);
    }

    /**
     * Trusted internal entry point invoked during an already-authorized {@code EvalTask}'s
     * {@code PREPARING} stage to generate, validate, and freeze an {@code auto} dataset.
     */
    public EvalDataset generateAutoDatasetForAuthorizedTask(Long skillId,
                                                            String skillVersion,
                                                            String name,
                                                            Integer caseCount,
                                                            String actorUserId) {
        String normalizedName = validateName(name);
        int targetCases = caseCount != null ? caseCount : evalProperties.getLlm().getDefaultCaseCount();
        if (targetCases <= 0 || targetCases > EvalDatasetValidator.MAX_CASES) {
            throw new DomainBadRequestException("error.eval.dataset.tooManyCases",
                    EvalDatasetValidator.MAX_CASES);
        }

        AutoPrepContext prep = Objects.requireNonNull(readTx.execute(status -> {
            Skill skill = loadSkillOrThrow(skillId);
            Namespace namespace = loadNamespaceOrThrow(skill.getNamespaceId());
            if (namespace.getStatus() == NamespaceStatus.FROZEN
                    || namespace.getStatus() == NamespaceStatus.ARCHIVED) {
                throw new DomainForbiddenException("error.eval.namespace.notWritable", namespace.getSlug());
            }
            SkillVersion version = resolveTargetVersion(skill, skillVersion);
            SkillFile skillMd = skillFileRepository
                    .findByVersionIdAndFilePath(version.getId(), SkillPackagePolicy.SKILL_MD_PATH)
                    .orElseThrow(() -> new DomainBadRequestException(
                            "error.eval.dataset.skillMdMissing", version.getVersion()));
            return new AutoPrepContext(
                    namespace.getId(),
                    skill.getId(),
                    skill.getSlug(),
                    version.getId(),
                    version.getVersion(),
                    skillMd.getStorageKey()
            );
        }));

        return executeAutoDatasetGeneration(prep, normalizedName, targetCases, actorUserId, null);
    }

    private EvalDataset executeAutoDatasetGeneration(AutoPrepContext prep,
                                                     String normalizedName,
                                                     int targetCases,
                                                     String userId,
                                                     AuditContext audit) {

        if (!autoGenerationSlots.tryAcquire()) {
            throw new DomainConflictException("error.eval.llm.busy");
        }
        try {
            String skillMarkdown = readBoundedText(prep.skillMdStorageKey(), MAX_SKILL_MD_BYTES);

            // External LLM call runs outside database transactions so connection pools are never held.
            String rawModelOutput = modelClient.generateDatasetJson(new DatasetGenerationPrompt(
                    prep.skillSlug(),
                    prep.skillVersion(),
                    skillMarkdown,
                    targetCases
            ));

            int maxBytes = effectiveMaxDatasetBytes();
            EvalDatasetSpec validatedSpec;
            try {
                validatedSpec = validator.parseAndValidate(rawModelOutput, maxBytes);
            } catch (DomainBadRequestException exception) {
                log.warn("Auto-generated dataset failed Schema v1 validation for skill {}@{}: {}",
                        prep.skillSlug(), prep.skillVersion(), exception.messageCode());
                throw new DomainBadRequestException("error.eval.dataset.autoInvalidOutput");
            }
            byte[] snapshotBytes = serializeWithinBudget(validatedSpec, maxBytes);

            return persistAndFreeze(
                    prep.namespaceId(),
                    prep.skillId(),
                    normalizedName,
                    DatasetSource.MODEL_GENERATED,
                    validatedSpec,
                    snapshotBytes,
                    userId,
                    audit
            );
        } finally {
            autoGenerationSlots.release();
        }
    }

    public List<EvalDataset> listDatasets(Long skillId,
                                          String userId,
                                          Map<Long, NamespaceRole> userNsRoles,
                                          Set<String> platformRoles) {
        return Objects.requireNonNull(readTx.execute(status -> {
            Skill skill = loadSkillOrThrow(skillId);
            assertCanReadSkillEval(skill, userId, userNsRoles, platformRoles);
            return datasetRepository.findBySkillIdOrderByCreatedAtDesc(skillId);
        }));
    }

    public EvalDataset getDataset(Long datasetId,
                                  String userId,
                                  Map<Long, NamespaceRole> userNsRoles,
                                  Set<String> platformRoles) {
        return Objects.requireNonNull(readTx.execute(
                status -> loadAuthorizedDataset(datasetId, userId, userNsRoles, platformRoles)));
    }

    public EvalDatasetSnapshotResponse getDatasetSnapshot(Long datasetId,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          Set<String> platformRoles) {
        EvalDataset dataset = Objects.requireNonNull(readTx.execute(
                status -> loadAuthorizedDataset(datasetId, userId, userNsRoles, platformRoles)));
        if (!dataset.isFrozen() || dataset.getSnapshotUri() == null) {
            throw new DomainConflictException("error.eval.dataset.notFrozen", dataset.getId());
        }
        int maxBytes = effectiveMaxDatasetBytes();
        String json = readBoundedText(dataset.getSnapshotUri(), maxBytes);
        EvalDatasetSpec spec = validator.parseAndValidate(json, maxBytes);
        return new EvalDatasetSnapshotResponse(EvalDatasetResponse.from(dataset), spec);
    }

    private EvalDataset loadAuthorizedDataset(Long datasetId,
                                              String userId,
                                              Map<Long, NamespaceRole> userNsRoles,
                                              Set<String> platformRoles) {
        EvalDataset dataset = datasetRepository.findById(datasetId)
                .orElseThrow(() -> new DomainNotFoundException("error.eval.dataset.notFound", datasetId));
        Skill skill = loadSkillOrThrow(dataset.getSkillId());
        assertCanReadSkillEval(skill, userId, userNsRoles, platformRoles);
        return dataset;
    }

    private byte[] serializeWithinBudget(EvalDatasetSpec validatedSpec, int maxBytes) {
        byte[] snapshotBytes = validator.serializeSnapshot(validatedSpec);
        if (snapshotBytes.length > maxBytes) {
            throw new DomainBadRequestException("error.eval.dataset.payloadTooLarge", maxBytes);
        }
        return snapshotBytes;
    }

    private int effectiveMaxDatasetBytes() {
        int configured = evalProperties.getMaxDatasetBytes();
        return configured > 0 ? configured : EvalDatasetValidator.DEFAULT_MAX_DATASET_BYTES;
    }

    private EvalDataset persistAndFreeze(Long namespaceId,
                                         Long skillId,
                                         String name,
                                         DatasetSource source,
                                         EvalDatasetSpec validatedSpec,
                                         byte[] snapshotBytes,
                                         String userId,
                                         AuditContext audit) {
        Instant createdNow = Instant.now(clock);
        EvalDataset draft = Objects.requireNonNull(writeTx.execute(status -> datasetRepository.save(
                EvalDataset.createDraft(
                        namespaceId,
                        skillId,
                        name,
                        source,
                        validatedSpec.schemaVersion(),
                        userId,
                        createdNow
                )
        )));

        String storageKey = "eval/datasets/" + draft.getId() + "/snapshot.json";
        objectStorageService.putObject(
                storageKey,
                new ByteArrayInputStream(snapshotBytes),
                snapshotBytes.length,
                "application/json"
        );

        try {
            return Objects.requireNonNull(writeTx.execute(status -> {
                EvalDataset reloaded = datasetRepository.findById(draft.getId())
                        .orElseThrow(() -> new DomainNotFoundException(
                                "error.eval.dataset.notFound", draft.getId()));
                Instant freezeNow = Instant.now(clock);
                reloaded.markValidated(validatedSpec.cases().size(), freezeNow);
                reloaded.freeze(storageKey, freezeNow);
                EvalDataset saved = datasetRepository.save(reloaded);
                auditLogService.record(
                        userId,
                        "EVAL_DATASET_CREATE",
                        "EVAL_DATASET",
                        saved.getId(),
                        audit != null ? audit.requestId() : null,
                        audit != null ? audit.clientIp() : null,
                        audit != null ? audit.userAgent() : null,
                        AuditDetail.builder()
                                .put("skillId", skillId)
                                .put("source", source.displayType())
                                .put("caseCount", saved.getCaseCount())
                                .build()
                );
                return saved;
            }));
        } catch (RuntimeException exception) {
            try {
                objectStorageService.deleteObject(storageKey);
            } catch (RuntimeException cleanupException) {
                log.warn("Failed to clean up dataset snapshot {} after freeze failure: {}",
                        storageKey, cleanupException.getMessage());
            }
            throw exception;
        }
    }

    private SkillVersion resolveTargetVersion(Skill skill, String requestedVersion) {
        if (requestedVersion != null && !requestedVersion.isBlank()) {
            return skillVersionRepository.findBySkillIdAndVersion(skill.getId(), requestedVersion.trim())
                    .orElseThrow(() -> new DomainNotFoundException(
                            "error.eval.dataset.versionNotFound", requestedVersion.trim()));
        }
        if (skill.getLatestVersionId() == null) {
            throw new DomainBadRequestException("error.eval.dataset.noPublishedVersion", skill.getSlug());
        }
        return skillVersionRepository.findById(skill.getLatestVersionId())
                .orElseThrow(() -> new DomainNotFoundException(
                        "error.eval.dataset.versionNotFound", skill.getLatestVersionId()));
    }

    private String readBoundedText(String storageKey, int maxBytes) {
        try (InputStream stream = objectStorageService.getObject(storageKey)) {
            byte[] data = stream.readNBytes(maxBytes + 1);
            if (data.length > maxBytes) {
                throw new DomainBadRequestException("error.eval.dataset.payloadTooLarge", maxBytes);
            }
            return new String(data, StandardCharsets.UTF_8);
        } catch (DomainBadRequestException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to read stored object " + storageKey, exception);
        }
    }

    private Skill loadSkillOrThrow(Long skillId) {
        return skillRepository.findById(skillId)
                .orElseThrow(() -> new DomainNotFoundException("error.skill.notFound", skillId));
    }

    private Namespace loadNamespaceOrThrow(Long namespaceId) {
        return namespaceRepository.findById(namespaceId)
                .orElseThrow(() -> new DomainNotFoundException("error.eval.namespace.notFound", namespaceId));
    }

    private void assertCanReadSkillEval(Skill skill,
                                        String userId,
                                        Map<Long, NamespaceRole> userNsRoles,
                                        Set<String> platformRoles) {
        if (!visibilityChecker.canAccess(skill, userId, userNsRoles, platformRoles)) {
            throw VisibilityChecker.readDenied(skill, visibilityChecker.isDepartedOwner(skill, userId));
        }
    }

    /**
     * Write authorization: restricted to the Skill's responsible user (Owner / Maintainer),
     * a Namespace {@code ADMIN} or {@code OWNER}, or a platform {@code SUPER_ADMIN}.
     */
    private void assertCanWriteEvalDataset(Skill skill,
                                           Namespace namespace,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           Set<String> platformRoles) {
        if (namespace.getStatus() == NamespaceStatus.FROZEN
                || namespace.getStatus() == NamespaceStatus.ARCHIVED) {
            throw new DomainForbiddenException("error.eval.namespace.notWritable", namespace.getSlug());
        }
        assertCanReadSkillEval(skill, userId, userNsRoles, platformRoles);
        if (platformRoles != null && platformRoles.contains(SUPER_ADMIN)) {
            return;
        }
        if (visibilityChecker.canReadAsOwner(skill, userId)) {
            return;
        }
        NamespaceRole nsRole = userNsRoles != null ? userNsRoles.get(namespace.getId()) : null;
        if (nsRole == NamespaceRole.ADMIN || nsRole == NamespaceRole.OWNER) {
            return;
        }
        throw new DomainForbiddenException("error.eval.dataset.forbidden", skill.getSlug());
    }

    private static String validateName(String name) {
        if (name == null || name.isBlank()) {
            throw new DomainBadRequestException("error.eval.dataset.nameRequired");
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new DomainBadRequestException("error.eval.dataset.nameTooLong", MAX_NAME_LENGTH);
        }
        return trimmed;
    }
}
