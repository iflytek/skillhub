package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Tenant-scoped SQL for JSON previews and bounded, ordered history. */
@Repository
public class JdbcDirectoryReconciliationRepository implements DirectoryReconciliationRepository {

    private static final String SCOPE =
            "organization_id = :organization AND directory_connection_id = :connection";
    private static final RowMapper<Source> SOURCE = (row, index) -> new Source(
            row.getString("directory_connection_id"), row.getString("app_id"), row.getString("group_id"),
            row.getLong("revision"), row.getString("scope_fingerprint"), row.getString("profile"),
            row.getObject("interval_minutes", Integer.class), instant(row, "next_at"), instant(row, "lease_until"),
            row.getLong("generation"), instant(row, "last_read_at"), instant(row, "last_applied_at"),
            row.getObject("duration_ms", Long.class), row.getInt("failures"), row.getString("alert"),
            instant(row, "alert_since"), row.getBoolean("retryable"), row.getObject("member_count", Integer.class));
    private static final RowMapper<Run> RUN = (row, index) -> new Run(
            row.getString("id"), row.getString("status"), row.getLong("authority_version"),
            row.getLong("source_revision"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
            row.getString("payload"));

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcDirectoryReconciliationRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Source> find(Scope scope) {
        return jdbc.query("SELECT * FROM directory_reconciliation_source WHERE " + SCOPE,
                params(scope), SOURCE).stream().findFirst();
    }

    @Override
    public List<Source> list(String organizationId) {
        return jdbc.query("""
                SELECT * FROM directory_reconciliation_source WHERE organization_id = :organization
                """, new MapSqlParameterSource("organization", organizationId), SOURCE);
    }

    @Override
    public void insert(Scope scope, String appId, String groupId, String profile, String fingerprint, int count) {
        jdbc.update("""
                INSERT INTO directory_reconciliation_source
                    (organization_id, directory_connection_id, app_id, group_id, profile, scope_fingerprint,
                     last_read_at, member_count)
                VALUES (:organization, :connection, :appId, :groupId, :profile, :fingerprint, clock_timestamp(), :count)
                """, params(scope).addValue("appId", appId).addValue("groupId", groupId).addValue("profile", profile)
                .addValue("fingerprint", fingerprint).addValue("count", count));
    }

    @Override
    public void schedule(Scope scope, Integer minutes, Instant next) {
        jdbc.update("UPDATE directory_reconciliation_source SET interval_minutes=:minutes, next_at=:next, "
                        + "alert=CASE WHEN alert='REVIEW' THEN 'STALE_PREVIEW' ELSE alert END, "
                        + "lease_until=NULL, generation=generation+1, revision=revision+1 WHERE " + SCOPE,
                params(scope).addValue("minutes", minutes).addValue("next", timestamp(next)));
    }

    @Override
    public List<Scope> due() {
        return jdbc.query("""
                SELECT s.organization_id, s.directory_connection_id FROM directory_reconciliation_source s
                JOIN directory_connection d ON d.organization_id=s.organization_id AND d.id=s.directory_connection_id
                JOIN organization o ON o.id=s.organization_id
                WHERE s.next_at <= CURRENT_TIMESTAMP AND (s.lease_until IS NULL OR s.lease_until <= CURRENT_TIMESTAMP)
                  AND d.status='ACTIVE' AND o.status='ACTIVE'
                ORDER BY s.next_at, s.directory_connection_id LIMIT 32
                """, (row, index) -> new Scope(row.getString(1), row.getString(2)));
    }

    // Callers take the directory connection lock before changing a source. A database clock fences nodes.
    @Override
    public long claim(Scope scope) {
        return jdbc.query("UPDATE directory_reconciliation_source SET generation=generation+1, "
                        + "lease_until=clock_timestamp()+interval '90 seconds' WHERE " + SCOPE
                        + " AND (lease_until IS NULL OR lease_until <= clock_timestamp()) RETURNING generation",
                params(scope), (row, index) -> row.getLong(1)).stream().findFirst().orElse(0L);
    }

    @Override
    public boolean ownsLease(Scope scope, long generation) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT generation=:generation AND lease_until>clock_timestamp()"
                        + " FROM directory_reconciliation_source WHERE " + SCOPE,
                params(scope).addValue("generation", generation), Boolean.class));
    }

    @Override
    public void release(Scope scope, long generation) {
        jdbc.update("UPDATE directory_reconciliation_source SET lease_until=NULL WHERE " + SCOPE
                + " AND generation=:generation", params(scope).addValue("generation", generation));
    }

    @Override
    public void publish(Scope scope, Instant at, long durationMs, String alert, boolean retryable,
                        Instant next, Integer count, String fingerprint) {
        jdbc.update("""
                UPDATE directory_reconciliation_source SET revision=revision+1, lease_until=NULL,
                    duration_ms=:duration, next_at=:next, retryable=:retryable,
                    last_read_at=CASE WHEN :success THEN :at ELSE last_read_at END,
                    failures=CASE WHEN :success THEN 0 ELSE failures+1 END,
                    member_count=COALESCE(:count, member_count), scope_fingerprint=COALESCE(:fingerprint,scope_fingerprint),
                    alert_since=CASE WHEN CAST(:alert AS varchar) IS NULL THEN NULL
                                     WHEN alert=:alert THEN alert_since ELSE :at END, alert=:alert
                WHERE """ + " " + SCOPE, params(scope).addValue("success", count != null)
                .addValue("at", timestamp(at)).addValue("duration", durationMs).addValue("next", timestamp(next))
                .addValue("count", count).addValue("fingerprint", fingerprint)
                .addValue("alert", alert).addValue("retryable", retryable));
    }

    @Override
    public void advance(Scope scope, Instant appliedAt) {
        jdbc.update("UPDATE directory_reconciliation_source SET revision=revision+1, lease_until=NULL, "
                        + "last_applied_at=:at, last_read_at=:at, alert=NULL, alert_since=NULL WHERE " + SCOPE,
                params(scope).addValue("at", timestamp(appliedAt)));
    }

    @Override
    public List<Receipt> receipts(String organizationId) {
        return jdbc.query("SELECT * FROM directory_scim_receipt WHERE organization_id=:organization",
                new MapSqlParameterSource("organization", organizationId), (row, index) -> new Receipt(
                        row.getString("directory_connection_id"), instant(row, "received_at"), row.getInt("http_status")));
    }

    @Override
    public void receive(Scope scope, Instant receivedAt, int httpStatus) {
        jdbc.update("""
                INSERT INTO directory_scim_receipt (organization_id, directory_connection_id, received_at, http_status)
                SELECT organization_id,id,:at,:status FROM directory_connection
                WHERE organization_id=:organization AND id=:connection AND protocol='SCIM_2_0'
                ON CONFLICT (organization_id,directory_connection_id) DO UPDATE
                SET received_at=excluded.received_at, http_status=excluded.http_status
                WHERE directory_scim_receipt.received_at <= excluded.received_at
                """, params(scope).addValue("at", timestamp(receivedAt)).addValue("status", httpStatus));
    }

    private static Timestamp timestamp(Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static Instant instant(ResultSet row, String field) throws SQLException {
        Timestamp value = row.getTimestamp(field);
        return value == null ? null : value.toInstant();
    }

    @Override
    public Optional<Run> findRun(Scope scope, String runId) {
        return jdbc.query("SELECT * FROM directory_reconciliation_run WHERE " + SCOPE + " AND id = :id",
                params(scope).addValue("id", runId), RUN).stream().findFirst();
    }

    @Override
    public List<Run> listRuns(Scope scope) {
        return jdbc.query("SELECT * FROM directory_reconciliation_run WHERE " + SCOPE
                        + " ORDER BY created_at DESC, id DESC LIMIT 20",
                params(scope), RUN);
    }

    @Override
    public void insertRun(Scope scope, Run run) {
        jdbc.update("""
                INSERT INTO directory_reconciliation_run
                    (organization_id, directory_connection_id, id, status, authority_version, source_revision,
                     created_at, payload)
                VALUES (:organization, :connection, :id, :status, :authority, :revision, :createdAt,
                        CAST(:payload AS jsonb))
                """, params(scope).addValue("id", run.id()).addValue("status", run.status())
                .addValue("authority", run.authorityVersion()).addValue("revision", run.sourceRevision())
                .addValue("createdAt", run.createdAt().atOffset(ZoneOffset.UTC)).addValue("payload", run.payload()));
        jdbc.update("DELETE FROM directory_reconciliation_run WHERE " + SCOPE
                        + " AND id IN (SELECT id FROM directory_reconciliation_run WHERE " + SCOPE
                        + " ORDER BY created_at DESC, id DESC OFFSET 100)", params(scope));
    }

    @Override
    public void markApplied(Scope scope, String runId) {
        int updated = jdbc.update("UPDATE directory_reconciliation_run SET status = 'APPLIED' WHERE " + SCOPE
                        + " AND id = :id AND status = 'READY'",
                params(scope).addValue("id", runId));
        if (updated != 1) {
            throw new IllegalStateException("Only a ready reconciliation preview can be applied");
        }
    }

    private static MapSqlParameterSource params(Scope scope) {
        return new MapSqlParameterSource("organization", scope.organizationId())
                .addValue("connection", scope.connectionId());
    }
}
