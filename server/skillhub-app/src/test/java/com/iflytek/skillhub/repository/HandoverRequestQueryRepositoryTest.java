package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.dto.handover.HandoverRequestItemResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class HandoverRequestQueryRepositoryTest {

    private static final long NAMESPACE_ID = 7L;
    private static final long SKILL_ID = 10L;
    private static final String INITIATOR = "initiator-1";
    private static final String RECIPIENT = "recipient-1";

    private SkillRepository skillRepository;
    private NamespaceRepository namespaceRepository;
    private NamespaceMemberRepository memberRepository;
    private UserAccountRepository userAccountRepository;
    private JpaHandoverRequestQueryRepository repository;

    @BeforeEach
    void setUp() {
        skillRepository = mock(SkillRepository.class);
        namespaceRepository = mock(NamespaceRepository.class);
        memberRepository = mock(NamespaceMemberRepository.class);
        userAccountRepository = mock(UserAccountRepository.class);
        repository = new JpaHandoverRequestQueryRepository(
                skillRepository, namespaceRepository, memberRepository, userAccountRepository);
    }

    @Test
    void mapsTheSkillAndParticipantFactsTheRecipientNeeds() throws Exception {
        Skill skill = skill(3);
        Namespace namespace = namespace();
        when(skillRepository.findByIdIn(anyList())).thenReturn(List.of(skill));
        when(namespaceRepository.findByIdIn(anyList())).thenReturn(List.of(namespace));
        when(userAccountRepository.findByIdIn(anyList())).thenReturn(List.of(
                new UserAccount(INITIATOR, "Initiator", null, null),
                new UserAccount(RECIPIENT, "Recipient", null, null)));
        when(skillRepository.findBySourceSkillIdIn(anyList())).thenReturn(List.of());

        Page<HandoverRequestItemResponse> page = repository.toItems(
                new PageImpl<>(List.of(request(SkillHandoverStatus.PENDING)), PageRequest.of(0, 10), 1), RECIPIENT);

        HandoverRequestItemResponse item = page.getContent().getFirst();
        assertEquals("demo", item.skillName());
        assertEquals("text-stats", item.skillSlug());
        assertEquals("team", item.namespaceSlug());
        assertEquals("Initiator", item.initiatedByName());
        assertEquals("Recipient", item.toUserDisplayName());
        assertEquals("PRIVATE", item.skillVisibility());
        assertTrue(item.canDecide());
        assertFalse(item.canCancel());
    }

    @Test
    void onlyTheInitiatorMayCancelAVoluntaryRequest() throws Exception {
        when(skillRepository.findByIdIn(anyList())).thenReturn(List.of(skill(3)));
        when(namespaceRepository.findByIdIn(anyList())).thenReturn(List.of(namespace()));
        when(userAccountRepository.findByIdIn(anyList())).thenReturn(List.of());
        when(skillRepository.findBySourceSkillIdIn(anyList())).thenReturn(List.of());

        HandoverRequestItemResponse initiatorView = repository.toItems(
                new PageImpl<>(List.of(request(SkillHandoverStatus.PENDING))), INITIATOR).getContent().getFirst();
        assertTrue(initiatorView.canCancel());
        assertFalse(initiatorView.canDecide());
    }

    @Test
    void aDecidedRequestOffersNoActions() throws Exception {
        when(skillRepository.findByIdIn(anyList())).thenReturn(List.of(skill(3)));
        when(namespaceRepository.findByIdIn(anyList())).thenReturn(List.of(namespace()));
        when(userAccountRepository.findByIdIn(anyList())).thenReturn(List.of());
        when(skillRepository.findBySourceSkillIdIn(anyList())).thenReturn(List.of());

        HandoverRequestItemResponse item = repository.toItems(
                new PageImpl<>(List.of(request(SkillHandoverStatus.ACCEPTED))), RECIPIENT).getContent().getFirst();
        assertFalse(item.canDecide());
        assertFalse(item.canCancel());
    }

    @Test
    void anExpiredPendingRequestOffersNoActions() throws Exception {
        SkillHandoverRequest expired = request(SkillHandoverStatus.PENDING);
        setField(expired, "expiresAt", Instant.now().minusSeconds(60));
        when(skillRepository.findByIdIn(anyList())).thenReturn(List.of(skill(3)));
        when(namespaceRepository.findByIdIn(anyList())).thenReturn(List.of(namespace()));
        when(userAccountRepository.findByIdIn(anyList())).thenReturn(List.of());
        when(skillRepository.findBySourceSkillIdIn(anyList())).thenReturn(List.of());

        HandoverRequestItemResponse item = repository.toItems(
                new PageImpl<>(List.of(expired)), RECIPIENT).getContent().getFirst();
        assertFalse(item.canDecide());
        assertFalse(item.canCancel());
    }

    @Test
    void aSingleRequestStaysHiddenFromUninvolvedMembers() throws Exception {
        when(memberRepository.findByNamespaceIdAndUserId(NAMESPACE_ID, "stranger"))
                .thenReturn(Optional.of(new NamespaceMember(NAMESPACE_ID, "stranger", NamespaceRole.MEMBER)));

        assertNull(repository.toItem(request(SkillHandoverStatus.PENDING), "stranger"));
    }

    @Test
    void governanceMaySeeAndCancelARecoveryRequest() throws Exception {
        SkillHandoverRequest recovery = SkillHandoverRequest.start(
                SKILL_ID, NAMESPACE_ID, SkillHandoverKind.RECOVERY, SkillOwnershipType.USER,
                INITIATOR, null, 3, RECIPIENT, INITIATOR, "owner left",
                Instant.now(), Instant.now().plusSeconds(3600));
        setId(recovery, 5L);
        when(memberRepository.findByNamespaceIdAndUserId(NAMESPACE_ID, "admin-1"))
                .thenReturn(Optional.of(new NamespaceMember(NAMESPACE_ID, "admin-1", NamespaceRole.ADMIN)));
        when(skillRepository.findByIdIn(anyList())).thenReturn(List.of(skill(3)));
        when(namespaceRepository.findByIdIn(anyList())).thenReturn(List.of(namespace()));
        when(userAccountRepository.findByIdIn(anyList())).thenReturn(List.of());
        when(skillRepository.findBySourceSkillIdIn(anyList())).thenReturn(List.of());
        when(memberRepository.findByUserId("admin-1"))
                .thenReturn(List.of(new NamespaceMember(NAMESPACE_ID, "admin-1", NamespaceRole.ADMIN)));

        HandoverRequestItemResponse item = repository.toItem(recovery, "admin-1");
        assertNotNull(item);
        assertTrue(item.canCancel());
        assertFalse(item.canDecide());
    }

    private SkillHandoverRequest request(SkillHandoverStatus status) throws Exception {
        SkillHandoverRequest request = SkillHandoverRequest.start(
                SKILL_ID, NAMESPACE_ID, SkillHandoverKind.VOLUNTARY, SkillOwnershipType.USER,
                INITIATOR, null, 3, RECIPIENT, INITIATOR, "please maintain",
                Instant.now(), Instant.now().plusSeconds(3600));
        setId(request, 1L);
        if (status == SkillHandoverStatus.ACCEPTED) {
            request.accept(RECIPIENT, Instant.now());
        }
        return request;
    }

    private static Skill skill(int revision) {
        Skill skill = new Skill(NAMESPACE_ID, "text-stats", INITIATOR, SkillVisibility.PRIVATE);
        skill.setDisplayName("demo");
        setId(skill, SKILL_ID);
        return skill;
    }

    private static Namespace namespace() {
        Namespace namespace = new Namespace("team", "Team", INITIATOR);
        setId(namespace, NAMESPACE_ID);
        return namespace;
    }

    private static void setId(Object target, Long id) {
        setField(target, "id", id);
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
