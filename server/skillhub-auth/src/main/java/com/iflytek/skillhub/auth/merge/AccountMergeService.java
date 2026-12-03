package com.iflytek.skillhub.auth.merge;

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
import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberService;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.domain.user.UserStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates account merge requests and consolidates credentials, bindings,
 * roles, memberships, and tokens into a single primary user.
 */
@Service
public class AccountMergeService {

    private static final Comparator<NamespaceRole> NAMESPACE_ROLE_ORDER = Comparator.comparingInt(role -> switch (role) {
        case MEMBER -> 0;
        case ADMIN -> 1;
        case OWNER -> 2;
    });

    private final AccountMergeRequestRepository mergeRequestRepository;
    private final UserAccountRepository userAccountRepository;
    private final LocalCredentialRepository localCredentialRepository;
    private final IdentityBindingRepository identityBindingRepository;
    private final UserRoleBindingRepository userRoleBindingRepository;
    private final ApiTokenRepository apiTokenRepository;
    private final NamespaceMemberRepository namespaceMemberRepository;
    private final NamespaceRepository namespaceRepository;
    private final NamespaceMemberService namespaceMemberService;
    private final SkillRepository skillRepository;
    private final SkillHandoverService handoverService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    public AccountMergeService(AccountMergeRequestRepository mergeRequestRepository,
                               UserAccountRepository userAccountRepository,
                               LocalCredentialRepository localCredentialRepository,
                               IdentityBindingRepository identityBindingRepository,
                               UserRoleBindingRepository userRoleBindingRepository,
                               ApiTokenRepository apiTokenRepository,
                               NamespaceMemberRepository namespaceMemberRepository,
                               NamespaceRepository namespaceRepository,
                               NamespaceMemberService namespaceMemberService,
                               SkillRepository skillRepository,
                               SkillHandoverService handoverService,
                               AuditLogService auditLogService,
                               Clock clock) {
        this.mergeRequestRepository = mergeRequestRepository;
        this.userAccountRepository = userAccountRepository;
        this.localCredentialRepository = localCredentialRepository;
        this.identityBindingRepository = identityBindingRepository;
        this.userRoleBindingRepository = userRoleBindingRepository;
        this.apiTokenRepository = apiTokenRepository;
        this.namespaceMemberRepository = namespaceMemberRepository;
        this.namespaceRepository = namespaceRepository;
        this.namespaceMemberService = namespaceMemberService;
        this.skillRepository = skillRepository;
        this.handoverService = handoverService;
        this.auditLogService = auditLogService;
        this.clock = clock;
    }

    public record InitiationResult(Long mergeRequestId, String secondaryUserId, Instant expiresAt) {}

    public record ApprovalDetails(Long mergeRequestId, String primaryUserId, String primaryDisplayName, Instant expiresAt) {}

    @Transactional
    public InitiationResult initiate(String primaryUserId, String secondaryIdentifier) {
        UserAccount primaryUser = loadActiveUser(primaryUserId);
        UserAccount secondaryUser = resolveSecondaryUser(secondaryIdentifier);
        validateMergePair(primaryUser, secondaryUser);

        mergeRequestRepository.findBySecondaryUserIdAndStatus(secondaryUser.getId(), AccountMergeRequest.STATUS_PENDING)
            .ifPresent(existing -> {
                if (existing.getTokenExpiresAt() != null && !existing.getTokenExpiresAt().isBefore(currentTime())) {
                    throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.pendingExists");
                }
                existing.setStatus(AccountMergeRequest.STATUS_CANCELLED);
                existing.setVerificationToken(null);
                mergeRequestRepository.saveAndFlush(existing);
            });

        Optional<LocalCredential> primaryCredential = localCredentialRepository.findByUserId(primaryUserId);
        Optional<LocalCredential> secondaryCredential = localCredentialRepository.findByUserId(secondaryUser.getId());
        if (primaryCredential.isPresent() && secondaryCredential.isPresent()) {
            throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.localCredentialConflict");
        }

        AccountMergeRequest request = new AccountMergeRequest(
            primaryUserId,
            secondaryUser.getId(),
            null,
            currentTime().plus(Duration.ofMinutes(30))
        );
        request = mergeRequestRepository.save(request);
        return new InitiationResult(request.getId(), secondaryUser.getId(), request.getTokenExpiresAt());
    }

