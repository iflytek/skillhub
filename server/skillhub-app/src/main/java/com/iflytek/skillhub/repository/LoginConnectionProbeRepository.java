package com.iflytek.skillhub.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Stores the current probe outcome for one immutable revision; the audit log retains history. */
@Repository
public class LoginConnectionProbeRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public LoginConnectionProbeRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ProbeOutcome> find(String organizationId, String connectionId, String revisionId) {
        return jdbc.query("""
                SELECT status, error_code, completed_at, masked_subject_preview, request_id
                FROM identity_operation
                WHERE id = :id
                  AND organization_id = :organizationId
                  AND connection_id = :connectionId
                  AND operation_type = 'LOGIN_CONNECTION_TEST'
                  AND source_type = 'LOGIN_CONNECTION_REVISION'
                  AND source_reference = :revisionId
                  AND status IN ('SUCCEEDED', 'FAILED')
                """, parameters(organizationId, connectionId, revisionId), (row, i) -> new ProbeOutcome(
                        row.getString("status"),
                        row.getString("error_code"),
                        row.getTimestamp("completed_at").toInstant(), row.getString("masked_subject_preview"),
                        row.getString("request_id")
                )).stream().findFirst();
    }

    public Map<String, LdapChecks> ldapChecks(String organizationId, String connectionId, Collection<String> revisionIds) {
        if (revisionIds.isEmpty()) {
            return Map.of();
        }
        var checks = new HashMap<String, LdapChecks>();
        jdbc.query("""
                SELECT r.id,
                    b.status AS base_status, b.error_code AS base_error, b.completed_at AS base_completed,
                    e.status AS employee_status, e.error_code AS employee_error, e.completed_at AS employee_completed,
                    (SELECT s.authenticated_at FROM identity_session_origin s
                     WHERE s.organization_id = :organizationId AND s.login_connection_id = r.connection_id
                       AND s.login_connection_revision_id = r.id ORDER BY s.authenticated_at DESC LIMIT 1) AS last_login
                FROM login_connection_revision r
                LEFT JOIN identity_operation b ON b.id = 'oidc-test-' || r.id
                    AND b.organization_id = :organizationId AND b.connection_id = r.connection_id
                    AND b.source_type = 'LOGIN_CONNECTION_REVISION' AND b.source_reference = r.id
                    AND b.operation_type = 'LOGIN_CONNECTION_TEST' AND b.status IN ('SUCCEEDED', 'FAILED')
                LEFT JOIN identity_operation e ON e.id = 'ldap-user-' || r.id
                    AND e.organization_id = :organizationId AND e.connection_id = r.connection_id
                    AND e.source_type = 'LOGIN_CONNECTION_REVISION' AND e.source_reference = r.id
                    AND e.operation_type = 'LDAP_EMPLOYEE_CHECK' AND e.status IN ('SUCCEEDED', 'FAILED')
                WHERE r.connection_id = :connectionId AND r.id IN (:revisions)
                """, Map.of("organizationId", organizationId, "connectionId", connectionId, "revisions", revisionIds), row -> {
            var login = row.getTimestamp("last_login");
            checks.put(row.getString("id"), new LdapChecks(outcome(row, "base"), outcome(row, "employee"),
                    login == null ? null : login.toInstant()));
        });
        return checks;
    }

    private static ProbeOutcome outcome(java.sql.ResultSet row, String prefix) throws java.sql.SQLException {
        String status = row.getString(prefix + "_status");
        return status == null ? null : new ProbeOutcome(status, row.getString(prefix + "_error"),
                row.getTimestamp(prefix + "_completed").toInstant());
    }

    public record LdapChecks(ProbeOutcome connection, ProbeOutcome employee, Instant lastLogin) {
        public static final LdapChecks EMPTY = new LdapChecks(null, null, null);
    }

    // Called under the connection lock. A newer attempt supersedes in-flight work across nodes.
    public void invalidateLdapChecks(String organizationId, String connectionId, String revisionId) {
        jdbc.update("""
                UPDATE identity_operation SET status = 'CONFLICT', completed_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP, version = version + 1
                WHERE organization_id = :organizationId AND connection_id = :connectionId
                  AND source_type = 'LOGIN_CONNECTION_REVISION'
                  AND ((status = 'PENDING' AND operation_type IN ('LOGIN_CONNECTION_TEST', 'LDAP_EMPLOYEE_CHECK'))
                    OR (operation_type = 'LDAP_EMPLOYEE_CHECK' AND source_reference = :revisionId))
                """, parameters(organizationId, connectionId, revisionId));
    }

    public long beginLdapCheck(String organizationId, String connectionId, String revisionId, String requestId,
                               Instant startedAt, boolean employee) {
        return save(parameters(organizationId, connectionId, revisionId, employee), requestId, startedAt,
                new ProbeOutcome("PENDING", null, null));
    }

    public boolean completeLdapCheck(String organizationId, String connectionId, String revisionId,
                                     boolean employee, long version, ProbeOutcome outcome) {
        return jdbc.update("""
                UPDATE identity_operation SET status = :status, error_code = :failureReason,
                    completed_at = :completedAt, updated_at = :completedAt, version = version + 1
                WHERE id = :id AND organization_id = :organizationId AND connection_id = :connectionId
                  AND operation_type = :operation AND source_type = 'LOGIN_CONNECTION_REVISION'
                  AND source_reference = :revisionId AND status = 'PENDING' AND version = :version
                """, parameters(organizationId, connectionId, revisionId, employee)
                .addValue("version", version).addValue("status", outcome.status())
                .addValue("failureReason", outcome.failureReason())
                .addValue("completedAt", Timestamp.from(outcome.checkedAt()))) == 1;
    }

    public void record(
            String organizationId, String connectionId, String revisionId, String requestId,
            Instant startedAt, ProbeOutcome outcome
    ) {
        save(parameters(organizationId, connectionId, revisionId), requestId, startedAt, outcome);
    }

    private long save(MapSqlParameterSource params, String requestId, Instant startedAt, ProbeOutcome outcome) {
        return jdbc.queryForObject("""
                INSERT INTO identity_operation (
                    id, organization_id, connection_id, operation_type, status, request_id,
                    source_type, source_reference, error_code, masked_subject_preview, started_at, completed_at, updated_at
                ) VALUES (
                    :id, :organizationId, :connectionId, :operation, :status, :requestId,
                    'LOGIN_CONNECTION_REVISION', :revisionId, :failureReason, :maskedSubject, :startedAt, :completedAt, :updatedAt
                )
                ON CONFLICT (id) DO UPDATE SET
                    status = EXCLUDED.status,
                    request_id = EXCLUDED.request_id,
                    error_code = EXCLUDED.error_code,
                    masked_subject_preview = EXCLUDED.masked_subject_preview,
                    started_at = EXCLUDED.started_at,
                    completed_at = EXCLUDED.completed_at,
                    updated_at = EXCLUDED.updated_at,
                    version = identity_operation.version + 1
                WHERE identity_operation.organization_id = EXCLUDED.organization_id
                  AND identity_operation.connection_id = EXCLUDED.connection_id
                  AND identity_operation.operation_type = EXCLUDED.operation_type
                  AND identity_operation.source_type = EXCLUDED.source_type
                  AND identity_operation.source_reference = EXCLUDED.source_reference
                RETURNING version
                """, params
                .addValue("status", outcome.status())
                .addValue("failureReason", outcome.failureReason())
                .addValue("maskedSubject", outcome.maskedSubject())
                .addValue("requestId", requestId)
                .addValue("startedAt", Timestamp.from(startedAt))
                .addValue("completedAt", outcome.checkedAt() == null ? null : Timestamp.from(outcome.checkedAt()))
                .addValue("updatedAt", Timestamp.from(outcome.checkedAt() == null ? startedAt : outcome.checkedAt())), Long.class);
    }

    private static MapSqlParameterSource parameters(String organizationId, String connectionId, String revisionId) {
        return parameters(organizationId, connectionId, revisionId, false);
    }

    private static MapSqlParameterSource parameters(String organizationId, String connectionId, String revisionId,
                                                     boolean employee) {
        return new MapSqlParameterSource("id", (employee ? "ldap-user-" : "oidc-test-") + revisionId)
                .addValue("operation", employee ? "LDAP_EMPLOYEE_CHECK" : "LOGIN_CONNECTION_TEST")
                .addValue("organizationId", organizationId)
                .addValue("connectionId", connectionId)
                .addValue("revisionId", revisionId);
    }

    public record ProbeOutcome(String status, String failureReason, Instant checkedAt, String maskedSubject, String requestId) {
        public ProbeOutcome(String status, String failureReason, Instant checkedAt) {
            this(status, failureReason, checkedAt, null, null);
        }

        public boolean succeeded() {
            return "SUCCEEDED".equals(status);
        }
    }
}
