package com.iflytek.skillhub.auth.federation.association;

import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityLoginModule;
import com.iflytek.skillhub.auth.federation.core.EnterpriseIdentitySecurityEventRecorder;
import com.iflytek.skillhub.auth.federation.core.EnterpriseIdentitySecurityEventType;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationCandidates;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationPolicy;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationPolicySettings;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationStage;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationTarget;
import com.iflytek.skillhub.auth.federation.core.IdentityLoginResolution;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.federation.core.VerifiedEmail;
import com.iflytek.skillhub.domain.event.NamespaceEnrollmentIdentityEvent;
import com.iflytek.skillhub.domain.event.UserActivatedEvent;
import com.iflytek.skillhub.domain.namespace.GlobalNamespaceMembershipService;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.OrganizationDomain;
import com.iflytek.skillhub.domain.organization.OrganizationDomainRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Correlates one already-verified enterprise assertion and commits account, membership and binding
 * as one retryable transaction. Protocol/network I/O must complete before entering this service.
 */
public class EnterpriseIdentityAssociationService {

    private static final int MAX_ASSOCIATION_ATTEMPTS = 3;

    private final IdentityCoreActivation activation;
    private final ExternalIdentityRepository externalIdentities;
    private final PreProvisionedLoginSubjectRepository preProvisionedSubjects;
    private final OrganizationDomainRepository domains;
    private final OrganizationMembershipRepository memberships;
    private final OrganizationRepository organizations;
    private final UserAccountRepository accounts;
    private final GlobalNamespaceMembershipService globalMemberships;
    private final ApplicationEventPublisher events;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final EnterpriseIdentitySecurityEventRecorder securityEvents;

    public EnterpriseIdentityAssociationService(
            IdentityCoreActivation activation,
            ExternalIdentityRepository externalIdentities,
            PreProvisionedLoginSubjectRepository preProvisionedSubjects,
            OrganizationDomainRepository domains,
            OrganizationMembershipRepository memberships,
            OrganizationRepository organizations,
            UserAccountRepository accounts,
            GlobalNamespaceMembershipService globalMemberships,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager,
            Clock clock,
            EnterpriseIdentitySecurityEventRecorder securityEvents
    ) {
        this.activation = Objects.requireNonNull(activation, "activation must not be null");
        this.externalIdentities = Objects.requireNonNull(
                externalIdentities,
                "externalIdentities must not be null"
        );
        this.preProvisionedSubjects = Objects.requireNonNull(
                preProvisionedSubjects,
                "preProvisionedSubjects must not be null"
        );
        this.domains = Objects.requireNonNull(domains, "domains must not be null");
        this.memberships = Objects.requireNonNull(memberships, "memberships must not be null");
        this.organizations = Objects.requireNonNull(
                organizations,
                "organizations must not be null"
        );
        this.accounts = Objects.requireNonNull(accounts, "accounts must not be null");
        this.globalMemberships = Objects.requireNonNull(
                globalMemberships,
                "globalMemberships must not be null"
        );
        this.events = Objects.requireNonNull(events, "events must not be null");
        this.transactions = requiresNewTransactions(transactionManager);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.securityEvents = Objects.requireNonNull(
                securityEvents,
                "securityEvents must not be null"
        );
    }

    public EnterpriseIdentityAssociation associate(IdentityAssertion assertion) {
        return associate(assertion, IdentityCorrelationPolicySettings.disabled());
    }

    public EnterpriseIdentityAssociation associate(
            IdentityAssertion assertion,
            IdentityCorrelationPolicySettings policySettings
    ) {
        return associateWithAuthorityCheck(assertion, policySettings, () -> {});
    }