    @Transactional(readOnly = true)
    public ApprovalDetails getApprovalDetails(String secondaryUserId, Long mergeRequestId) {
        AccountMergeRequest request = loadPendingApproval(secondaryUserId, mergeRequestId);
        UserAccount primaryUser = loadActiveUser(request.getPrimaryUserId());
        return new ApprovalDetails(request.getId(), primaryUser.getId(), primaryUser.getDisplayName(), request.getTokenExpiresAt());
    }

    @Transactional
    public void verify(String secondaryUserId, Long mergeRequestId) {
        AccountMergeRequest request = loadPendingApproval(secondaryUserId, mergeRequestId, true);
        loadActiveUser(request.getPrimaryUserId());
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        request.setTokenExpiresAt(currentTime().plus(Duration.ofMinutes(30)));
        request.setVerificationToken(null);
        mergeRequestRepository.save(request);
    }

    private AccountMergeRequest loadPendingApproval(String secondaryUserId, Long mergeRequestId) {
        return loadPendingApproval(secondaryUserId, mergeRequestId, false);
    }

    private AccountMergeRequest loadPendingApproval(String secondaryUserId, Long mergeRequestId, boolean lock) {
        AccountMergeRequest request = (lock
            ? mergeRequestRepository.findLockedById(mergeRequestId)
            : mergeRequestRepository.findById(mergeRequestId))
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound"));
        if (!request.getSecondaryUserId().equals(secondaryUserId)) {
            throw new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound");
        }
        if (!AccountMergeRequest.STATUS_PENDING.equals(request.getStatus())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.requestNotPending");
        }
        if (request.getTokenExpiresAt() == null || request.getTokenExpiresAt().isBefore(currentTime())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.tokenExpired");
        }
        UserAccount secondaryUser = loadActiveUser(secondaryUserId);
        UserAccount primaryUser = loadActiveUser(request.getPrimaryUserId());
        validateMergePair(primaryUser, secondaryUser);
        return request;
    }

    @Transactional
    public void confirm(String primaryUserId, Long mergeRequestId) {
        AccountMergeRequest request = mergeRequestRepository.findByIdAndPrimaryUserId(mergeRequestId, primaryUserId)
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound"));
        if (!AccountMergeRequest.STATUS_VERIFIED.equals(request.getStatus())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.requestNotVerified");
        }
        if (request.getTokenExpiresAt() == null || request.getTokenExpiresAt().isBefore(currentTime())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.tokenExpired");
        }

        String secondaryUserId = request.getSecondaryUserId();
        String firstUserId = primaryUserId.compareTo(secondaryUserId) < 0 ? primaryUserId : secondaryUserId;
        String secondUserId = primaryUserId.compareTo(secondaryUserId) < 0 ? secondaryUserId : primaryUserId;
        UserAccount firstUser = userAccountRepository.findLockedFreshById(firstUserId)
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound"));
        UserAccount secondUser = userAccountRepository.findLockedFreshById(secondUserId)
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound"));
        UserAccount primaryUser = firstUser.getId().equals(primaryUserId) ? firstUser : secondUser;
        UserAccount secondaryUser = firstUser.getId().equals(secondaryUserId) ? firstUser : secondUser;
        if (primaryUser.getStatus() != UserStatus.ACTIVE) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.primaryNotActive");
        }
        validateMergePair(primaryUser, secondaryUser);

