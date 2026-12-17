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
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberService;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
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
import java.util.Optional;
import java.util.Set;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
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
    private final MergeIdentityRepository identities;
    private final AuditLogService audit;
    private final ApplicationEventPublisher events;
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
                               MergeIdentityRepository identities,
                               AuditLogService audit,
                               ApplicationEventPublisher events,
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
        this.identities = identities;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    public record InitiationResult(Long mergeRequestId, String secondaryUserId, Instant expiresAt) {}

    public record ApprovalDetails(Long mergeRequestId, String primaryUserId, String primaryDisplayName, Instant expiresAt) {}

    public record MergeAttempt(String actor, String action, Long id) {}
    public record OpenRequest(long mergeRequestId, boolean primary, String otherUserId, boolean verified,
                              Instant expiresAt, boolean restricted) {}
    public record Overview(String userId, String displayName, List<String> identifiers, boolean restricted,
                           List<OpenRequest> requests) {}

    @Transactional(readOnly = true)
    public Overview overview(String actor) {
        UserAccount user = loadActiveUser(actor);
        var requests = mergeRequestRepository.findOpen(actor, currentTime());
        Set<String> participants = new HashSet<>();
        participants.add(actor);
        for (var request : requests) {
            participants.add(request.getPrimaryUserId());
            participants.add(request.getSecondaryUserId());
        }
        Set<String> restricted = identities.enterpriseAccounts(participants);
        var identifiers = new java.util.ArrayList<String>();
        localCredentialRepository.findByUserId(actor).ifPresent(c -> identifiers.add(c.getUsername()));
        identityBindingRepository.findByUserId(actor).forEach(b -> identifiers.add(b.getProviderCode() + ":" + b.getSubject()));
        var open = requests.stream().map(r -> {
            boolean primary = actor.equals(r.getPrimaryUserId());
            String other = primary ? r.getSecondaryUserId() : r.getPrimaryUserId();
            boolean blocked = restricted.contains(actor) || restricted.contains(other);
            return new OpenRequest(r.getId(), primary, blocked ? null : other,
                    AccountMergeRequest.STATUS_VERIFIED.equals(r.getStatus()), r.getTokenExpiresAt(), blocked);
        }).toList();
        return new Overview(actor, user.getDisplayName(), identifiers, restricted.contains(actor), open);
    }

    private MergeAttempt start(String actor, String action, Long id) {
        var attempt = new MergeAttempt(actor, action, id);
        events.publishEvent(attempt);
        return attempt;
    }

    private void completed(MergeAttempt attempt, Long id) {
        audit.record(attempt.actor(), attempt.action(), "ACCOUNT_MERGE_REQUEST", id, MDC.get("requestId"), null, null, null);
    }

    @Transactional
    public InitiationResult initiate(String primaryUserId, String secondaryIdentifier) {
        var attempt = start(primaryUserId, "ACCOUNT_MERGE_INITIATE", null);
        String secondaryId = resolveSecondaryUserId(secondaryIdentifier);
        // Existing requests are always locked before user rows, just as in verify/confirm.
        var pending = mergeRequestRepository.findBySecondaryUserIdAndStatus(secondaryId, AccountMergeRequest.STATUS_PENDING);
        lockAndValidate(primaryUserId, secondaryId);
        // A missing row cannot be locked. Another initiator may have committed while we
        // waited on the account. Never acquire a new request lock after the account locks.
        boolean conflict = pending.map(r -> r.getTokenExpiresAt() != null && r.getTokenExpiresAt().isAfter(currentTime()))
                .orElseGet(() -> mergeRequestRepository.existsBySecondaryUserIdAndStatus(
                        secondaryId, AccountMergeRequest.STATUS_PENDING));
        if (conflict) {
            throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.pendingExists");
        }
        pending.ifPresent(existing -> {
            existing.setStatus(AccountMergeRequest.STATUS_CANCELLED);
            existing.setVerificationToken(null);
            mergeRequestRepository.saveAndFlush(existing);
        });

        Optional<LocalCredential> primaryCredential = localCredentialRepository.findByUserId(primaryUserId);
        Optional<LocalCredential> secondaryCredential = localCredentialRepository.findByUserId(secondaryId);
        if (primaryCredential.isPresent() && secondaryCredential.isPresent()) {
            throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.localCredentialConflict");
        }

        AccountMergeRequest request = new AccountMergeRequest(
            primaryUserId,
            secondaryId,
            null,
            currentTime().plus(Duration.ofMinutes(30))
        );
        request = mergeRequestRepository.save(request);
        completed(attempt, request.getId());
        return new InitiationResult(request.getId(), secondaryId, request.getTokenExpiresAt());
    }

    @Transactional(readOnly = true)
    public ApprovalDetails getApprovalDetails(String secondaryUserId, Long mergeRequestId) {
        AccountMergeRequest request = loadPendingApproval(secondaryUserId, mergeRequestId);
        UserAccount primaryUser = loadActiveUser(request.getPrimaryUserId());
        return new ApprovalDetails(request.getId(), primaryUser.getId(), primaryUser.getDisplayName(), request.getTokenExpiresAt());
    }

    @Transactional
    public void verify(String secondaryUserId, Long mergeRequestId) {
        var attempt = start(secondaryUserId, "ACCOUNT_MERGE_VERIFY", mergeRequestId);
        AccountMergeRequest request = loadPendingApproval(secondaryUserId, mergeRequestId, true);
        request.setStatus(AccountMergeRequest.STATUS_VERIFIED);
        request.setTokenExpiresAt(currentTime().plus(Duration.ofMinutes(30)));
        request.setVerificationToken(null);
        mergeRequestRepository.save(request);
        completed(attempt, request.getId());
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
        checkExpiry(request);
        if (lock) {
            lockAndValidate(request.getPrimaryUserId(), secondaryUserId);
            checkExpiry(request);
        } else {
            validateMergePair(loadActiveUser(request.getPrimaryUserId()), loadActiveUser(secondaryUserId));
        }
        return request;
    }

    @Transactional
    public void confirm(String primaryUserId, Long mergeRequestId) {
        var attempt = start(primaryUserId, "ACCOUNT_MERGE_CONFIRM", mergeRequestId);
        AccountMergeRequest request = mergeRequestRepository.findByIdAndPrimaryUserId(mergeRequestId, primaryUserId)
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound"));
        if (!AccountMergeRequest.STATUS_VERIFIED.equals(request.getStatus())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.requestNotVerified");
        }
        checkExpiry(request);
        String secondaryUserId = request.getSecondaryUserId();
        var pair = lockAndValidate(primaryUserId, secondaryUserId);
        UserAccount primaryUser = pair.primary();
        UserAccount secondaryUser = pair.secondary();
        checkExpiry(request);

        identities.movePublicShadows(primaryUserId, secondaryUserId);
        migrateIdentityBindings(primaryUser.getId(), secondaryUser.getId());
        revokeSecondaryApiTokens(secondaryUser.getId());
        migrateUserRoles(primaryUser.getId(), secondaryUser.getId());
        migrateNamespaceMemberships(primaryUser.getId(), secondaryUser.getId());
        migrateLocalCredential(primaryUser.getId(), secondaryUser.getId());

        if ((primaryUser.getEmail() == null || primaryUser.getEmail().isBlank())
            && secondaryUser.getEmail() != null && !secondaryUser.getEmail().isBlank()) {
            primaryUser.setEmail(secondaryUser.getEmail());
        }
        userAccountRepository.save(primaryUser);

        secondaryUser.setStatus(UserStatus.MERGED);
        secondaryUser.setMergedToUserId(primaryUser.getId());
        userAccountRepository.save(secondaryUser);

        request.setStatus(AccountMergeRequest.STATUS_COMPLETED);
        request.setCompletedAt(currentTime());
        request.setVerificationToken(null);
        mergeRequestRepository.save(request);
        completed(attempt, request.getId());
    }

    @Transactional
    public void cancel(String actorUserId, Long mergeRequestId) {
        var attempt = start(actorUserId, "ACCOUNT_MERGE_CANCEL", mergeRequestId);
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
            completed(attempt, request.getId());
        }
    }

    private String resolveSecondaryUserId(String identifier) {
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
            return binding.getUserId();
        }

        LocalCredential credential = localCredentialRepository.findByUsernameIgnoreCase(normalized.toLowerCase(Locale.ROOT))
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.secondaryNotFound"));
        return credential.getUserId();
    }

    private UserAccount loadActiveUser(String userId) {
        UserAccount user = userAccountRepository.findById(userId)
            .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.primaryNotFound"));
        if (!user.isActive() || user.isSystemAccount() || user.getMergedToUserId() != null) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.primaryNotActive");
        }
        return user;
    }

    private record Pair(UserAccount primary, UserAccount secondary) {}

    private Pair lockAndValidate(String primaryId, String secondaryId) {
        boolean primaryFirst = primaryId.compareTo(secondaryId) < 0;
        UserAccount first = lockUser(primaryFirst ? primaryId : secondaryId);
        UserAccount second = lockUser(primaryFirst ? secondaryId : primaryId);
        Pair pair = primaryFirst ? new Pair(first, second) : new Pair(second, first);
        validateMergePair(pair.primary(), pair.secondary());
        return pair;
    }

    private UserAccount lockUser(String id) {
        return userAccountRepository.findLockedFreshById(id)
                .orElseThrow(() -> new AuthFlowException(HttpStatus.NOT_FOUND, "error.auth.merge.requestNotFound"));
    }

    private void checkExpiry(AccountMergeRequest request) {
        if (request.getTokenExpiresAt() == null || !request.getTokenExpiresAt().isAfter(currentTime())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.tokenExpired");
        }
    }

    private void validateMergePair(UserAccount primaryUser, UserAccount secondaryUser) {
        if (primaryUser.getId().equals(secondaryUser.getId())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.sameAccount");
        }
        if (!identities.enterpriseAccounts(List.of(primaryUser.getId(), secondaryUser.getId())).isEmpty()) {
            throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.enterpriseRestricted");
        }
        if (!primaryUser.isActive() || primaryUser.isSystemAccount() || primaryUser.getMergedToUserId() != null) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.auth.merge.primaryNotActive");
        }
        if (!secondaryUser.isActive() || secondaryUser.isSystemAccount() || secondaryUser.getMergedToUserId() != null) {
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

    private void migrateNamespaceMemberships(String primaryUserId, String secondaryUserId) {
        List<NamespaceMember> secondaryMemberships = namespaceMemberRepository.findByUserId(secondaryUserId);
        secondaryMemberships.stream().map(NamespaceMember::getNamespaceId).distinct().sorted()
            .forEach(namespaceRepository::findLockedById);
        for (NamespaceMember secondaryMembership : secondaryMemberships) {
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
