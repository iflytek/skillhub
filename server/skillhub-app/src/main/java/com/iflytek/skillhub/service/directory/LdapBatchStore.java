package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.service.directory.LdapSyncStore.conflict;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.dto.LdapSyncDtos.Batch;
import com.iflytek.skillhub.dto.LdapSyncDtos.BatchRow;
import com.iflytek.skillhub.dto.LdapSyncDtos.Context;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Set-based eligibility and conditional writes on the same PostgreSQL rows as single registrations. */
@Repository
class LdapBatchStore {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    LdapBatchStore(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    record Member(String id, String label, String login, String subject, String contact, String primaryEmail,
                  long version, String reference, String blocked, String registrationId, long generation) {}
    record Checked(Batch batch, String fingerprint) {}
    record Grant(String id, long generation) {}

    private JdbcClient.StatementSpec query(Context c, String sql) {
        return jdbc.sql(sql).param("org", c.organizationId()).param("source", c.connectionId())
                .param("login", c.loginConnectionId()).param("issuer", "urn:skillhub:ldap:" + c.authority())
                .param("type", c.subjectType());
    }

    void lockSource(String org, String source, String login) {
        if (jdbc.sql("""
                SELECT d.id FROM directory_connection d JOIN ldap_sync_source s
                  ON d.organization_id = s.organization_id AND d.id = s.connection_id
                 WHERE d.organization_id = ? AND d.id = ? AND d.protocol = 'LDAP' AND s.login_connection_id = ?
                 FOR UPDATE OF d, s
                """).params(org, source, login).query(String.class).optional().isEmpty()) throw conflict();
    }

    void lockActor(String org, String actor) {
        if (jdbc.sql("""
                SELECT id FROM organization_membership WHERE organization_id = ? AND user_id = ? AND status = 'ACTIVE'
                 FOR SHARE
                """).params(org, actor).query(String.class).optional().isEmpty()) throw conflict();
    }

    Map<String, Member> members(Context c, List<String> selected, boolean lock) {
        // Lock before testing blockers, so a waiting transaction sees the winner's registration.
        if (lock) {
            query(c, """
                    SELECT m.id FROM organization_membership m JOIN ldap_sync_person p
                      ON p.organization_id = m.organization_id AND p.membership_id = m.id
                     WHERE p.organization_id = :org AND p.connection_id = :source AND p.managed
                       AND m.id IN (:ids) ORDER BY m.id FOR UPDATE OF m, p
                    """).param("ids", selected).query(String.class).list();
        }
        var result = new HashMap<String, Member>();
        query(c, """
                SELECT m.id, coalesce(m.display_name, p.login_name), p.login_name, p.subject, p.contact_email,
                       m.primary_email, m.version, p.reference_version,
                       CASE WHEN m.status = 'SUSPENDED' OR p.source_suspended THEN 'SUSPENDED'
                            WHEN m.user_id IS NOT NULL OR e.id IS NOT NULL THEN 'BOUND'
                            WHEN m.status <> 'PROVISIONED' THEN 'INELIGIBLE'
                            WHEN r.membership_id <> m.id THEN 'IDENTITY_CONFLICT'
                            WHEN r.status = 'CONSUMED' THEN 'CONSUMED'
                            WHEN r.status = 'REVOKED' AND NOT (r.source_suspended AND r.batch_source_id = :source)
                                THEN 'REVOKED'
                            WHEN EXISTS (SELECT 1 FROM preprovisioned_login_subject other
                                  WHERE other.organization_id = :org AND other.membership_id = m.id
                                    AND other.status = 'ACTIVE') THEN 'REGISTERED'
                       END, r.id, r.admission_generation
                  FROM ldap_sync_person p JOIN organization_membership m
                    ON m.organization_id = p.organization_id AND m.id = p.membership_id
                  LEFT JOIN preprovisioned_login_subject r ON r.organization_id = :org
                    AND r.login_connection_id = :login AND r.issuer = :issuer AND r.subject_type = :type
                    AND r.subject_value = p.subject
                  LEFT JOIN external_identity e ON e.organization_id = :org AND e.connection_id = :login
                    AND e.issuer = :issuer AND e.subject_type = :type AND e.subject_value = p.subject
                 WHERE p.organization_id = :org AND p.connection_id = :source AND p.managed
                   AND m.source_type = 'DIRECTORY' AND m.source_id = p.connection_id || ':' || p.subject
                   AND m.id IN (:ids)
                """).param("ids", selected).query((r, n) -> new Member(r.getString(1), r.getString(2), r.getString(3),
                        r.getString(4), r.getString(5), r.getString(6), r.getLong(7), r.getString(8), r.getString(9),
                        r.getString(10), r.getLong(11))).list().forEach(member -> result.put(member.id(), member));
        return result;
    }

    /** An unverified email can only block creation. No identifier in this query establishes ownership. */
    Set<String> conflictingEmails(String org, Collection<String> emails) {
        if (emails.isEmpty()) return Set.of();
        return Set.copyOf(jdbc.sql("""
                SELECT lower(email) FROM user_account WHERE lower(email) IN (:emails)
                UNION SELECT lower(primary_email) FROM organization_membership
                     WHERE organization_id = :org AND lower(primary_email) IN (:emails)
                """).param("org", org).param("emails", emails).query(String.class).list());
    }

    Member admission(Context c, String id, long generation, String subject, boolean lock) {
        return query(c, """
                SELECT m.id, coalesce(m.display_name, p.login_name), p.login_name, p.subject, p.contact_email,
                       m.primary_email, m.version, p.reference_version
                  FROM preprovisioned_login_subject r JOIN organization_membership m
                    ON m.organization_id = r.organization_id AND m.id = r.membership_id
                  JOIN ldap_sync_person p ON p.organization_id = m.organization_id AND p.membership_id = m.id
                    AND p.managed AND NOT p.source_suspended AND p.subject = r.subject_value
                  JOIN ldap_sync_source s ON s.organization_id = p.organization_id AND s.connection_id = p.connection_id
                   AND s.login_connection_id = r.login_connection_id AND s.subject_type = r.subject_type
                   AND 'urn:skillhub:ldap:' || s.authority = r.issuer
                 WHERE r.organization_id = :org AND r.id = :id AND r.admission_generation = :generation
                   AND r.login_connection_id = :login AND r.issuer = :issuer AND r.subject_type = :type
                   AND r.subject_value = :subject AND r.status = 'ACTIVE' AND r.first_login_only
                   AND r.batch_source_id = :source AND p.connection_id = :source AND m.status = 'PROVISIONED'
                   AND m.user_id IS NULL AND m.source_type = 'DIRECTORY' AND m.source_id = p.connection_id || ':' || p.subject
                """ + (lock ? " FOR UPDATE OF m, p, r" : "")).param("id", id).param("generation", generation)
                .param("subject", subject).query((r, n) -> new Member(r.getString(1), r.getString(2), r.getString(3),
                        r.getString(4), r.getString(5), r.getString(6), r.getLong(7), r.getString(8), null,
                        id, generation)).optional().orElseThrow(LdapSyncStore::conflict);
    }

    void save(Context c, String actor, Batch batch, String fingerprint) {
        try {
            jdbc.sql("""
                    INSERT INTO ldap_sync_batch(id, organization_id, connection_id, login_connection_id,
                                                actor, fingerprint, results, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                    """).params(batch.id(), c.organizationId(), c.connectionId(), c.loginConnectionId(), actor,
                    fingerprint, mapper.writeValueAsString(batch.rows()), Timestamp.from(batch.expiresAt())).update();
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Cannot encode LDAP batch");
        }
    }

    Checked load(Context c, String id, String actor, boolean lock) {
        return query(c, """
                SELECT results, expires_at, applied_at, fingerprint FROM ldap_sync_batch
                 WHERE organization_id = :org AND connection_id = :source AND login_connection_id = :login
                   AND id = :id AND actor = :actor
                """ + (lock ? " FOR UPDATE" : "")).param("id", id).param("actor", actor).query((r, n) -> {
            try {
                var rows = List.of(mapper.readValue(r.getString(1), BatchRow[].class));
                return new Checked(new Batch(id, rows, r.getTimestamp(2).toInstant(), r.getTimestamp(3) != null),
                        r.getString(4));
            } catch (JsonProcessingException invalid) {
                throw new IllegalStateException("Cannot decode LDAP batch");
            }
        }).optional().orElseThrow(LdapSyncStore::conflict);
    }

    void complete(String id, Instant now) {
        var time = Timestamp.from(now);
        if (jdbc.sql("UPDATE ldap_sync_batch SET applied_at = ? WHERE id = ? AND expires_at > ? AND applied_at IS NULL")
                .params(time, id, time).update() != 1) throw conflict();
    }

    Grant register(Context c, Member member, String batch, Instant now) {
        var issued = Timestamp.from(now);
        if (member.registrationId() == null) {
            var id = UUID.randomUUID().toString();
            if (query(c, """
                    INSERT INTO preprovisioned_login_subject(id, organization_id, membership_id, login_connection_id,
                        issuer, subject_type, subject_value, first_login_only, batch_source_id, batch_id,
                        admission_generation, created_at, updated_at)
                    VALUES (:id, :org, :member, :login, :issuer, :type, :subject, true, :source, :batch, 1, :now, :now)
                    ON CONFLICT DO NOTHING
                    """).param("id", id).param("member", member.id()).param("subject", member.subject())
                    .param("batch", batch).param("now", issued).update() != 1) throw conflict();
            return new Grant(id, 1);
        }
        if (query(c, """
                UPDATE preprovisioned_login_subject SET status = 'ACTIVE', revoked_at = NULL,
                       source_suspended = false, admission_generation = admission_generation + 1,
                       batch_id = :batch, version = version + 1, updated_at = :now
                 WHERE id = :id AND organization_id = :org AND membership_id = :member AND batch_source_id = :source
                   AND login_connection_id = :login AND issuer = :issuer AND subject_type = :type
                   AND subject_value = :subject AND status = 'REVOKED' AND source_suspended
                   AND admission_generation = :generation AND first_login_only
                """).param("batch", batch).param("now", issued).param("id", member.registrationId())
                .param("member", member.id()).param("subject", member.subject())
                .param("generation", member.generation()).update() != 1) throw conflict();
        return new Grant(member.registrationId(), member.generation() + 1);
    }

    void invalidate(String org, String membership, Instant now) {
        var time = Timestamp.from(now);
        jdbc.sql("""
                UPDATE preprovisioned_login_subject SET status = 'REVOKED', source_suspended = true,
                       revoked_at = ?, updated_at = ?, version = version + 1
                 WHERE organization_id = ? AND membership_id = ? AND status = 'ACTIVE' AND batch_id IS NOT NULL
                """).params(time, time, org, membership).update();
    }
}