        List<NamespaceMember> secondaryMemberships = namespaceMemberRepository.findByUserId(secondaryUser.getId());
        Set<Long> manualNamespaceIds = new TreeSet<>();
        secondaryMemberships.stream()
                .map(NamespaceMember::getNamespaceId)
                .forEach(manualNamespaceIds::add);
        List<Long> effectiveSourceNamespaces =
                namespaceMemberService.findEffectiveSourceGrantedNamespaceIds(secondaryUser.getId());
        Set<Long> affectedNamespaceIds = new TreeSet<>(manualNamespaceIds);
        affectedNamespaceIds.addAll(effectiveSourceNamespaces);
        affectedNamespaceIds.forEach(namespaceRepository::findLockedById);

        migrateIdentityBindings(primaryUser.getId(), secondaryUser.getId());
        revokeSecondaryApiTokens(secondaryUser.getId());
        migrateUserRoles(primaryUser.getId(), secondaryUser.getId());
        migrateNamespaceMemberships(primaryUser.getId(), secondaryMemberships);
        migrateSkillOwnership(primaryUser.getId(), secondaryUser.getId(), manualNamespaceIds);
        migrateLocalCredential(primaryUser.getId(), secondaryUser.getId());

        if ((primaryUser.getEmail() == null || primaryUser.getEmail().isBlank())
            && secondaryUser.getEmail() != null && !secondaryUser.getEmail().isBlank()) {
            primaryUser.setEmail(secondaryUser.getEmail());
        }
        userAccountRepository.save(primaryUser);

        secondaryUser.setStatus(UserStatus.MERGED);
        secondaryUser.setMergedToUserId(primaryUser.getId());
        userAccountRepository.save(secondaryUser);
        userAccountRepository.flush();
        handoverService.invalidateForAccountStatus(
                secondaryUser.getId(), NamespaceMemberService.REASON_ACCOUNT_MERGED);
        namespaceMemberService.recordSourceAccessLossForUser(
                secondaryUser.getId(),
                effectiveSourceNamespaces.stream()
                        .filter(namespaceId -> !manualNamespaceIds.contains(namespaceId))
                        .toList(),
                primaryUser.getId(),
                NamespaceMemberService.REASON_ACCOUNT_MERGED
        );

