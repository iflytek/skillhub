package com.iflytek.skillhub.domain.skill.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.event.SkillStatusChangedEvent;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.security.SecurityScanService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillFile;
import com.iflytek.skillhub.domain.skill.SkillFileRepository;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillStatus;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
class SkillGovernanceServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-18T09:00:00Z"), ZoneOffset.UTC);

    @Mock
    private SkillRepository skillRepository;
    @Mock
    private SkillVersionRepository skillVersionRepository;
    @Mock
    private SkillFileRepository skillFileRepository;
    @Mock
    private ReviewTaskRepository reviewTaskRepository;
    @Mock
    private ObjectStorageService objectStorageService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private SecurityScanService securityScanService;
    @Mock
    private SkillStorageDeletionCompensationService compensationService;

    private SkillGovernanceService service;

    @BeforeEach
    void setUp() {
        service = new SkillGovernanceService(org.mockito.Mockito.mock(com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy.class), skillRepository,
                skillVersionRepository,
                skillFileRepository,
                reviewTaskRepository,
                objectStorageService,
                auditLogService,
                eventPublisher,
                securityScanService,
                compensationService,
                new ObjectMapper(),
                CLOCK
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"archive", "unarchive"})
    void removedOwnerCannotChangeLifecycleAndDenialHasNoSideEffects(String action) {
        var namespaces = org.mockito.Mockito.mock(com.iflytek.skillhub.domain.namespace.NamespaceRepository.class);
        var members = org.mockito.Mockito.mock(com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository.class);
        var namespace = new com.iflytek.skillhub.domain.namespace.Namespace("team", "Team", "admin");
        org.mockito.Mockito.when(namespaces.findById(1L)).thenReturn(Optional.of(namespace));
        var policy = new com.iflytek.skillhub.domain.skill.SkillOwnerAccessPolicy(
                namespaces,
                com.iflytek.skillhub.domain.namespace.NamespaceAccessTestSupport.manual(members));
        service = new SkillGovernanceService(policy, skillRepository, skillVersionRepository, skillFileRepository,
                reviewTaskRepository, objectStorageService, auditLogService, eventPublisher, securityScanService,
                compensationService, new ObjectMapper(), CLOCK);
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.NAMESPACE_ONLY);
        skill.setStatus(action.equals("archive") ? SkillStatus.ACTIVE : SkillStatus.ARCHIVED);
        SkillStatus originalStatus = skill.getStatus();
        given(skillRepository.findById(10L)).willReturn(Optional.of(skill));

        var error = assertThrows(DomainForbiddenException.class, () -> {
            if (action.equals("archive")) {
                service.archiveSkill(10L, "owner", Map.of(), "127.0.0.1", "JUnit", "test");
            } else {
                service.unarchiveSkill(10L, "owner", Map.of(), "127.0.0.1", "JUnit");
            }
        });
        assertThat(error.messageCode()).isEqualTo("error.skill.owner.readOnly");
        assertThat(skill.getStatus()).isEqualTo(originalStatus);
        verify(skillRepository, never()).save(any());
        org.mockito.Mockito.verifyNoInteractions(auditLogService, eventPublisher, objectStorageService);
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void hideSkill_marksSkillHidden() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        given(skillRepository.findById(10L)).willReturn(Optional.of(skill));
        given(skillRepository.save(skill)).willReturn(skill);

        Skill result = service.hideSkill(10L, "admin", "127.0.0.1", "JUnit", "policy");

        assertThat(result.isHidden()).isTrue();
        assertThat(result.getHiddenBy()).isEqualTo("admin");
        assertThat(result.getHiddenAt()).isEqualTo(Instant.now(CLOCK));
        verify(auditLogService).record("admin", "HIDE_SKILL", "SKILL", 10L, null, "127.0.0.1", "JUnit", "{\"reason\":\"policy\"}");
    }

    @Test
    void archiveSkill_marksSkillArchived() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 10L);
        given(skillRepository.findById(10L)).willReturn(Optional.of(skill));
        given(skillRepository.save(skill)).willReturn(skill);

        Skill result = service.archiveSkill(10L, "owner", Map.of(), "127.0.0.1", "JUnit", "cleanup");

        assertThat(result.getStatus()).isEqualTo(SkillStatus.ARCHIVED);
        verify(auditLogService).record("owner", "ARCHIVE_SKILL", "SKILL", 10L, null, "127.0.0.1", "JUnit", "{\"reason\":\"cleanup\"}");
        var archived = org.mockito.ArgumentCaptor.forClass(SkillStatusChangedEvent.class);
        verify(eventPublisher).publishEvent(archived.capture());
        assertThat(archived.getValue().snapshot().actorId()).isEqualTo("owner");
        assertThat(archived.getValue().snapshot().namespaceId()).isEqualTo(1L);
    }

    @Test
    void unarchiveSkill_restoresActiveStatus() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 10L);
        skill.setStatus(SkillStatus.ARCHIVED);
        given(skillRepository.findById(10L)).willReturn(Optional.of(skill));
        given(skillRepository.save(skill)).willReturn(skill);

        Skill result = service.unarchiveSkill(10L, "owner", Map.of(), "127.0.0.1", "JUnit");

        assertThat(result.getStatus()).isEqualTo(SkillStatus.ACTIVE);
        verify(auditLogService).record("owner", "UNARCHIVE_SKILL", "SKILL", 10L, null, "127.0.0.1", "JUnit", null);
        var restored = org.mockito.ArgumentCaptor.forClass(SkillStatusChangedEvent.class);
        verify(eventPublisher).publishEvent(restored.capture());
        assertThat(restored.getValue().snapshot().actorId()).isEqualTo("owner");
        assertThat(restored.getValue().newStatus()).isEqualTo(SkillStatus.ACTIVE);
    }

    @Test
    void archiveSkill_requiresOwnerOrNamespaceAdmin() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 10L);
        given(skillRepository.findById(10L)).willReturn(Optional.of(skill));

        assertThrows(DomainForbiddenException.class,
                () -> service.archiveSkill(10L, "other", Map.of(1L, NamespaceRole.MEMBER), "127.0.0.1", "JUnit", null));
    }

    @Test
    void yankVersion_setsYankedStatus() {
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 22L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        given(skillVersionRepository.findByIdForUpdate(22L)).willReturn(Optional.of(version));
        given(skillVersionRepository.save(version)).willReturn(version);
        given(skillRepository.findById(2L)).willReturn(Optional.empty());

        SkillVersion result = service.yankVersion(22L, "admin", "127.0.0.1", "JUnit", "broken");

        assertThat(result.getStatus()).isEqualTo(SkillVersionStatus.YANKED);
        assertThat(result.getYankedBy()).isEqualTo("admin");
        assertThat(result.getYankedAt()).isEqualTo(Instant.now(CLOCK));
        verify(skillVersionRepository).findByIdForUpdate(22L);
        verify(auditLogService).record("admin", "YANK_SKILL_VERSION", "SKILL_VERSION", 22L, null, "127.0.0.1", "JUnit", "{\"reason\":\"broken\"}");
    }

    @Test
    void yankVersion_allowsSkillOwnerWithoutAdminRole() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 2L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 22L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        given(skillVersionRepository.save(version)).willReturn(version);
        given(skillRepository.findById(2L)).willReturn(Optional.of(skill));

        SkillVersion result = service.yankVersion(skill, version, "owner", Map.of(), "127.0.0.1", "JUnit", "broken");

        assertThat(result.getStatus()).isEqualTo(SkillVersionStatus.YANKED);
        assertThat(result.getYankedBy()).isEqualTo("owner");
        assertThat(result.isDownloadReady()).isFalse();
        verify(auditLogService).record("owner", "YANK_SKILL_VERSION", "SKILL_VERSION", 22L, null, "127.0.0.1", "JUnit", "{\"reason\":\"broken\"}");
        var yanked = org.mockito.ArgumentCaptor.forClass(com.iflytek.skillhub.domain.event.SkillVersionYankedEvent.class);
        verify(eventPublisher).publishEvent(yanked.capture());
        assertThat(yanked.getValue().snapshot().actorId()).isEqualTo("owner");
        assertThat(yanked.getValue().snapshot().namespaceId()).isEqualTo(1L);
    }

    @Test
    void yankVersion_allowsNamespaceAdminWhoIsNotOwner() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 2L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 22L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        given(skillVersionRepository.save(version)).willReturn(version);
        given(skillRepository.findById(2L)).willReturn(Optional.of(skill));

        SkillVersion result = service.yankVersion(
                skill, version, "ns-admin", Map.of(1L, NamespaceRole.ADMIN), "127.0.0.1", "JUnit", null);

        assertThat(result.getStatus()).isEqualTo(SkillVersionStatus.YANKED);
        assertThat(result.getYankedBy()).isEqualTo("ns-admin");
    }

    @Test
    void yankVersion_rejectsMemberWhoIsNotOwner() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 2L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 22L);
        version.setStatus(SkillVersionStatus.PUBLISHED);

        assertThrows(DomainForbiddenException.class,
                () -> service.yankVersion(skill, version, "other", Map.of(1L, NamespaceRole.MEMBER), "127.0.0.1", "JUnit", null));

        assertThat(version.getStatus()).isEqualTo(SkillVersionStatus.PUBLISHED);
        verify(skillVersionRepository, never()).save(any());
        verify(auditLogService, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void yankVersion_rejectsUnpublishedVersionForOwner() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 2L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 22L);
        version.setStatus(SkillVersionStatus.DRAFT);

        assertThrows(DomainBadRequestException.class,
                () -> service.yankVersion(skill, version, "owner", Map.of(), "127.0.0.1", "JUnit", null));

        verify(skillVersionRepository, never()).save(any());
        verify(auditLogService, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void withdrawPendingVersion_demotesVersionToUploaded() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner");
        setField(version, "id", 2L);
        version.setStatus(SkillVersionStatus.PENDING_REVIEW);
        given(skillVersionRepository.save(version)).willReturn(version);
        given(skillRepository.save(skill)).willReturn(skill);

        SkillVersion result = service.withdrawPendingVersion(skill, version, "owner");

        assertThat(result.getStatus()).isEqualTo(SkillVersionStatus.UPLOADED);
        verify(skillVersionRepository).save(version);
        verify(skillRepository).save(skill);
        verify(objectStorageService, never()).deleteObject(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "custom", "number", "tooLong", "override"})
    void yankVersion_restoresLatestPublishedMetadata(String displayNameCase) throws Exception {
        SkillVersion yanked = new SkillVersion(2L, "2.0.0", "owner");
        setField(yanked, "id", 22L);
        yanked.setStatus(SkillVersionStatus.PUBLISHED);
        yanked.setPublishedAt(Instant.parse("2026-03-18T10:00:00Z"));

        SkillVersion fallback = new SkillVersion(2L, "1.0.0", "owner");
        setField(fallback, "id", 11L);
        fallback.setStatus(SkillVersionStatus.PUBLISHED);
        fallback.setPublishedAt(Instant.parse("2026-03-17T10:00:00Z"));
        fallback.setParsedMetadataJson(new ObjectMapper().writeValueAsString(Map.of(
                "name", "example-skill",
                "description", "Published summary from v1",
                "shortDescriptionOverride", "Restored custom summary",
                "overviewOverride", "# Restored overview",
                "displayNameOverride", displayNameCase.equals("override") ? "网页旧版标题" : "",
                "frontmatter", switch (displayNameCase) {
                    case "custom" -> Map.of("metadata", Map.of("display-name", "示例技能一"));
                    case "number" -> Map.of("metadata", Map.of("display-name", 123));
                    case "tooLong" -> Map.of("metadata", Map.of("display-name", "中".repeat(201)));
                    default -> Map.of();
                })));

        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 2L);
        skill.setLatestVersionId(22L);
        skill.setDisplayName("示例技能二");
        skill.setSummary("Published summary from v2");

        given(skillVersionRepository.findByIdForUpdate(22L)).willReturn(Optional.of(yanked));
        given(skillVersionRepository.save(yanked)).willReturn(yanked);
        given(skillRepository.findById(2L)).willReturn(Optional.of(skill));
        given(skillVersionRepository.findBySkillIdAndStatus(2L, SkillVersionStatus.PUBLISHED)).willReturn(java.util.List.of(fallback));
        given(skillRepository.save(skill)).willReturn(skill);

        service.yankVersion(22L, "admin", "127.0.0.1", "JUnit", "broken");

        assertThat(skill.getLatestVersionId()).isEqualTo(11L);
        assertThat(skill.getDisplayName()).isEqualTo(displayNameCase.equals("override") ? "网页旧版标题" : displayNameCase.equals("custom") ? "示例技能一" : "example-skill");
        assertThat(skill.getSummary()).isEqualTo("Restored custom summary");
        assertThat(new ObjectMapper().readTree(fallback.getParsedMetadataJson()).path("overviewOverride").asText())
                .isEqualTo("# Restored overview");
        verify(skillRepository).save(skill);
    }

    @Test
    void yankVersion_preservesMetadataWhenYankingAnOlderVersion() {
        SkillVersion older = new SkillVersion(2L, "1.0.0", "owner");
        setField(older, "id", 11L);
        older.setStatus(SkillVersionStatus.PUBLISHED);
        Skill skill = new Skill(1L, "example-skill", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 2L);
        skill.setLatestVersionId(22L);
        skill.setDisplayName("示例技能二");
        skill.setSummary("Published summary from v2");
        given(skillVersionRepository.findByIdForUpdate(11L)).willReturn(Optional.of(older));
        given(skillVersionRepository.save(older)).willReturn(older);
        given(skillRepository.findById(2L)).willReturn(Optional.of(skill));

        service.yankVersion(11L, "admin", "127.0.0.1", "JUnit", "broken");

        assertThat(skill.getLatestVersionId()).isEqualTo(22L);
        assertThat(skill.getDisplayName()).isEqualTo("示例技能二");
        assertThat(skill.getSummary()).isEqualTo("Published summary from v2");
        verify(skillRepository, never()).save(any());
    }

    @Test
    void yankVersion_keepsHistoricalMetadataWhenNoPublishedVersionRemains() {
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 11L);
        version.setStatus(SkillVersionStatus.PUBLISHED);
        Skill skill = new Skill(1L, "example-skill", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 2L);
        skill.setLatestVersionId(11L);
        skill.setDisplayName("示例技能");
        skill.setSummary("Historical summary");
        given(skillVersionRepository.findByIdForUpdate(11L)).willReturn(Optional.of(version));
        given(skillVersionRepository.save(version)).willReturn(version);
        given(skillRepository.findById(2L)).willReturn(Optional.of(skill));
        given(skillVersionRepository.findBySkillIdAndStatus(2L, SkillVersionStatus.PUBLISHED))
                .willReturn(java.util.List.of());
        given(skillRepository.save(skill)).willReturn(skill);

        service.yankVersion(11L, "admin", "127.0.0.1", "JUnit", "broken");

        assertThat(skill.getLatestVersionId()).isNull();
        assertThat(skill.getDisplayName()).isEqualTo("示例技能");
        assertThat(skill.getSummary()).isEqualTo("Historical summary");
    }

    @Test
    void deleteVersion_removesDraftFilesAndBundle() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 2L);
        version.setStatus(SkillVersionStatus.DRAFT);
        SkillVersion otherVersion = new SkillVersion(2L, "2.0.0", "owner");
        setField(otherVersion, "id", 3L);
        otherVersion.setStatus(SkillVersionStatus.PUBLISHED);
        given(skillVersionRepository.findBySkillId(1L)).willReturn(java.util.List.of(version, otherVersion));
        SkillFile readme = new SkillFile(version.getId(), "README.md", 10L, "text/markdown", "sha1", "skills/demo/readme");
        SkillFile icon = new SkillFile(version.getId(), "icon.png", 20L, "image/png", "sha2", "skills/demo/icon");
        given(skillFileRepository.findByVersionId(version.getId())).willReturn(java.util.List.of(readme, icon));

        service.deleteVersion(skill, version, "owner", Map.of(), "127.0.0.1", "JUnit", "test-ns");

        verify(objectStorageService).deleteObjects(argThat(keys ->
                keys.size() == 3
                        && keys.contains("skills/demo/readme")
                        && keys.contains("skills/demo/icon")
                        && keys.contains("packages/1/2/bundle.zip")));
        verify(skillFileRepository).deleteByVersionId(2L);
        verify(securityScanService).softDeleteByVersionId(2L);
        verify(skillVersionRepository).delete(version);
        verify(auditLogService).record("owner", "DELETE_SKILL_VERSION", "SKILL_VERSION", 2L, null, "127.0.0.1", "JUnit", "{\"version\":\"1.0.0\"}");
    }

    @Test
    void deleteVersion_removesReviewTasksBeforeRejectedVersion() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion rejectedVersion = new SkillVersion(1L, "1.0.0", "owner");
        setField(rejectedVersion, "id", 2L);
        rejectedVersion.setStatus(SkillVersionStatus.REJECTED);
        SkillVersion otherVersion = new SkillVersion(1L, "2.0.0", "owner");
        setField(otherVersion, "id", 3L);
        otherVersion.setStatus(SkillVersionStatus.DRAFT);
        given(skillVersionRepository.findBySkillId(1L))
                .willReturn(java.util.List.of(rejectedVersion, otherVersion));
        given(skillFileRepository.findByVersionId(2L)).willReturn(java.util.List.of());

        service.deleteVersion(
                skill,
                rejectedVersion,
                "owner",
                Map.of(),
                "127.0.0.1",
                "JUnit",
                "test-ns"
        );

        InOrder deletionOrder = inOrder(reviewTaskRepository, skillVersionRepository);
        deletionOrder.verify(reviewTaskRepository).deleteBySkillVersionIdIn(java.util.List.of(2L));
        deletionOrder.verify(skillVersionRepository).delete(rejectedVersion);
    }

    @Test
    void deleteVersion_deletesStorageAfterCommitWhenSynchronizationIsActive() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 2L);
        version.setStatus(SkillVersionStatus.DRAFT);
        SkillVersion otherVersion = new SkillVersion(2L, "2.0.0", "owner");
        setField(otherVersion, "id", 3L);
        otherVersion.setStatus(SkillVersionStatus.PUBLISHED);
        given(skillVersionRepository.findBySkillId(1L)).willReturn(java.util.List.of(version, otherVersion));
        SkillFile readme = new SkillFile(version.getId(), "README.md", 10L, "text/markdown", "sha1", "skills/demo/readme");
        SkillFile icon = new SkillFile(version.getId(), "icon.png", 20L, "image/png", "sha2", "skills/demo/icon");
        given(skillFileRepository.findByVersionId(version.getId())).willReturn(java.util.List.of(readme, icon));

        TransactionSynchronizationManager.initSynchronization();

        service.deleteVersion(skill, version, "owner", Map.of(), "127.0.0.1", "JUnit", "test-ns");

        verify(objectStorageService, never()).deleteObjects(argThat(keys -> !keys.isEmpty()));

        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(objectStorageService).deleteObjects(argThat(keys ->
                keys.size() == 3
                        && keys.contains("skills/demo/readme")
                        && keys.contains("skills/demo/icon")
                        && keys.contains("packages/1/2/bundle.zip")));
    }

    @Test
    void deleteVersion_recordsCompensationWhenDeferredDeleteFails() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 2L);
        version.setStatus(SkillVersionStatus.DRAFT);
        SkillVersion otherVersion = new SkillVersion(2L, "2.0.0", "owner");
        setField(otherVersion, "id", 3L);
        otherVersion.setStatus(SkillVersionStatus.PUBLISHED);
        given(skillVersionRepository.findBySkillId(1L)).willReturn(java.util.List.of(version, otherVersion));
        SkillFile readme = new SkillFile(version.getId(), "README.md", 10L, "text/markdown", "sha1", "skills/demo/readme");
        SkillFile icon = new SkillFile(version.getId(), "icon.png", 20L, "image/png", "sha2", "skills/demo/icon");
        given(skillFileRepository.findByVersionId(version.getId())).willReturn(java.util.List.of(readme, icon));
        doThrow(new RuntimeException("s3 down")).when(objectStorageService).deleteObjects(anyList());

        TransactionSynchronizationManager.initSynchronization();

        service.deleteVersion(skill, version, "owner", Map.of(), "127.0.0.1", "JUnit", "test-ns");

        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(compensationService).recordFailure(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("test-ns"),
                org.mockito.ArgumentMatchers.eq("demo"),
                argThat(keys ->
                        keys.size() == 3
                                && keys.contains("skills/demo/readme")
                                && keys.contains("skills/demo/icon")
                                && keys.contains("packages/1/2/bundle.zip")),
                org.mockito.ArgumentMatchers.contains("s3 down")
        );
    }

    @Test
    void deleteVersion_rejectsPublishedVersion() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 2L);
        version.setStatus(SkillVersionStatus.PUBLISHED);

        assertThrows(DomainBadRequestException.class,
                () -> service.deleteVersion(skill, version, "owner", Map.of(), "127.0.0.1", "JUnit", "test-ns"));

        verify(reviewTaskRepository, never()).deleteBySkillVersionIdIn(anyList());
        verify(skillVersionRepository, never()).delete(any());
        verify(objectStorageService, never()).deleteObject(any());
    }

    @Test
    void deleteVersion_rejectsUnauthorizedUserWithoutDeletingReviewTasks() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner");
        setField(version, "id", 2L);
        version.setStatus(SkillVersionStatus.REJECTED);

        assertThrows(
                DomainForbiddenException.class,
                () -> service.deleteVersion(
                        skill,
                        version,
                        "member",
                        Map.of(1L, NamespaceRole.MEMBER),
                        "127.0.0.1",
                        "JUnit",
                        "test-ns"
                )
        );

        verify(reviewTaskRepository, never()).deleteBySkillVersionIdIn(anyList());
        verify(skillVersionRepository, never()).delete(any());
    }

    @Test
    void deleteVersion_rejectsLastRemainingVersion() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        SkillVersion version = new SkillVersion(2L, "1.0.0", "owner");
        setField(version, "id", 2L);
        version.setStatus(SkillVersionStatus.DRAFT);
        given(skillVersionRepository.findBySkillId(1L)).willReturn(java.util.List.of(version));

        DomainBadRequestException ex = assertThrows(DomainBadRequestException.class,
                () -> service.deleteVersion(skill, version, "owner", Map.of(), "127.0.0.1", "JUnit", "test-ns"));
        assertThat(ex.messageCode()).isEqualTo("error.skill.version.delete.lastVersion");

        verify(reviewTaskRepository, never()).deleteBySkillVersionIdIn(anyList());
        verify(skillVersionRepository, never()).delete(any());
    }

    @Test
    void deleteVersion_updatesLatestVersionPointerWhenDeletingArchivedSkillsLatestDraft() {
        Skill skill = new Skill(1L, "demo", "owner", com.iflytek.skillhub.domain.skill.SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        skill.setStatus(SkillStatus.ARCHIVED);
        skill.setLatestVersionId(2L);

        SkillVersion draftVersion = new SkillVersion(1L, "2.0.0-rc1", "owner");
        setField(draftVersion, "id", 2L);
        draftVersion.setStatus(SkillVersionStatus.DRAFT);

        SkillVersion publishedVersion = new SkillVersion(1L, "1.0.0", "owner");
        setField(publishedVersion, "id", 3L);
        publishedVersion.setStatus(SkillVersionStatus.PUBLISHED);
        publishedVersion.setPublishedAt(Instant.parse("2026-03-17T10:00:00Z"));

        given(skillVersionRepository.findBySkillId(1L)).willReturn(java.util.List.of(draftVersion, publishedVersion));
        given(skillVersionRepository.findBySkillIdAndStatus(1L, SkillVersionStatus.PUBLISHED))
                .willReturn(java.util.List.of(publishedVersion));
        given(skillRepository.save(skill)).willReturn(skill);
        given(skillFileRepository.findByVersionId(2L)).willReturn(java.util.List.of());

        service.deleteVersion(skill, draftVersion, "owner", Map.of(), "127.0.0.1", "JUnit", "test-ns");

        assertThat(skill.getLatestVersionId()).isEqualTo(3L);
        verify(skillRepository).save(skill);
    }

    private void setField(Object target, String fieldName, Object value) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
