package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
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
            row.getLong("revision"), row.getString("scope_fingerprint"));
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
    public void insert(Scope scope, String appId, String groupId) {
        jdbc.update("""
                INSERT INTO directory_reconciliation_source
                    (organization_id, directory_connection_id, app_id, group_id)
                VALUES (:organization, :connection, :appId, :groupId)
                """, params(scope).addValue("appId", appId).addValue("groupId", groupId));
    }

    @Override
    public void advance(Scope scope, String scopeFingerprint) {
        int updated = jdbc.update("UPDATE directory_reconciliation_source"
                        + " SET revision = revision + 1, scope_fingerprint = :fingerprint WHERE " + SCOPE,
                params(scope).addValue("fingerprint", scopeFingerprint));
        if (updated != 1) {
            throw new IllegalStateException("Directory source no longer exists");
        }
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
