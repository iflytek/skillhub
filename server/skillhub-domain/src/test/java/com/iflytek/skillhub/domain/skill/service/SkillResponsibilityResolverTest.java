package com.iflytek.skillhub.domain.skill.service;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SkillResponsibilityResolverTest {

    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
    private final NamespaceMemberRepository namespaceMemberRepository = mock(NamespaceMemberRepository.class);
    private final SkillOwnershipConversionService conversionService = mock(SkillOwnershipConversionService.class);
    private final SkillResponsibilityResolver resolver =
            new SkillResponsibilityResolver(
                    skillRepository,
                    namespaceRepository,
                    com.iflytek.skillhub.domain.namespace.NamespaceAccessTestSupport
                            .manual(namespaceMemberRepository),
                    conversionService);

    @Test
    void userOwnedSkillIsResponsibleThroughItsOwner() throws Exception {
        Skill skill = userOwned(7L, "publisher", 1L);
        stubNamespace(1L, NamespaceType.TEAM);
        stubMembership(1L, "publisher");

        assertEquals(Optional.of("publisher"), resolver.responsibleUser(skill));
        assertTrue(resolver.isResponsible(skill, "publisher"));
        assertFalse(resolver.isResponsible(skill, "someone-else"));
    }

    @Test
    void userOwnedOwnerWhoLeftKeepsTheRecordedNameButLosesResponsibility() throws Exception {
        Skill skill = userOwned(7L, "publisher", 1L);
        stubNamespace(1L, NamespaceType.TEAM);

        assertEquals(Optional.empty(), resolver.responsibleUser(skill));
        assertEquals(Optional.of("publisher"), resolver.recordedResponsibleUser(skill));
    }

    @Test
    void globalOwnerDoesNotNeedNamespaceMembership() throws Exception {
        Skill skill = userOwned(7L, "publisher", 2L);
        stubNamespace(2L, NamespaceType.GLOBAL);

        assertEquals(Optional.of("publisher"), resolver.responsibleUser(skill));
    }

    @Test
    void namespaceOwnedSkillIsResponsibleThroughItsMaintainer() throws Exception {
        Skill skill = namespaceOwned(8L, 1L, "maintainer");
        stubNamespace(1L, NamespaceType.TEAM);
        stubMembership(1L, "maintainer");

        assertEquals(Optional.of("maintainer"), resolver.responsibleUser(skill));
        assertTrue(resolver.isResponsible(skill, "maintainer"));
    }

    @Test
    void namespaceOwnedSkillWithMaintainerWhoLeftHasNoResponsibleUser() throws Exception {
        Skill skill = namespaceOwned(8L, 1L, "maintainer");
        stubNamespace(1L, NamespaceType.TEAM);

        assertEquals(Optional.empty(), resolver.responsibleUser(skill));
        assertEquals(Optional.of("maintainer"), resolver.recordedResponsibleUser(skill));
    }

    @Test
    void namespaceOwnedSkillWithoutMaintainerHasNoResponsibleUser() throws Exception {
        Skill skill = namespaceOwned(8L, 1L, null);
        stubNamespace(1L, NamespaceType.TEAM);

        assertEquals(Optional.empty(), resolver.responsibleUser(skill));
        assertEquals(Optional.empty(), resolver.recordedResponsibleUser(skill));
    }

    @Test
    void globalCopyTakesResponsibilityFromItsSource() throws Exception {
        Skill source = namespaceOwned(8L, 1L, "maintainer");
        when(skillRepository.findById(8L)).thenReturn(Optional.of(source));
        Skill copy = userOwned(9L, "github-sync-publisher", 2L);
        copy.setSourceSkillId(8L);
        stubNamespace(1L, NamespaceType.TEAM);
        stubMembership(1L, "maintainer");

        assertEquals(Optional.of("maintainer"), resolver.responsibleUser(copy));
        assertEquals(Optional.of("maintainer"), resolver.recordedResponsibleUser(copy));
    }

    @Test
    void copyWithoutSourceFallsBackToItsOwnRecord() throws Exception {
        Skill copy = userOwned(9L, "publisher", 1L);
        copy.setSourceSkillId(88L);
        when(skillRepository.findById(88L)).thenReturn(Optional.empty());
        stubNamespace(1L, NamespaceType.TEAM);
        stubMembership(1L, "publisher");

        assertEquals(Optional.of("publisher"), resolver.responsibleUser(copy));
    }

    @Test
    void sourceCycleTerminates() throws Exception {
        Skill first = userOwned(7L, "first-owner", 1L);
        Skill second = userOwned(8L, "second-owner", 1L);
        first.setSourceSkillId(8L);
        second.setSourceSkillId(7L);
        when(skillRepository.findById(anyLong())).thenAnswer(invocation -> {
            Long requested = invocation.getArgument(0);
            return requested == 7L ? Optional.of(first) : Optional.of(second);
        });
        stubNamespace(1L, NamespaceType.TEAM);
        stubMembership(1L, "first-owner");
        stubMembership(1L, "second-owner");

        // The bounded walk stops instead of looping; responsibility comes from a visited record.
        assertTrue(resolver.recordedResponsibleUser(first).isPresent());
    }

    private Skill userOwned(Long id, String ownerId, Long namespaceId) throws Exception {
        Skill skill = new Skill(namespaceId, "demo", ownerId, SkillVisibility.PUBLIC);
        setId(skill, id);
        return skill;
    }

    private Skill namespaceOwned(Long id, Long namespaceId, String maintainerId) throws Exception {
        Skill skill = Skill.namespaceOwned(namespaceId, "demo", SkillVisibility.PUBLIC);
        setId(skill, id);
        if (maintainerId != null) {
            skill.assignMaintainer(maintainerId);
        }
        return skill;
    }

    private void stubNamespace(Long id, NamespaceType type) {
        Namespace namespace = new Namespace("ns-" + id, "NS", "creator");
        namespace.setType(type);
        when(namespaceRepository.findById(id)).thenReturn(Optional.of(namespace));
    }

    private void stubMembership(Long namespaceId, String userId) {
        when(namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, userId))
                .thenReturn(Optional.of(mock(com.iflytek.skillhub.domain.namespace.NamespaceMember.class)));
    }

    private void setId(Object entity, Long id) throws Exception {
        Field idField = entity.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, id);
    }
}