    /** Runs the caller's authority check before each attempt, inside the transaction that writes the association. */
    public EnterpriseIdentityAssociation associateWithAuthorityCheck(
            IdentityAssertion assertion,
            IdentityCorrelationPolicySettings policySettings,
            Runnable checkAuthority
    ) {
        Objects.requireNonNull(policySettings, "policySettings must not be null");
        if (SubjectType.SAML.equals(assertion.subject().type()) || SubjectType.GATEWAY.equals(assertion.subject().type())
                || isLdapSubject(assertion.subject().type().value())) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        }
        return Objects.requireNonNull(withAssociationRetry(assertion, checkAuthority,
                () -> associateInTransaction(assertion, policySettings, null)), "association result must not be null");
    }

    /** The unverified directory email can block duplicate account creation only. */
    public EnterpriseIdentityAssociation associateLdapWithAuthorityCheck(
            IdentityAssertion assertion, String directoryEmail, Runnable checkAuthority
    ) {
        if (!isLdapSubject(assertion.subject().type().value()) || assertion.email().isPresent()) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        }
        return withAssociationRetry(assertion, checkAuthority, () -> {
            var claim = preProvisionedSubjects.findByCoordinate(ExternalIdentityCoordinate.from(assertion));
            if (claim.filter(subject -> subject.isActive() && subject.getAdmissionGeneration() > 0).isPresent()) {
                throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
            }
            return associateInTransaction(assertion, IdentityCorrelationPolicySettings.disabled(), directoryEmail);
        });
    }

    /** A confirmation cannot fall back to an existing binding or redeem a later admission on retry. */
    public EnterpriseIdentityAssociation confirmLdapAdmission(IdentityAssertion assertion, String directoryEmail,
            String registrationId, long generation, Runnable checkAuthority) {
        if (generation <= 0 || !isLdapSubject(assertion.subject().type().value()) || assertion.email().isPresent()) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        }
        return withAssociationRetry(assertion, checkAuthority, () -> {
            var coordinate = ExternalIdentityCoordinate.from(assertion);
            if (preProvisionedSubjects.findByCoordinate(coordinate)
                    .filter(claim -> claim.isActive() && claim.isFirstLoginOnly()
                            && claim.getId().equals(registrationId) && claim.getAdmissionGeneration() == generation)
                    .isEmpty() || externalIdentities.findByCoordinate(coordinate).isPresent()) {
                throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
            }
            return associateInTransaction(assertion, IdentityCorrelationPolicySettings.disabled(), directoryEmail);
        });
    }

    /** The CAS email assertion can block duplicate account creation only. */
    public EnterpriseIdentityAssociation associateCasWithAuthorityCheck(
            IdentityAssertion assertion, String assertedEmail, Runnable checkAuthority
    ) {
        if (!SubjectType.CAS.equals(assertion.subject().type())) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        }
        return withAssociationRetry(assertion, checkAuthority, () -> associateInTransaction(
                assertion, IdentityCorrelationPolicySettings.disabled(), assertedEmail));
    }

    public EnterpriseIdentityAssociation associateGatewayWithAuthorityCheck(IdentityAssertion assertion,
            Runnable checkAuthority, Consumer<EnterpriseIdentityAssociation> onAssociated) {
        if (!SubjectType.GATEWAY.equals(assertion.subject().type()) || assertion.email().isPresent()) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        }
        return withAssociationRetry(assertion, checkAuthority, () -> {
            var result = associateInTransaction(assertion, IdentityCorrelationPolicySettings.disabled(), null);
            onAssociated.accept(result);
            return result;
        });
    }

    public EnterpriseIdentityAssociation associateSamlWithAuthorityCheck(
            IdentityAssertion assertion, String assertedEmail, Runnable checkAuthority) {
        return associateSamlWithAuthorityCheck(assertion, assertedEmail, checkAuthority, ignored -> {});
    }

    public EnterpriseIdentityAssociation associateSamlWithAuthorityCheck(IdentityAssertion assertion,
            String assertedEmail, Runnable checkAuthority, Consumer<EnterpriseIdentityAssociation> onAssociated) {
        if (!SubjectType.SAML.equals(assertion.subject().type()) || assertion.email().isPresent()) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        }
        return withAssociationRetry(assertion, checkAuthority, () -> {
            var result = associateInTransaction(assertion, IdentityCorrelationPolicySettings.disabled(), assertedEmail);
            onAssociated.accept(result);
            return result;
        });
    }

    /** Binds a verified external subject to the employee who already proved ownership of their account. */
    public void linkVerifiedActor(
            IdentityAssertion assertion, String actorUserId, String membershipId,
            long expectedMembershipAuthorityVersion, Instant proofExpiresAt, Runnable checkAuthority
    ) {
        Objects.requireNonNull(actorUserId, "actorUserId must not be null");
        Objects.requireNonNull(membershipId, "membershipId must not be null");
        Objects.requireNonNull(proofExpiresAt, "proofExpiresAt must not be null");
        withAssociationRetry(assertion, checkAuthority, () -> {
            linkActorInTransaction(assertion, actorUserId, membershipId, expectedMembershipAuthorityVersion,
                    proofExpiresAt);
            return null;
        });
    }

    private <T> T withAssociationRetry(IdentityAssertion assertion, Runnable checkAuthority, Supplier<T> associate) {
        Objects.requireNonNull(assertion, "assertion must not be null");
        Objects.requireNonNull(checkAuthority, "checkAuthority must not be null");
        if (assertion.organizationId().isEmpty()) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.ORGANIZATION_REQUIRED
            );
        }

        try {
            RuntimeException lastConflict = null;
            for (int attempt = 1; attempt <= MAX_ASSOCIATION_ATTEMPTS; attempt++) {
                try {
                    return transactions.execute(ignored -> {
                        checkAuthority.run();
                        return associate.get();
                    });
                } catch (DataIntegrityViolationException | OptimisticLockingFailureException conflict) {
                    lastConflict = conflict;
                }
            }
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.CONCURRENT_ASSOCIATION_FAILED,
                    lastConflict
            );
        } catch (EnterpriseIdentityAssociationException failure) {
            if (failure.getFailure() == EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT) {
                securityEvents.record(
                        EnterpriseIdentitySecurityEventType.IDENTITY_CORRELATION_CONFLICT,
                        assertion.organizationId().orElseThrow(),
                        assertion.connectionId(),
                        "subject:" + coordinateDigest(ExternalIdentityCoordinate.from(assertion))
                );
            }
            throw failure;
        }
    }

    private void linkActorInTransaction(
            IdentityAssertion assertion, String actorUserId, String membershipId,
            long expectedMembershipAuthorityVersion, Instant proofExpiresAt
    ) {
        SubjectType type = assertion.subject().type();
        boolean firstLoginOnly = usesFirstLoginRegistration(type.value());
        if (activation.modeFor(assertion.organizationId()) != IdentityCoreMode.ACTIVE
                || !(firstLoginOnly || SubjectType.OIDC.equals(type))) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        }
        String organizationId = assertion.organizationId().orElseThrow();
        ExternalIdentityCoordinate coordinate = ExternalIdentityCoordinate.from(assertion);
        // The authority callback holds the organization and connection locks. This account lock
        // serializes self-service links for the same actor, including ones with different subjects.
        requireUsableAccount(accounts.findLockedFreshById(actorUserId));
        // SCIM can update the membership row independently of the organization lock.
        if (!memberships.lockActiveAuthorityForRead(
                organizationId, membershipId, actorUserId, expectedMembershipAuthorityVersion)) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
        }
        if (!clock.instant().isBefore(proofExpiresAt)) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.ACCOUNT_REAUTHENTICATION_REQUIRED);
        }

        Optional<ExternalIdentity> existing = externalIdentities.findByCoordinate(coordinate);
        preProvisionedSubjects.findByCoordinate(coordinate).ifPresent(claim -> {
            if (firstLoginOnly && claim.isFirstLoginOnly() && !claim.isActive() && !claim.isConsumed()) {
                return; // An administrator withdrew the unused registration.
            }
            boolean alreadyLinked = claim.isConsumed() && existing.isPresent();
            if ((!claim.isActive() && !alreadyLinked) || !membershipId.equals(claim.getMembershipId())
                    || (claim.isFirstLoginOnly() && !alreadyLinked)) {
                throw new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
            }
        });
        if (existing.isPresent()) {
            ExternalIdentity identity = existing.orElseThrow();
            if (!actorUserId.equals(identity.getUserId())) {
                throw new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
            }
            identity.requireActive();
            requireWorkplaceMembership(coordinate, identity, membershipId);
            return;
        }
        if (externalIdentities.existsByOrganizationIdAndUserIdAndConnectionId(
                organizationId, actorUserId, coordinate.connectionId())) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
        }
        ExternalIdentity linked = externalIdentities.saveAndFlush(
                ExternalIdentity.bindMember(coordinate, actorUserId, membershipId, clock.instant()));
        if (SubjectType.CAS.equals(type)) {
            events.publishEvent(new OrganizationCasIdentityLinkedEvent(
                    actorUserId, organizationId, coordinate.connectionId(), linked.getId(), false));
        } else if (SubjectType.SAML.equals(type)) {
            events.publishEvent(new OrganizationSamlIdentityLinkedEvent(
                    actorUserId, organizationId, coordinate.connectionId(), linked.getId(), false));
        } else if (type.isWorkplace()) {
            events.publishEvent(new OrganizationWorkplaceIdentityLinkedEvent(actorUserId, organizationId,
                    coordinate.connectionId(), linked.getId(), type, false));
        } else if (!firstLoginOnly) {
            publishEnrollmentIdentity(linked, membershipId, false);
            events.publishEvent(new OrganizationOidcIdentityLinkedEvent(
                    actorUserId, organizationId, coordinate.connectionId(), linked.getId()));
        }
    }

    private EnterpriseIdentityAssociation associateInTransaction(
            IdentityAssertion assertion,
            IdentityCorrelationPolicySettings policySettings,
            String directoryEmail
    ) {
        ExternalIdentityCoordinate coordinate = ExternalIdentityCoordinate.from(assertion);
        ExternalIdentityLoginModule loginModule = new ExternalIdentityLoginModule(
                activation,
                candidates(),
                effectivePolicy(assertion, policySettings)
        );
        IdentityLoginResolution resolution = loginModule.resolve(assertion);
        if (resolution instanceof IdentityLoginResolution.Matched matched) {
            return switch (matched.stage()) {
                case EXACT_BINDING -> useExactBinding(coordinate);
                case PRE_PROVISIONED_SUBJECT -> claimPreProvisionedMembership(
                        assertion,
                        coordinate,
                        matched.target(), directoryEmail
                );
                case VERIFIED_EMAIL -> claimVerifiedEmailMembership(
                        assertion,
                        coordinate,
                        matched.target()
                );
                case JIT_PROVISIONING -> throw new IllegalStateException(
                        "JIT is a provisioning result, not a matched candidate stage"
                );
            };
        }
        if (resolution instanceof IdentityLoginResolution.ProvisionNew) {
            return provisionJitMembership(assertion, coordinate);
        }
        if (resolution instanceof IdentityLoginResolution.Conflict) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT
            );
        }
        throw new EnterpriseIdentityAssociationException(
                EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH
        );
    }

    private IdentityCorrelationPolicy effectivePolicy(
            IdentityAssertion assertion,
            IdentityCorrelationPolicySettings settings
    ) {
        boolean verifiedDomain = settings.allowsVerifiedEmailCorrelation(assertion)
                && hasVerifiedOrganizationDomain(assertion);
        return new IdentityCorrelationPolicy() {
            @Override
            public boolean allowsVerifiedEmailCorrelation(IdentityAssertion ignored) {
                return verifiedDomain;
            }

            @Override
            public boolean allowsJitProvisioning(IdentityAssertion ignored) {
                return verifiedDomain && settings.allowsJitProvisioning(assertion);
            }
        };
    }

    private boolean hasVerifiedOrganizationDomain(IdentityAssertion assertion) {
        String organizationId = assertion.organizationId().orElseThrow();
        boolean organizationActive = organizations.findByIdForUpdate(organizationId)
                .filter(organization -> organization.getStatus() == OrganizationStatus.ACTIVE)
                .isPresent();
        if (!organizationActive) {
            return false;
        }
        return assertion.email()
                .map(VerifiedEmail::value)
                .flatMap(EnterpriseIdentityAssociationService::verifiedOrganizationDomain)
                .flatMap(domains::findVerifiedByDomainForUpdate)
                .filter(domain -> domain.getOrganizationId().equals(organizationId))
                .isPresent();
    }

    private EnterpriseIdentityAssociation useExactBinding(
            ExternalIdentityCoordinate coordinate
    ) {
        String organizationId = coordinate.organizationId().orElseThrow();
        ExternalIdentity identity = externalIdentities.findByCoordinate(coordinate)
                .orElseThrow(() -> new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.BINDING_UNAVAILABLE
                ));
        identity.requireActive();
        boolean lockAccount = SubjectType.SAML.equals(coordinate.subject().type())
                || SubjectType.GATEWAY.equals(coordinate.subject().type()) || coordinate.subject().type().isWorkplace();
        UserAccount account = lockAccount ? requireUsableAccount(accounts.findLockedFreshById(identity.getUserId()))
                : requireUsableAccount(identity.getUserId());
        OrganizationMembership membership = memberships
                .findCurrentByOrganizationIdAndUserId(organizationId, account.getId())
                .filter(candidate -> candidate.getStatus() == OrganizationMembershipStatus.ACTIVE)
                .orElseThrow(() -> new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE
                ));

        requireWorkplaceMembership(coordinate, identity, membership.getId());
        if (lockAccount && !memberships.lockActiveAuthorityForRead(organizationId, membership.getId(),
                account.getId(), membership.getAuthorityVersion())) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
        }
        preProvisionedSubjects.findByCoordinate(coordinate)
                .filter(claim -> claim.isActive() || claim.isConsumed())
                .ifPresent(claim -> {
                    if (!claim.getMembershipId().equals(membership.getId())) {
                        throw new EnterpriseIdentityAssociationException(
                                EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT
                        );
                    }
                });

        identity.recordAuthentication(clock.instant());
        identity = externalIdentities.saveAndFlush(identity);
        return new EnterpriseIdentityAssociation(
                identity.getId(),
                account.getId(),
                membership.getId(),
                IdentityCorrelationStage.EXACT_BINDING,
                false
        );
    }

    private EnterpriseIdentityAssociation claimPreProvisionedMembership(
            IdentityAssertion assertion,
            ExternalIdentityCoordinate coordinate,
            IdentityCorrelationTarget target,
            String directoryEmail
    ) {
        String organizationId = coordinate.organizationId().orElseThrow();
        PreProvisionedLoginSubject claim = preProvisionedSubjects.findByCoordinate(coordinate)
                .orElseThrow(() -> new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE
                ));
        if (!target.membershipId().orElseThrow().equals(claim.getMembershipId())) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT
            );
        }
        OrganizationMembership membership = memberships
                .findByOrganizationIdAndId(organizationId, claim.getMembershipId())
                .orElseThrow(() -> new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE
                ));

        // A concurrent confirmation can commit between the initial exact lookup and this member read.
        if (claim.isFirstLoginOnly() && membership.getUserId() != null && (claim.isActive() || claim.isConsumed())
                && externalIdentities.findByCoordinate(coordinate)
                        .filter(identity -> membership.getUserId().equals(identity.getUserId())).isPresent()) {
            return useExactBinding(coordinate);
        }
        boolean firstLoginOnly = usesFirstLoginRegistration(coordinate.subject().type().value());
        if (!claim.isActive() || (firstLoginOnly && !claim.isFirstLoginOnly())) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
        }

        Instant now = clock.instant();
        boolean accountCreated;
        UserAccount account;
        if (membership.getStatus() == OrganizationMembershipStatus.PROVISIONED && membership.getUserId() == null) {
            if (firstLoginOnly && directoryEmail != null && !directoryEmail.isBlank()
                    && accounts.findByEmailIgnoreCase(directoryEmail.strip()).isPresent()) {
                throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.EXPLICIT_LINK_REQUIRED);
            }
            account = createAccount(assertion, membership);
            if (membership.getSourceType() == MembershipSourceType.DIRECTORY
                    && (SubjectType.OIDC.equals(coordinate.subject().type()) || claim.getAdmissionGeneration() > 0)) {
                // Directory writers lock the source before the membership. An exact subject claim
                // authorizes this binding; a verified email or JIT account cannot redeem an approval.
                events.publishEvent(new DirectoryMembershipBindingEvent(
                        organizationId, membership.getId(), account.getId()));
            }
            membership.activate(account.getId(), now);
            memberships.save(membership);
            accountCreated = true;
        } else if (membership.getStatus() == OrganizationMembershipStatus.ACTIVE
                && membership.getUserId() != null && !claim.isFirstLoginOnly()) {
            account = requireUsableAccount(membership.getUserId());
            accountCreated = false;
        } else {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE
            );
        }

        ExternalIdentity identity = ExternalIdentity.bindMember(coordinate, account.getId(), membership.getId(), now);
        identity = externalIdentities.saveAndFlush(identity);
        if (claim.isFirstLoginOnly()) {
            claim.consume(now);
            preProvisionedSubjects.saveAndFlush(claim);
        }
        if (accountCreated) {
            globalMemberships.ensureMember(account.getId());
            events.publishEvent(new UserActivatedEvent(
                    account.getId(),
                    assertion.loginName().orElse(account.getDisplayName()),
                    account.getEmail()
            ));
        }
        if (SubjectType.CAS.equals(coordinate.subject().type())) {
            events.publishEvent(new OrganizationCasIdentityLinkedEvent(
                    account.getId(), organizationId, coordinate.connectionId(), identity.getId(), true));
        }
        if (SubjectType.SAML.equals(coordinate.subject().type())) {
            events.publishEvent(new OrganizationSamlIdentityLinkedEvent(
                    account.getId(), organizationId, coordinate.connectionId(), identity.getId(), true));
        }
        if (coordinate.subject().type().isWorkplace()) {
            events.publishEvent(new OrganizationWorkplaceIdentityLinkedEvent(account.getId(), organizationId,
                    coordinate.connectionId(), identity.getId(), coordinate.subject().type(), true));
        }
        publishEnrollmentIdentity(identity, membership.getId(), accountCreated);
        return new EnterpriseIdentityAssociation(
                identity.getId(),
                account.getId(),
                membership.getId(),
                IdentityCorrelationStage.PRE_PROVISIONED_SUBJECT,
                accountCreated
        );
    }

    private EnterpriseIdentityAssociation claimVerifiedEmailMembership(
            IdentityAssertion assertion,
            ExternalIdentityCoordinate coordinate,
            IdentityCorrelationTarget target
    ) {
        String organizationId = coordinate.organizationId().orElseThrow();
        String membershipId = target.membershipId().orElseThrow(
                () -> new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT
                )
        );
        OrganizationMembership membership = memberships
                .findByOrganizationIdAndId(organizationId, membershipId)
                .orElseThrow(() -> new EnterpriseIdentityAssociationException(
                        EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE
                ));
        String verifiedEmail = assertion.email().orElseThrow().value();
        if (membership.getPrimaryEmail() == null
                || !membership.getPrimaryEmail().equalsIgnoreCase(verifiedEmail)) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT
            );
        }
        if (membership.getStatus() == OrganizationMembershipStatus.ACTIVE
                && membership.getUserId() != null) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.ACCOUNT_REAUTHENTICATION_REQUIRED
            );
        }
        if (membership.getStatus() != OrganizationMembershipStatus.PROVISIONED
                || membership.getUserId() != null
                || target.userId().isPresent()) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE
            );
        }
        return createAccountAssociation(
                assertion,
                coordinate,
                membership,
                IdentityCorrelationStage.VERIFIED_EMAIL
        );
    }

    private EnterpriseIdentityAssociation provisionJitMembership(
            IdentityAssertion assertion,
            ExternalIdentityCoordinate coordinate
    ) {
        String organizationId = coordinate.organizationId().orElseThrow();
        String verifiedEmail = assertion.email().orElseThrow().value();
        String displayName = firstPresent(
                assertion.displayName(),
                assertion.loginName()
        ).orElse(verifiedEmail.substring(0, verifiedEmail.lastIndexOf('@')));
        requireBounded(displayName, 128, "displayName");
        OrganizationMembership membership = OrganizationMembership.provisioned(
                organizationId,
                MembershipSourceType.JIT,
                jitSourceId(coordinate),
                displayName,
                verifiedEmail,
                clock.instant()
        );
        membership = memberships.save(membership);
        return createAccountAssociation(
                assertion,
                coordinate,
                membership,
                IdentityCorrelationStage.JIT_PROVISIONING
        );
    }

    private EnterpriseIdentityAssociation createAccountAssociation(
            IdentityAssertion assertion,
            ExternalIdentityCoordinate coordinate,
            OrganizationMembership membership,
            IdentityCorrelationStage stage
    ) {
        Instant now = clock.instant();
        UserAccount account = createAccount(assertion, membership);
        membership.activate(account.getId(), now);
        memberships.save(membership);
        ExternalIdentity identity = externalIdentities.saveAndFlush(
                ExternalIdentity.bind(coordinate, account.getId(), now)
        );
        globalMemberships.ensureMember(account.getId());
        events.publishEvent(new UserActivatedEvent(
                account.getId(),
                assertion.loginName().orElse(account.getDisplayName()),
                account.getEmail()
        ));
        publishEnrollmentIdentity(identity, membership.getId(), true);
        return new EnterpriseIdentityAssociation(
                identity.getId(),
                account.getId(),
                membership.getId(),
                stage,
                true
        );
    }

    private void publishEnrollmentIdentity(ExternalIdentity identity, String membershipId, boolean accountCreated) {
        if (usesFirstLoginRegistration(identity.getSubjectType())) {
            return;
        }
        events.publishEvent(new NamespaceEnrollmentIdentityEvent.EnterpriseBinding(identity.getUserId(),
                identity.getOrganizationId(), membershipId, identity.getId(), accountCreated));
    }

    private static boolean isLdapSubject(String type) {
        return LdapDirectoryType.SUBJECT_TYPES.contains(type);
    }

    private static void requireWorkplaceMembership(ExternalIdentityCoordinate coordinate, ExternalIdentity identity,
                                                    String membershipId) {
        if (coordinate.subject().type().isWorkplace() && !membershipId.equals(identity.getWorkplaceMembershipId())) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
        }
    }

    private static boolean usesFirstLoginRegistration(String type) {
        return isLdapSubject(type) || SubjectType.CAS.value().equals(type)
                || SubjectType.GATEWAY.value().equals(type)
                || SubjectType.SAML.value().equals(type) || SubjectType.FEISHU.value().equals(type)
                || SubjectType.DINGTALK.value().equals(type) || SubjectType.WECOM.value().equals(type);
    }

    private UserAccount createAccount(
            IdentityAssertion assertion,
            OrganizationMembership membership
    ) {
        String displayName = firstPresent(
                optional(membership.getDisplayName()),
                assertion.displayName(),
                assertion.loginName()
        ).orElse("Enterprise user");
        String email = assertion.email().map(VerifiedEmail::value).orElse(null);
        String avatarUrl = assertion.avatarUrl().orElse(null);
        requireBounded(displayName, 128, "displayName");
        requireBoundedNullable(avatarUrl, 512, "avatarUrl");
        UserAccount account = new UserAccount(
                "usr_" + UUID.randomUUID(),
                displayName,
                email,
                avatarUrl
        );
        return accounts.save(account);
    }

    private UserAccount requireUsableAccount(String userId) {
        return requireUsableAccount(accounts.findById(userId));
    }

    private UserAccount requireUsableAccount(Optional<UserAccount> candidate) {
        UserAccount account = candidate.orElseThrow(() -> new EnterpriseIdentityAssociationException(
                EnterpriseIdentityAssociationFailure.ACCOUNT_UNAVAILABLE
        ));
        if (!account.isActive()
                || account.isSystemAccount()
                || account.getMergedToUserId() != null) {
            throw new EnterpriseIdentityAssociationException(
                    EnterpriseIdentityAssociationFailure.ACCOUNT_UNAVAILABLE
            );
        }
        return account;
    }

    private IdentityCorrelationCandidates candidates() {
        return new IdentityCorrelationCandidates() {
            @Override
            public List<IdentityCorrelationTarget> findExactBinding(
                    ExternalIdentityCoordinate coordinate
            ) {
                return externalIdentities.findByCoordinate(coordinate)
                        .map(identity -> List.of(IdentityCorrelationTarget.account(
                                identity.getUserId()
                        )))
                        .orElseGet(List::of);
            }

            @Override
            public List<IdentityCorrelationTarget> findPreProvisionedSubject(
                    ExternalIdentityCoordinate coordinate
            ) {
                return preProvisionedSubjects.findByCoordinate(coordinate)
                        .map(subject -> List.of(IdentityCorrelationTarget.membership(
                                subject.getMembershipId()
                        )))
                        .orElseGet(List::of);
            }

            @Override
            public List<IdentityCorrelationTarget> findByVerifiedEmail(
                    String organizationId,
                    VerifiedEmail email
            ) {
                return memberships.findIdentityCorrelationCandidatesByPrimaryEmail(
                                organizationId,
                                email.value()
                        ).stream()
                        .map(membership -> membership.getUserId() == null
                                ? IdentityCorrelationTarget.membership(membership.getId())
                                : IdentityCorrelationTarget.linked(
                                        membership.getUserId(),
                                        membership.getId()
                                ))
                        .toList();
            }
        };
    }

    private static Optional<String> verifiedOrganizationDomain(String email) {
        int separator = email.lastIndexOf('@');
        if (separator < 1 || separator == email.length() - 1) {
            return Optional.empty();
        }
        try {
            return Optional.of(OrganizationDomain.normalizeOwnershipKey(email.substring(separator + 1)));
        } catch (DomainBadRequestException invalidDomain) {
            return Optional.empty();
        }
    }

    private static String jitSourceId(ExternalIdentityCoordinate coordinate) {
        return "jit:" + coordinateDigest(coordinate);
    }

    private static String coordinateDigest(ExternalIdentityCoordinate coordinate) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateDigest(digest, coordinate.connectionId());
            updateDigest(digest, coordinate.issuer().toString());
            updateDigest(digest, coordinate.subject().type().value());
            updateDigest(digest, coordinate.subject().value());
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(digest.digest());
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static void updateDigest(MessageDigest digest, String value) {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(encoded.length).array());
        digest.update(encoded);
    }

    @SafeVarargs
    private static Optional<String> firstPresent(Optional<String>... candidates) {
        for (Optional<String> candidate : candidates) {
            if (candidate.isPresent()) {
                return candidate;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> optional(String value) {
        return Optional.ofNullable(value).filter(text -> !text.isBlank());
    }

    private static void requireBounded(String value, int maximum, String field) {
        if (value.isBlank() || value.length() > maximum) {
            throw new IllegalArgumentException(field + " is outside its persistence bounds");
        }
    }

    private static void requireBoundedNullable(String value, int maximum, String field) {
        if (value != null && value.length() > maximum) {
            throw new IllegalArgumentException(field + " is outside its persistence bounds");
        }
    }

    private static TransactionOperations requiresNewTransactions(
            PlatformTransactionManager transactionManager
    ) {
        TransactionTemplate transaction = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager must not be null")
        );
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return transaction;
    }
}