        request.setStatus(AccountMergeRequest.STATUS_COMPLETED);
        request.setCompletedAt(currentTime());
        request.setVerificationToken(null);
        auditLogService.record(
                primaryUser.getId(),
                "ACCOUNT_MERGED",
                "ACCOUNT_MERGE_REQUEST",
                request.getId(),
                null,
                null,
                null,
                AuditDetail.builder()
                        .put("primaryUserId", primaryUser.getId())
                        .put("secondaryUserId", secondaryUser.getId())
                        .put("requestId", request.getId())
                        .build());
        mergeRequestRepository.save(request);
    }

    @Transactional
    public void cancel(String actorUserId, Long mergeRequestId) {
        AccountMergeRequest request = mergeRequestRepository.findLockedById(mergeRequestId)
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound"));
        if (!actorUserId.equals(request.getPrimaryUserId()) && !actorUserId.equals(request.getSecondaryUserId())) {
            throw new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound");
        }
        if (AccountMergeRequest.STATUS_COMPLETED.equals(request.getStatus())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.requestNotPending");
        }
        if (!AccountMergeRequest.STATUS_CANCELLED.equals(request.getStatus())) {
            request.setStatus(AccountMergeRequest.STATUS_CANCELLED);
            request.setVerificationToken(null);
            mergeRequestRepository.save(request);
        }
    }

    private UserAccount resolveSecondaryUser(String identifier) {
        String normalized = identifier == null ? "" : identifier.trim();
        if (normalized.isBlank()) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.identifierRequired");
        }
        if (normalized.contains(":")) {
            String[] parts = normalized.split(":", 2);
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.identifierInvalid");
            }
            IdentityBinding binding = identityBindingRepository.findByProviderCodeAndSubject(parts[0], parts[1])
                .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.secondaryNotFound"));
            return userAccountRepository.findById(binding.getUserId())
                .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.secondaryNotFound"));
        }

        LocalCredential credential = localCredentialRepository.findByUsernameIgnoreCase(normalized.toLowerCase(Locale.ROOT))
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.secondaryNotFound"));
        return userAccountRepository.findById(credential.getUserId())
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.secondaryNotFound"));
    }

    private UserAccount loadActiveUser(String userId) {
        UserAccount user = userAccountRepository.findById(userId)
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.primaryNotFound"));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.primaryNotActive");
        }
        return user;
    }

    private void validateMergePair(UserAccount primaryUser, UserAccount secondaryUser) {
        if (primaryUser.getId().equals(secondaryUser.getId())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.sameAccount");
        }
        if (secondaryUser.getStatus() != UserStatus.ACTIVE) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.secondaryNotActive");
        }
    }

    private void migrateIdentityBindings(String primaryUserId, String secondaryUserId) {
        List<IdentityBinding> bindings = identityBindingRepository.findByUserId(secondaryUserId);
        for (IdentityBinding binding : bindings) {
            binding.setUserId(primaryUserId);
        }
        identityBindingRepository.saveAll(bindings);
    }

    private void revokeSecondaryApiTokens(String secondaryUserId) {
        List<ApiToken> tokens = apiTokenRepository.findByUserId(secondaryUserId);
        for (ApiToken token : tokens) {
            if (token.getRevokedAt() == null) {
                token.setRevokedAt(currentTime());
            }
        }
        apiTokenRepository.saveAll(tokens);
    }

    private void migrateUserRoles(String primaryUserId, String secondaryUserId) {
        Set<String> primaryRoleCodes = new HashSet<>();
        for (UserRoleBinding binding : userRoleBindingRepository.findByUserId(primaryUserId)) {
            primaryRoleCodes.add(binding.getRole().getCode());
        }

        List<UserRoleBinding> secondaryBindings = userRoleBindingRepository.findByUserId(secondaryUserId);
        for (UserRoleBinding binding : secondaryBindings) {
            Role role = binding.getRole();
            if (!primaryRoleCodes.contains(role.getCode())) {
                userRoleBindingRepository.save(new UserRoleBinding(primaryUserId, role));
                primaryRoleCodes.add(role.getCode());
            }
        }
        userRoleBindingRepository.deleteAll(secondaryBindings);
    }

    private void migrateNamespaceMemberships(
            String primaryUserId,
            List<NamespaceMember> secondaryMemberships
    ) {
        for (NamespaceMember secondaryMembership : secondaryMemberships) {
            String secondaryUserId = secondaryMembership.getUserId();
            Optional<NamespaceMember> existingPrimaryMembership = namespaceMemberRepository
                .findByNamespaceIdAndUserId(secondaryMembership.getNamespaceId(), primaryUserId);
            // A grant identifies one member's accepted submissions; it never follows a merged account.
            // Revocation hands pending eligible work to normal review now and audits the confirmer.
            namespaceMemberService.revokeForEligibilityLoss(secondaryMembership, primaryUserId,
                NamespaceMemberService.REASON_ACCOUNT_MERGED);
            if (existingPrimaryMembership.isPresent()) {
                NamespaceMember primaryMembership = existingPrimaryMembership.get();
                if (NAMESPACE_ROLE_ORDER.compare(secondaryMembership.getRole(), primaryMembership.getRole()) > 0) {
                    // The surviving membership leaves MEMBER, so its own grant ends too.
                    namespaceMemberService.revokeForEligibilityLoss(primaryMembership, primaryUserId,
                        NamespaceMemberService.REASON_ROLE_CHANGED);
                    primaryMembership.setRole(secondaryMembership.getRole());
                    namespaceMemberRepository.save(primaryMembership);
                }
                namespaceMemberRepository.deleteByNamespaceIdAndUserId(
                    secondaryMembership.getNamespaceId(),
                    secondaryUserId
                );
            } else {
                secondaryMembership.setUserId(primaryUserId);
                namespaceMemberRepository.save(secondaryMembership);
            }
        }
    }

    private void migrateSkillOwnership(
            String primaryUserId,
            String secondaryUserId,
            Set<Long> namespaceIds
    ) {
        if (namespaceIds.isEmpty()) {
            return;
        }
        Map<Long, Skill> candidates = new TreeMap<>();
        skillRepository.findByOwnerId(secondaryUserId).stream()
                .filter(skill -> skill.getId() != null)
                .filter(skill -> skill.getSourceSkillId() == null)
                .filter(skill -> namespaceIds.contains(skill.getNamespaceId()))
                .forEach(skill -> candidates.put(skill.getId(), skill));
        skillRepository.findByMaintainerId(secondaryUserId).stream()
                .filter(skill -> skill.getId() != null)
                .filter(skill -> skill.getSourceSkillId() == null)
                .filter(skill -> namespaceIds.contains(skill.getNamespaceId()))
                .forEach(skill -> candidates.put(skill.getId(), skill));

        Map<Long, Skill> lockedCandidates = new TreeMap<>();
        for (Long candidateId : candidates.keySet()) {
            skillRepository.findLockedById(candidateId)
                    .filter(skill -> skill.getSourceSkillId() == null)
                    .filter(skill -> namespaceIds.contains(skill.getNamespaceId()))
                    .filter(skill -> secondaryUserId.equals(skill.getOwnerId())
                            || secondaryUserId.equals(skill.getMaintainerId()))
                    .ifPresent(skill -> lockedCandidates.put(candidateId, skill));
        }
        assertNoTransferredResponsibilityConflict(primaryUserId, lockedCandidates);

        for (Skill skill : lockedCandidates.values()) {
            if (secondaryUserId.equals(skill.getOwnerId())) {
                skill.transferUserOwnershipTo(primaryUserId);
            }
            if (secondaryUserId.equals(skill.getMaintainerId())) {
                skill.assignMaintainer(primaryUserId);
            }
            skillRepository.save(skill);
        }
        skillRepository.flush();
    }

    private void assertNoTransferredResponsibilityConflict(
            String primaryUserId,
            Map<Long, Skill> lockedCandidates
    ) {
        for (Skill candidate : lockedCandidates.values()) {
            List<Skill> sameSlug = skillRepository.findByNamespaceIdAndSlug(
                    candidate.getNamespaceId(), candidate.getSlug());
            for (Skill other : sameSlug) {
                if (other.getId().equals(candidate.getId())) {
                    continue;
                }
                boolean otherTransfersToPrimary = lockedCandidates.containsKey(other.getId());
                boolean primaryAlreadyResponsible = primaryUserId.equals(other.getOwnerId())
                        || primaryUserId.equals(other.getMaintainerId());
                if (otherTransfersToPrimary || primaryAlreadyResponsible) {
                    throw new AuthFlowException(
                            HttpStatus.CONFLICT,
                            "error.auth.merge.skillOwnershipConflict"
                    );
                }
            }
        }
    }

    private void migrateLocalCredential(String primaryUserId, String secondaryUserId) {
        Optional<LocalCredential> primaryCredential = localCredentialRepository.findByUserId(primaryUserId);
        Optional<LocalCredential> secondaryCredential = localCredentialRepository.findByUserId(secondaryUserId);
        if (primaryCredential.isPresent() && secondaryCredential.isPresent()) {
            throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.localCredentialConflict");
        }
        secondaryCredential.ifPresent(credential -> {
            credential.setUserId(primaryUserId);
            localCredentialRepository.save(credential);
        });
    }

    private Instant currentTime() {
        return Instant.now(clock);
    }
}
