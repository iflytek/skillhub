package com.iflytek.skillhub.auth.merge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.iflytek.skillhub.auth.entity.ApiToken;
import com.iflytek.skillhub.auth.entity.IdentityBinding;
import com.iflytek.skillhub.auth.entity.Role;
import com.iflytek.skillhub.auth.entity.UserRoleBinding;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.local.LocalCredential;
import com.iflytek.skillhub.auth.local.LocalCredentialRepository;
import com.iflytek.skillhub.auth.repository.ApiTokenRepository;
import com.iflytek.skillhub.auth.repository.IdentityBindingRepository;
import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberService;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AccountMergeServiceTest {

    @Mock
    private AccountMergeRequestRepository mergeRequestRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private LocalCredentialRepository localCredentialRepository;
    @Mock
    private IdentityBindingRepository identityBindingRepository;
    @Mock
    private UserRoleBindingRepository userRoleBindingRepository;
    @Mock
    private ApiTokenRepository apiTokenRepository;
    @Mock
    private NamespaceMemberRepository namespaceMemberRepository;
    @Mock
    private NamespaceRepository namespaceRepository;
    @Mock
    private NamespaceMemberService namespaceMemberService;
    @Mock
    private SkillRepository skillRepository;
    @Mock
    private SkillHandoverService handoverService;
    @Mock
    private AuditLogService auditLogService;
    private AccountMergeService service;
    private Clock clock;

    @BeforeEach
    void setUp() {
        clock = Clock.fixed(Instant.parse("2026-03-18T00:00:00Z"), ZoneOffset.UTC);
        service = new AccountMergeService(
            mergeRequestRepository,
            userAccountRepository,
            localCredentialRepository,
            identityBindingRepository,
            userRoleBindingRepository,
            apiTokenRepository,
            namespaceMemberRepository,
            namespaceRepository,
            namespaceMemberService,
            skillRepository,
            handoverService,
            auditLogService,
            clock
        );
    }

    @Test
    void initiate_withLocalUsername_createsPendingRequest() {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "secondary@example.com", null);
        LocalCredential secondaryCredential = new LocalCredential("usr_secondary", "secondary", "hash");
        given(userAccountRepository.findById("usr_primary")).willReturn(Optional.of(primary));
        given(localCredentialRepository.findByUsernameIgnoreCase("secondary")).willReturn(Optional.of(secondaryCredential));
        given(userAccountRepository.findById("usr_secondary")).willReturn(Optional.of(secondary));
        given(mergeRequestRepository.findBySecondaryUserIdAndStatus("usr_secondary", AccountMergeRequest.STATUS_PENDING))
            .willReturn(Optional.empty());
        given(localCredentialRepository.findByUserId("usr_primary")).willReturn(Optional.empty());
        given(localCredentialRepository.findByUserId("usr_secondary")).willReturn(Optional.of(secondaryCredential));
        given(mergeRequestRepository.save(any(AccountMergeRequest.class))).willAnswer(invocation -> invocation.getArgument(0));

        var result = service.initiate("usr_primary", "secondary");

        assertThat(result.secondaryUserId()).isEqualTo("usr_secondary");
        assertThat(result.expiresAt()).isEqualTo(Instant.parse("2026-03-18T00:30:00Z"));
        org.mockito.ArgumentCaptor<AccountMergeRequest> saved = org.mockito.ArgumentCaptor.forClass(AccountMergeRequest.class);
        verify(mergeRequestRepository).save(saved.capture());
        assertThat(saved.getValue().getVerificationToken()).isNull();
    }

    @Test
    void initiate_cancelsExpiredPendingRequestBeforeRetry() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", null, null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", null, null);
        LocalCredential credential = new LocalCredential("usr_secondary", "secondary", "hash");
        AccountMergeRequest expired = request("usr_primary", "usr_secondary", null);
        expired.setTokenExpiresAt(Instant.parse("2026-03-17T23:59:00Z"));
        given(userAccountRepository.findById("usr_primary")).willReturn(Optional.of(primary));
        given(localCredentialRepository.findByUsernameIgnoreCase("secondary")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_secondary")).willReturn(Optional.of(secondary));
        given(mergeRequestRepository.findBySecondaryUserIdAndStatus("usr_secondary", AccountMergeRequest.STATUS_PENDING))
            .willReturn(Optional.of(expired));
        given(localCredentialRepository.findByUserId("usr_primary")).willReturn(Optional.empty());
        given(localCredentialRepository.findByUserId("usr_secondary")).willReturn(Optional.of(credential));
        given(mergeRequestRepository.saveAndFlush(expired)).willReturn(expired);
        given(mergeRequestRepository.save(any(AccountMergeRequest.class))).willAnswer(invocation -> invocation.getArgument(0));

        service.initiate("usr_primary", "secondary");

        assertThat(expired.getStatus()).isEqualTo(AccountMergeRequest.STATUS_CANCELLED);
        verify(mergeRequestRepository).saveAndFlush(expired);
    }

    @Test
    void verify_marksRequestVerifiedForSecondaryAccount() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");

        given(mergeRequestRepository.findLockedById(7L)).willReturn(Optional.of(request));
        given(userAccountRepository.findById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findById("usr_secondary")).willReturn(Optional.of(secondary));
        given(mergeRequestRepository.save(any(AccountMergeRequest.class))).willAnswer(invocation -> invocation.getArgument(0));

        service.verify("usr_secondary", 7L);

        assertThat(request.getStatus()).isEqualTo(AccountMergeRequest.STATUS_VERIFIED);
        assertThat(request.getTokenExpiresAt()).isEqualTo(Instant.parse("2026-03-18T00:30:00Z"));
        verify(mergeRequestRepository).save(request);
    }

    @Test
    void verify_rejectsInitiatorEvenWhenTheyKnowTheRequestId() throws Exception {
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        given(mergeRequestRepository.findLockedById(7L)).willReturn(Optional.of(request));

        assertThatThrownBy(() -> service.verify("usr_primary", 7L))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.merge.requestNotFound");
        assertThat(request.getStatus()).isEqualTo(AccountMergeRequest.STATUS_PENDING);
    }

    @Test
    void approvalDetails_showsDestinationOnlyToSecondaryAccount() throws Exception {
        AccountMergeRequest request = request("usr_primary", "usr_secondary", null);
        given(mergeRequestRepository.findById(7L)).willReturn(Optional.of(request));
        given(userAccountRepository.findById("usr_primary"))
            .willReturn(Optional.of(new UserAccount("usr_primary", "Primary Name", null, null)));
        given(userAccountRepository.findById("usr_secondary"))
            .willReturn(Optional.of(new UserAccount("usr_secondary", "Secondary Name", null, null)));

        var details = service.getApprovalDetails("usr_secondary", 7L);
        assertThat(details.primaryUserId()).isEqualTo("usr_primary");
        assertThat(details.primaryDisplayName()).isEqualTo("Primary Name");
        assertThatThrownBy(() -> service.getApprovalDetails("usr_other", 7L))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.merge.requestNotFound");
    }

    @Test
    void confirm_migratesBindingsRolesAndMembershipsButRevokesSecondaryTokens() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        Role role = mock(Role.class);
        given(role.getCode()).willReturn("AUDITOR");
        UserRoleBinding secondaryRole = new UserRoleBinding("usr_secondary", role);
        IdentityBinding binding = new IdentityBinding("usr_secondary", "github", "gh_123", "secondary");
        ApiToken token = new ApiToken("usr_secondary", "cli", "sk_123", "hash", "[]");
        NamespaceMember secondaryMembership = new NamespaceMember(1L, "usr_secondary", NamespaceRole.ADMIN);

        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));
        given(userAccountRepository.findLockedFreshById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findLockedFreshById("usr_secondary")).willReturn(Optional.of(secondary));
        given(mergeRequestRepository.save(any(AccountMergeRequest.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(identityBindingRepository.findByUserId("usr_secondary")).willReturn(List.of(binding));
        given(apiTokenRepository.findByUserId("usr_secondary")).willReturn(List.of(token));
        given(userRoleBindingRepository.findByUserId("usr_primary")).willReturn(List.of());
        given(userRoleBindingRepository.findByUserId("usr_secondary")).willReturn(List.of(secondaryRole));
        given(namespaceMemberRepository.findByUserId("usr_secondary")).willReturn(List.of(secondaryMembership));
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "usr_primary")).willReturn(Optional.empty());
        given(localCredentialRepository.findByUserId("usr_primary")).willReturn(Optional.empty());
        given(localCredentialRepository.findByUserId("usr_secondary")).willReturn(Optional.empty());

        service.confirm("usr_primary", 7L);

        assertThat(binding.getUserId()).isEqualTo("usr_primary");
        assertThat(token.getUserId()).isEqualTo("usr_secondary");
        assertThat(token.getSubjectId()).isEqualTo("usr_secondary");
        assertThat(token.getRevokedAt()).isEqualTo(Instant.parse("2026-03-18T00:00:00Z"));
        assertThat(secondaryMembership.getUserId()).isEqualTo("usr_primary");
        assertThat(secondary.getStatus()).isEqualTo(com.iflytek.skillhub.domain.user.UserStatus.MERGED);
        assertThat(secondary.getMergedToUserId()).isEqualTo("usr_primary");
        verify(namespaceMemberService).recordSourceAccessLossForUser(
            "usr_secondary", List.of(), "usr_primary", NamespaceMemberService.REASON_ACCOUNT_MERGED);
        verify(handoverService).invalidateForAccountStatus(
            "usr_secondary", NamespaceMemberService.REASON_ACCOUNT_MERGED);
        verify(auditLogService).record(
            eq("usr_primary"), eq("ACCOUNT_MERGED"), eq("ACCOUNT_MERGE_REQUEST"), eq(7L),
            isNull(), isNull(), isNull(), any(String.class));
        assertThat(request.getStatus()).isEqualTo(AccountMergeRequest.STATUS_COMPLETED);
        assertThat(request.getCompletedAt()).isEqualTo(Instant.parse("2026-03-18T00:00:00Z"));
        assertThat(request.getVerificationToken()).isNull();
        verify(userRoleBindingRepository).save(any(UserRoleBinding.class));
        verify(userRoleBindingRepository).deleteAll(List.of(secondaryRole));
    }

    @Test
    void confirm_transfersOwnershipAndMaintainerInMigratedManualNamespaces() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        NamespaceMember secondaryMembership = new NamespaceMember(1L, "usr_secondary", NamespaceRole.ADMIN);
        Skill owned = new Skill(1L, "owned", "usr_secondary", SkillVisibility.NAMESPACE_ONLY);
        setId(owned, 10L);
        Skill maintained = Skill.namespaceOwned(1L, "maintained", SkillVisibility.PUBLIC);
        maintained.assignMaintainer("usr_secondary");
        setId(maintained, 11L);

        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));
        given(userAccountRepository.findLockedFreshById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findLockedFreshById("usr_secondary")).willReturn(Optional.of(secondary));
        given(mergeRequestRepository.save(any(AccountMergeRequest.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(namespaceMemberRepository.findByUserId("usr_secondary")).willReturn(List.of(secondaryMembership));
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "usr_primary")).willReturn(Optional.empty());
        given(localCredentialRepository.findByUserId("usr_primary")).willReturn(Optional.empty());
        given(localCredentialRepository.findByUserId("usr_secondary")).willReturn(Optional.empty());
        given(skillRepository.findByOwnerId("usr_secondary")).willReturn(List.of(owned));
        given(skillRepository.findByMaintainerId("usr_secondary")).willReturn(List.of(maintained));
        given(skillRepository.findLockedById(10L)).willReturn(Optional.of(owned));
        given(skillRepository.findLockedById(11L)).willReturn(Optional.of(maintained));

        service.confirm("usr_primary", 7L);

        assertThat(owned.getOwnerId()).isEqualTo("usr_primary");
        assertThat(owned.getOwnershipRevision()).isEqualTo(1);
        assertThat(maintained.getMaintainerId()).isEqualTo("usr_primary");
        assertThat(maintained.getOwnershipRevision()).isEqualTo(2);
        verify(skillRepository).save(owned);
        verify(skillRepository).save(maintained);
        verify(skillRepository).flush();
    }

    @Test
    void confirm_doesNotTouchAStaleCandidateAfterTakingTheSkillLock() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        NamespaceMember secondaryMembership = new NamespaceMember(1L, "usr_secondary", NamespaceRole.ADMIN);
        Skill staleCandidate = new Skill(1L, "stale", "usr_secondary", SkillVisibility.NAMESPACE_ONLY);
        setId(staleCandidate, 10L);
        staleCandidate.transferUserOwnershipTo("usr_other");

        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));
        given(userAccountRepository.findLockedFreshById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findLockedFreshById("usr_secondary")).willReturn(Optional.of(secondary));
        given(mergeRequestRepository.save(any(AccountMergeRequest.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(namespaceMemberRepository.findByUserId("usr_secondary")).willReturn(List.of(secondaryMembership));
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "usr_primary")).willReturn(Optional.empty());
        given(skillRepository.findByOwnerId("usr_secondary")).willReturn(List.of(staleCandidate));
        given(skillRepository.findLockedById(10L)).willReturn(Optional.of(staleCandidate));

        service.confirm("usr_primary", 7L);

        assertThat(staleCandidate.getOwnerId()).isEqualTo("usr_other");
        verify(skillRepository, never()).save(staleCandidate);
        verify(skillRepository, never()).findByNamespaceIdAndSlug(any(), any());
    }

    @Test
    void confirm_rejectsOwnershipCollisionBeforeChangingSkill() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        NamespaceMember secondaryMembership = new NamespaceMember(1L, "usr_secondary", NamespaceRole.MEMBER);
        Skill owned = new Skill(1L, "same-slug", "usr_secondary", SkillVisibility.PUBLIC);
        setId(owned, 10L);
        Skill primaryOwned = new Skill(1L, "same-slug", "usr_primary", SkillVisibility.PUBLIC);
        setId(primaryOwned, 11L);

        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));
        given(userAccountRepository.findLockedFreshById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findLockedFreshById("usr_secondary")).willReturn(Optional.of(secondary));
        given(namespaceMemberRepository.findByUserId("usr_secondary")).willReturn(List.of(secondaryMembership));
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "usr_primary")).willReturn(Optional.empty());
        given(skillRepository.findByOwnerId("usr_secondary")).willReturn(List.of(owned));
        given(skillRepository.findLockedById(10L)).willReturn(Optional.of(owned));
        given(skillRepository.findByNamespaceIdAndSlug(1L, "same-slug"))
                .willReturn(List.of(owned, primaryOwned));

        assertThatThrownBy(() -> service.confirm("usr_primary", 7L))
                .isInstanceOf(AuthFlowException.class)
                .hasMessageContaining("error.auth.merge.skillOwnershipConflict");

        assertThat(owned.getOwnerId()).isEqualTo("usr_secondary");
        verify(skillRepository, never()).save(owned);
    }

    @Test
    void confirm_rejectsMixedOwnershipCollisionBeforeChangingSkills() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        NamespaceMember secondaryMembership = new NamespaceMember(1L, "usr_secondary", NamespaceRole.MEMBER);
        Skill secondaryOwned = new Skill(1L, "same-slug", "usr_secondary", SkillVisibility.PUBLIC);
        setId(secondaryOwned, 10L);
        Skill primaryMaintained = Skill.namespaceOwned(1L, "same-slug", SkillVisibility.PUBLIC);
        primaryMaintained.assignMaintainer("usr_primary");
        setId(primaryMaintained, 11L);

        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));
        given(userAccountRepository.findLockedFreshById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findLockedFreshById("usr_secondary")).willReturn(Optional.of(secondary));
        given(namespaceMemberRepository.findByUserId("usr_secondary")).willReturn(List.of(secondaryMembership));
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "usr_primary")).willReturn(Optional.empty());
        given(skillRepository.findByOwnerId("usr_secondary")).willReturn(List.of(secondaryOwned));
        given(skillRepository.findLockedById(10L)).willReturn(Optional.of(secondaryOwned));
        given(skillRepository.findByNamespaceIdAndSlug(1L, "same-slug"))
                .willReturn(List.of(secondaryOwned, primaryMaintained));

        assertThatThrownBy(() -> service.confirm("usr_primary", 7L))
                .isInstanceOf(AuthFlowException.class)
                .hasMessageContaining("error.auth.merge.skillOwnershipConflict");

        assertThat(secondaryOwned.getOwnerId()).isEqualTo("usr_secondary");
        verify(skillRepository, never()).save(secondaryOwned);
    }

    @Test
    void confirm_rejectsMaintainedNamespaceOwnedCollisionWithPrimarySkill() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        NamespaceMember secondaryMembership = new NamespaceMember(1L, "usr_secondary", NamespaceRole.MEMBER);
        Skill secondaryMaintained = Skill.namespaceOwned(1L, "same-slug", SkillVisibility.PUBLIC);
        secondaryMaintained.assignMaintainer("usr_secondary");
        setId(secondaryMaintained, 10L);
        Skill primaryOwned = new Skill(1L, "same-slug", "usr_primary", SkillVisibility.PUBLIC);
        setId(primaryOwned, 11L);

        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));
        given(userAccountRepository.findLockedFreshById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findLockedFreshById("usr_secondary")).willReturn(Optional.of(secondary));
        given(namespaceMemberRepository.findByUserId("usr_secondary")).willReturn(List.of(secondaryMembership));
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "usr_primary")).willReturn(Optional.empty());
        given(skillRepository.findByMaintainerId("usr_secondary")).willReturn(List.of(secondaryMaintained));
        given(skillRepository.findLockedById(10L)).willReturn(Optional.of(secondaryMaintained));
        given(skillRepository.findByNamespaceIdAndSlug(1L, "same-slug"))
                .willReturn(List.of(secondaryMaintained, primaryOwned));

        assertThatThrownBy(() -> service.confirm("usr_primary", 7L))
                .isInstanceOf(AuthFlowException.class)
                .hasMessageContaining("error.auth.merge.skillOwnershipConflict");

        assertThat(secondaryMaintained.getMaintainerId()).isEqualTo("usr_secondary");
        verify(skillRepository, never()).save(secondaryMaintained);
    }

    @Test
    void confirm_revokesMergedAndPromotedTeamAutoPublicationThroughSharedRevocation() throws Exception {
        UserAccount primary = new UserAccount("usr_primary", "primary", "primary@example.com", null);
        UserAccount secondary = new UserAccount("usr_secondary", "secondary", "", null);
        AccountMergeRequest request = request("usr_primary", "usr_secondary", "encoded");
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        NamespaceMember moved = new NamespaceMember(1L, "usr_secondary", NamespaceRole.MEMBER);
        NamespaceMember overlapping = new NamespaceMember(2L, "usr_secondary", NamespaceRole.ADMIN);
        NamespaceMember primaryMember = new NamespaceMember(2L, "usr_primary", NamespaceRole.MEMBER);

        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));
        given(userAccountRepository.findLockedFreshById("usr_primary")).willReturn(Optional.of(primary));
        given(userAccountRepository.findLockedFreshById("usr_secondary")).willReturn(Optional.of(secondary));
        given(mergeRequestRepository.save(any(AccountMergeRequest.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(namespaceMemberRepository.findByUserId("usr_secondary")).willReturn(List.of(moved, overlapping));
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(1L, "usr_primary")).willReturn(Optional.empty());
        given(namespaceMemberRepository.findByNamespaceIdAndUserId(2L, "usr_primary")).willReturn(Optional.of(primaryMember));

        service.confirm("usr_primary", 7L);

        verify(namespaceMemberService).revokeForEligibilityLoss(moved, "usr_primary",
            NamespaceMemberService.REASON_ACCOUNT_MERGED);
        verify(namespaceMemberService).revokeForEligibilityLoss(overlapping, "usr_primary",
            NamespaceMemberService.REASON_ACCOUNT_MERGED);
        verify(namespaceMemberService).revokeForEligibilityLoss(primaryMember, "usr_primary",
            NamespaceMemberService.REASON_ROLE_CHANGED);
        assertThat(moved.getUserId()).isEqualTo("usr_primary");
        assertThat(primaryMember.getRole()).isEqualTo(NamespaceRole.ADMIN);
    }

    @Test
    void verify_rejectsExpiredApproval() throws Exception {
        AccountMergeRequest request = request("usr_primary", "usr_secondary", null);
        request.setTokenExpiresAt(Instant.parse("2026-03-17T23:59:00Z"));
        given(mergeRequestRepository.findLockedById(7L)).willReturn(Optional.of(request));

        assertThatThrownBy(() -> service.verify("usr_secondary", 7L))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.merge.tokenExpired");

        verify(identityBindingRepository, never()).saveAll(any());
    }

    @Test
    void confirm_rejectsExpiredApprovalWithoutMigratingData() throws Exception {
        AccountMergeRequest request = request("usr_primary", "usr_secondary", null);
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        request.setTokenExpiresAt(Instant.parse("2026-03-17T23:59:00Z"));
        given(mergeRequestRepository.findByIdAndPrimaryUserId(7L, "usr_primary")).willReturn(Optional.of(request));

        assertThatThrownBy(() -> service.confirm("usr_primary", 7L))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.merge.tokenExpired");
        verify(identityBindingRepository, never()).saveAll(any());
    }

    @Test
    void cancel_allowsSecondaryAccountToRevokeApproval() throws Exception {
        AccountMergeRequest request = request("usr_primary", "usr_secondary", null);
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        given(mergeRequestRepository.findLockedById(7L)).willReturn(Optional.of(request));
        given(mergeRequestRepository.save(request)).willReturn(request);

        service.cancel("usr_secondary", 7L);

        assertThat(request.getStatus()).isEqualTo(AccountMergeRequest.STATUS_CANCELLED);
        verify(mergeRequestRepository).save(request);
    }

    @Test
    void cancel_rejectsUnrelatedAccountWithoutChangingState() throws Exception {
        AccountMergeRequest request = request("usr_primary", "usr_secondary", null);
        given(mergeRequestRepository.findLockedById(7L)).willReturn(Optional.of(request));

        assertThatThrownBy(() -> service.cancel("usr_other", 7L))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.merge.requestNotFound");
        assertThat(request.getStatus()).isEqualTo(AccountMergeRequest.STATUS_PENDING);
        verify(mergeRequestRepository, never()).save(any());
    }

    private AccountMergeRequest request(String primaryUserId, String secondaryUserId, String token) throws Exception {
        AccountMergeRequest request = new AccountMergeRequest(
            primaryUserId,
            secondaryUserId,
            token,
            Instant.now(clock).plusSeconds(600)
        );
        Field idField = AccountMergeRequest.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(request, 7L);
        return request;
    }

    private void setId(Skill skill, long id) throws Exception {
        Field idField = Skill.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(skill, id);
    }
}
