package com.iflytek.skillhub.domain.organization;

import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owns organization-domain challenge, verification, conflict and disable transitions. */
@Service
public class OrganizationDomainService {

    private final OrganizationRepository organizationRepository;
    private final OrganizationDomainRepository domainRepository;
    private final OrganizationAuthorizationService authorizationService;
    private final OrganizationDomainChallengeTokenService tokenService;

    public OrganizationDomainService(
            OrganizationRepository organizationRepository,
            OrganizationDomainRepository domainRepository,
            OrganizationAuthorizationService authorizationService,
            OrganizationDomainChallengeTokenService tokenService
    ) {
        this.organizationRepository = organizationRepository;
        this.domainRepository = domainRepository;
        this.authorizationService = authorizationService;
        this.tokenService = tokenService;
    }

    public record Change(OrganizationDomain claim, boolean changed) {}

    @Transactional(readOnly = true)
    public List<OrganizationDomain> list(String organizationId, String actorUserId) {
        requireAdministrator(organizationId, actorUserId);
        return domainRepository.findAllByOrganizationIdOrderByDomainAsc(organizationId);
    }

    @Transactional
    public OrganizationDomainChallenge issueChallenge(
            String organizationId,
            String domain,
            OrganizationDomainVerificationMethod method,
            String actorUserId,
            Instant occurredAt
    ) {
        lockForMutation(organizationId, actorUserId);
        String normalized = OrganizationDomain.normalize(domain);
        var existing = domainRepository.findByOrganizationIdAndDomain(organizationId, normalized);
        if (existing.isPresent()) {
            OrganizationDomain claim = existing.get();
            if (claim.getStatus() == OrganizationDomainStatus.DISABLED) {
                return replaceChallenge(claim, method, occurredAt);
            }
            return new OrganizationDomainChallenge(claim, null);
        }
        OrganizationDomainChallengeToken token = tokenService.issue();
        OrganizationDomain claim = OrganizationDomain.claim(organizationId, normalized, method, token.digest(), occurredAt);
        return new OrganizationDomainChallenge(domainRepository.save(claim), token.plaintext());
    }

    @Transactional
    public OrganizationDomainChallenge reissueChallenge(
            String organizationId, String domainId, long expectedVersion, String actorUserId, Instant occurredAt) {
        lockForMutation(organizationId, actorUserId);
        OrganizationDomain claim = getClaim(organizationId, domainId);
        if (claim.getVersion() != expectedVersion) {
            // Replaying the previous rotation must not invalidate the value already handed to DNS.
            if (expectedVersion >= 0 && claim.getVersion() - 1 == expectedVersion
                    && claim.getStatus() == OrganizationDomainStatus.PENDING) {
                return new OrganizationDomainChallenge(claim, null);
            }
            throw challengeChanged();
        }
        return replaceChallenge(claim, OrganizationDomainVerificationMethod.DNS_TXT, occurredAt);
    }

    private OrganizationDomainChallenge replaceChallenge(
            OrganizationDomain claim, OrganizationDomainVerificationMethod method, Instant occurredAt) {
        OrganizationDomainChallengeToken token = tokenService.issue();
        claim.reissueChallenge(method, token.digest(), occurredAt);
        return new OrganizationDomainChallenge(domainRepository.save(claim), token.plaintext());
    }

    @Transactional(readOnly = true)
    public OrganizationDomain prepareVerification(
            String organizationId, String domainId, String actorUserId, Instant occurredAt) {
        requireAdministrator(organizationId, actorUserId);
        OrganizationDomain claim = getClaim(organizationId, domainId);
        if (claim.getStatus() != OrganizationDomainStatus.VERIFIED) {
            claim.requireLiveChallenge(occurredAt);
        }
        return claim;
    }

    @Transactional
    public Change verifyAny(
            String organizationId,
            String domainId,
            long expectedVersion,
            Iterable<String> observedProofs,
            String actorUserId,
            Clock clock
    ) {
        lockForMutation(organizationId, actorUserId);
        OrganizationDomain claim = getClaim(organizationId, domainId);
        if (claim.getStatus() == OrganizationDomainStatus.VERIFIED) {
            return new Change(claim, false);
        }
        if (claim.getVersion() != expectedVersion) {
            throw challengeChanged();
        }
        Instant occurredAt = clock.instant();
        claim.requireLiveChallenge(occurredAt);
        boolean matched = false;
        if (observedProofs != null) {
            for (String observedProof : observedProofs) {
                if (tokenService.matches(observedProof, claim.challengeDigest())) {
                    matched = true;
                    break;
                }
            }
        }
        if (!matched) {
            throw new DomainConflictException(
                    "error.organization.domain.proof-mismatch"
            );
        }
        claim.verify(occurredAt);
        // The partial unique index arbitrates competing owners in different organization transactions.
        return new Change(domainRepository.save(claim), true);
    }

    @Transactional
    public Change disable(
            String organizationId,
            String domainId,
            String actorUserId,
            Instant occurredAt
    ) {
        lockForMutation(organizationId, actorUserId);
        OrganizationDomain claim = getClaim(organizationId, domainId);
        return saveChange(claim, claim.disable(occurredAt));
    }

    @Transactional
    public Change setDiscovery(
            String organizationId, String domainId, boolean enabled, String actorUserId, Instant occurredAt) {
        lockForMutation(organizationId, actorUserId);
        OrganizationDomain claim = getClaim(organizationId, domainId);
        return saveChange(claim, claim.setDiscoveryEnabled(enabled, occurredAt));
    }

    private Change saveChange(OrganizationDomain claim, boolean changed) {
        return new Change(changed ? domainRepository.save(claim) : claim, changed);
    }

    private DomainConflictException challengeChanged() {
        return new DomainConflictException("error.organization.domain.challenge.changed");
    }

    private OrganizationDomain getClaim(String organizationId, String domainId) {
        return domainRepository.findByOrganizationIdAndId(organizationId, domainId)
                .orElseThrow(() -> new DomainNotFoundException(
                        "error.organization.domain.not-found"
                ));
    }

    private void lockForMutation(String organizationId, String actorUserId) {
        // Role, membership and lifecycle changes use this same parent row. Authorize after the lock.
        organizationRepository.findByIdForWrite(requireNonBlank(organizationId, "organizationId"))
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
        requireAdministrator(organizationId, actorUserId);
    }

    private void requireAdministrator(String organizationId, String actorUserId) {
        authorizationService.requireAllowed(requireNonBlank(organizationId, "organizationId"),
                requireNonBlank(actorUserId, "actorUserId"), OrganizationAdministrativeAction.MANAGE_DOMAINS);
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new DomainBadRequestException(
                    "error.organization.domain.field.required",
                    field
            );
        }
        return value;
    }
}
