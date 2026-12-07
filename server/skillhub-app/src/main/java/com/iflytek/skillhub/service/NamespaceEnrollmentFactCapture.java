package com.iflytek.skillhub.service;

import com.iflytek.skillhub.domain.event.NamespaceEnrollmentIdentityEvent;
import com.iflytek.skillhub.service.NamespaceEnrollmentEligibility.Proof;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Freezes first facts and their eligible policy revisions in the identity write transaction. */
@Component
public class NamespaceEnrollmentFactCapture {
    private final EntityManager entities;
    private final NamedParameterJdbcTemplate jdbc;
    private final NamespaceEnrollmentEligibility eligibility;
    private final NamespaceEnrollmentGate gate;
    private final ApplicationEventPublisher events;

    public NamespaceEnrollmentFactCapture(EntityManager entities, NamedParameterJdbcTemplate jdbc,
                                          NamespaceEnrollmentEligibility eligibility, NamespaceEnrollmentGate gate,
                                          ApplicationEventPublisher events) {
        this.entities = entities;
        this.jdbc = jdbc;
        this.eligibility = eligibility;
        this.gate = gate;
        this.events = events;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void capture(NamespaceEnrollmentIdentityEvent event) {
        if (!gate.capturesFacts()) {
            return;
        }
        // Some callers have only saved managed entities; JDBC must see those writes in this transaction.
        entities.flush();
        if (event instanceof NamespaceEnrollmentIdentityEvent.Pending pending) {
            rememberRegistration(pending.userId(), null);
            return;
        }
        if (event instanceof NamespaceEnrollmentIdentityEvent.PublicRegistration registration && !registration.activated()) {
            rememberRegistration(registration.userId(), publicProof(registration));
            return;
        }

        boolean automatic = gate.lockEnabledSince().isPresent();
        List<Long> facts = new ArrayList<>(2);
        switch (event) {
            case NamespaceEnrollmentIdentityEvent.Activated activated ->
                    insertActivation(activated.userId(), null, automatic).ifPresent(facts::add);
            case NamespaceEnrollmentIdentityEvent.Approved approved -> {
                Optional<Proof> registration = registration(approved.userId());
                if (approved.wasPending() || registration.isPresent()) {
                    insertActivation(approved.userId(), registration.orElse(null), automatic).ifPresent(facts::add);
                }
            }
            case NamespaceEnrollmentIdentityEvent.PublicRegistration registration ->
                    insertActivation(registration.userId(), publicProof(registration), automatic).ifPresent(facts::add);
            case NamespaceEnrollmentIdentityEvent.EnterpriseBinding enterprise -> {
                Proof proof = eligibility.enterpriseBinding(enterprise.userId(), enterprise.organizationId(),
                        enterprise.membershipId(), enterprise.bindingId()).orElse(null);
                if (enterprise.activated()) {
                    insertActivation(enterprise.userId(), proof, automatic).ifPresent(facts::add);
                }
                if (proof != null) {
                    insertOrganizationBinding(enterprise, proof, automatic).ifPresent(facts::add);
                }
            }
            case NamespaceEnrollmentIdentityEvent.Pending ignored -> { }
        }
        if (!automatic) {
            return;
        }
        List<Long> work = new ArrayList<>();
        for (long factId : facts) {
            work.addAll(queueTargets(factId));
        }
        if (!work.isEmpty()) {
            events.publishEvent(new WorkReady(List.copyOf(work)));
        }
    }

    private Proof publicProof(NamespaceEnrollmentIdentityEvent.PublicRegistration registration) {
        return eligibility.publicRegistration(registration.userId(), registration.providerCode(), registration.bindingId())
                .orElse(null);
    }

    private void rememberRegistration(String userId, Proof proof) {
        jdbc.update("""
                INSERT INTO namespace_enrollment_registration
                    (user_id, source_key, public_binding_id, external_identity_id,
                     public_binding_lifecycle, external_identity_lifecycle)
                VALUES (:userId, :sourceKey, :publicBindingId, :identityId, :publicLifecycle, :identityLifecycle)
                ON CONFLICT (user_id) DO NOTHING
                """, proofParameters(userId, proof));
    }

    private Optional<Proof> registration(String userId) {
        return jdbc.query("""
                SELECT source_key, public_binding_id, external_identity_id,
                       public_binding_lifecycle, external_identity_lifecycle,
                       NULL AS membership_id, NULL AS membership_lifecycle
                FROM namespace_enrollment_registration WHERE user_id = :userId
                """, new MapSqlParameterSource("userId", userId),
                (rs, row) -> NamespaceEnrollmentEligibility.mapProof(rs)).stream().findFirst();
    }

    private Optional<Long> insertActivation(String userId, Proof proof, boolean automatic) {
        return jdbc.queryForList("""
                INSERT INTO namespace_enrollment_fact
                    (user_id, kind, source_key, organization_member_id, external_identity_id, public_binding_id,
                     membership_lifecycle, external_identity_lifecycle, public_binding_lifecycle,
                     occurred_at, automatic_eligible)
                VALUES (:userId, 'ACTIVATION', :sourceKey, :membershipId, :identityId, :publicBindingId,
                        :membershipLifecycle, :identityLifecycle, :publicLifecycle, clock_timestamp(), :automatic)
                ON CONFLICT DO NOTHING RETURNING id
                """, proofParameters(userId, proof).addValue("automatic", automatic), Long.class).stream().findFirst();
    }

    private Optional<Long> insertOrganizationBinding(NamespaceEnrollmentIdentityEvent.EnterpriseBinding enterprise,
                                                     Proof proof, boolean automatic) {
        return jdbc.queryForList("""
                INSERT INTO namespace_enrollment_fact
                    (user_id, organization_id, kind, source_key, organization_member_id, external_identity_id,
                     membership_lifecycle, external_identity_lifecycle, occurred_at, automatic_eligible)
                SELECT :userId, :organizationId, 'ORGANIZATION_BINDING', :sourceKey, :membershipId, :identityId,
                       :membershipLifecycle, :identityLifecycle, clock_timestamp(), :automatic
                WHERE NOT EXISTS (
                    SELECT 1 FROM external_identity history
                    WHERE history.organization_id = :organizationId AND history.user_id = :userId
                      AND history.subject_type = 'oidc' AND history.id <> :identityId
                )
                ON CONFLICT DO NOTHING RETURNING id
                """, proofParameters(enterprise.userId(), proof).addValue("organizationId", enterprise.organizationId())
                .addValue("automatic", automatic), Long.class).stream().findFirst();
    }

    private List<Long> queueTargets(long factId) {
        return jdbc.queryForList("""
                INSERT INTO namespace_enrollment_work (fact_id, policy_id, revision, namespace_id)
                SELECT f.id, p.id, p.revision, t.namespace_id
                FROM namespace_enrollment_fact f
                JOIN namespace_enrollment_policy p ON p.status = 'ENABLED' AND p.enabled_at <= f.occurred_at
                JOIN namespace_enrollment_target t ON t.policy_id = p.id AND t.claimed AND t.removed_at IS NULL
                WHERE f.id = :factId AND f.automatic_eligible AND (
                    (f.kind = 'ORGANIZATION_BINDING' AND p.scope = 'ORGANIZATION' AND p.organization_id = f.organization_id)
                    OR (f.kind = 'ACTIVATION' AND p.scope = 'ALL_ACCOUNTS')
                    OR (f.kind = 'ACTIVATION' AND p.scope = 'EXTERNAL_SOURCES' AND EXISTS (
                        SELECT 1 FROM namespace_enrollment_source s
                        WHERE s.policy_id = p.id AND s.source_key = f.source_key
                    ))
                )
                ON CONFLICT DO NOTHING RETURNING id
                """, new MapSqlParameterSource("factId", factId), Long.class);
    }

    private static MapSqlParameterSource proofParameters(String userId, Proof proof) {
        return new MapSqlParameterSource("userId", userId)
                .addValue("sourceKey", proof == null ? null : proof.sourceKey())
                .addValue("membershipId", proof == null ? null : proof.organizationMemberId())
                .addValue("identityId", proof == null ? null : proof.externalIdentityId())
                .addValue("publicBindingId", proof == null ? null : proof.publicBindingId())
                .addValue("membershipLifecycle", proof == null ? null : proof.membershipLifecycle())
                .addValue("identityLifecycle", proof == null ? null : proof.externalIdentityLifecycle())
                .addValue("publicLifecycle", proof == null ? null : proof.publicBindingLifecycle());
    }

    record WorkReady(List<Long> workIds) { }
}
