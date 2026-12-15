package com.iflytek.skillhub.service.directory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.secret.DirectorySecretEnvelope.Sealed;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.LdapSyncDtos.Change;
import com.iflytek.skillhub.dto.LdapSyncDtos.Config;
import com.iflytek.skillhub.dto.LdapSyncDtos.Run;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The normalized run projection and lease must be compared and advanced in the same PostgreSQL transaction. */
@Repository
class LdapSyncStore {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    LdapSyncStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    record State(Scope scope, Config config, String identity, long version, long secretVersion, Sealed envelope,
                 String verified, String diagnostic, Map<String, String> checks, int interval, boolean auto,
                 Instant next, Instant lastRead, Instant lastApplied, String baseline, Integer people, Integer groups,
                 long generation, Instant lease) {}

    record Saved(Run view, long generation, String snapshot, String local, String fingerprint, int people, int groups) {}

    static DomainConflictException conflict() { return new DomainConflictException("error.ldapSync.conflict"); }

    JdbcClient.StatementSpec query(Scope scope, String sql) {
        return jdbc.sql(sql).param("org", scope.organizationId()).param("id", scope.connectionId());
    }

    JdbcClient.StatementSpec update(Scope scope, String fields) {
        return query(scope, "UPDATE ldap_sync_source SET " + fields + " WHERE organization_id=:org AND connection_id=:id");
    }

    JdbcClient.StatementSpec updateRun(Scope scope, String run, String fields) {
        return query(scope, "UPDATE ldap_sync_run SET " + fields
                + " WHERE organization_id=:org AND connection_id=:id AND id=:run").param("run", run);
    }

    State state(Scope scope) {
        return query(scope, "SELECT * FROM ldap_sync_source WHERE organization_id=:org AND connection_id=:id")
                .query((r, n) -> new State(scope, decode(r, "config", Config.class), r.getString("identity_hash"),
                        r.getLong("version"), r.getLong("secret_version"), decode(r, "envelope", Sealed.class),
                        r.getString("verified_hash"), r.getString("diagnostic"), checks(r), r.getInt("interval_minutes"),
                        r.getBoolean("auto_suspend"), time(r, "next_run"), time(r, "last_read"), time(r, "last_applied"),
                        r.getString("baseline"), r.getObject("people_count", Integer.class),
                        r.getObject("group_count", Integer.class), r.getLong("generation"), time(r, "lease_until")))
                .optional().orElseThrow(() -> new DomainNotFoundException("error.directory.connection.not-found"));
    }

    private Map<String, String> checks(ResultSet r) throws SQLException {
        try {
            return json.readValue(r.getString("checks"), new com.fasterxml.jackson.core.type.TypeReference<>() {});
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid capability result");
        }
    }

    record Pair(Scope scope, String template, String identity, String login) {}

    List<Pair> pairs() {
        return jdbc.sql("""
                SELECT organization_id,connection_id,config->>'template',identity_hash,login_connection_id
                FROM ldap_sync_source WHERE login_connection_id IS NOT NULL
                """).query((r,n) -> new Pair(new Scope(r.getString(1), r.getString(2)), r.getString(3),
                        r.getString(4), r.getString(5))).list();
    }

    List<Scope> due(Instant now) {
        return jdbc.sql("""
                SELECT s.organization_id,s.connection_id FROM ldap_sync_source s JOIN directory_connection c
                  ON c.organization_id=s.organization_id AND c.id=s.connection_id
                WHERE c.status='ACTIVE' AND s.next_run<=:now AND (s.lease_until IS NULL OR s.lease_until<=:now)
                ORDER BY s.next_run LIMIT 32
                """).param("now", Timestamp.from(now)).query((r,n) -> new Scope(r.getString(1), r.getString(2))).list();
    }

    void expire(Instant now) {
        var cutoff = Timestamp.from(now);
        jdbc.sql("DELETE FROM ldap_sync_batch WHERE applied_at IS NULL AND expires_at<=?").param(cutoff).update();
        jdbc.sql("""
                UPDATE ldap_sync_batch b SET results=(
                    SELECT jsonb_agg(item - 'label' ORDER BY ordinal)
                    FROM jsonb_array_elements(b.results) WITH ORDINALITY AS entries(item, ordinal))
                WHERE applied_at IS NOT NULL AND expires_at<=? AND jsonb_path_exists(results, '$[*].label')
                """).param(cutoff).update();
        jdbc.sql("""
                UPDATE ldap_sync_run r SET status='STALE' FROM ldap_sync_source s
                WHERE r.organization_id=s.organization_id AND r.connection_id=s.connection_id AND r.status='RUNNING'
                  AND (r.generation<>s.generation OR s.lease_until IS NULL OR s.lease_until<=? OR r.expires_at<=?)
                """).params(cutoff, cutoff).update();
        jdbc.sql("""
                UPDATE ldap_sync_run SET changes='[]', status=CASE WHEN status IN ('READY','SCOPE_CHANGED')
                    THEN 'STALE' ELSE status END WHERE expires_at<=? AND (changes <> '[]' OR status='SCOPE_CHANGED')
                """).param(cutoff).update();
    }

    private static final String RUN_QUERY = """
            SELECT r.*,s.lease_until FROM ldap_sync_run r LEFT JOIN ldap_sync_source s
              ON r.organization_id=s.organization_id AND r.connection_id=s.connection_id AND r.generation=s.generation
            WHERE r.organization_id=:org AND r.connection_id=:id
            """;

    List<Run> history(Scope scope, boolean details, Instant now) {
        return query(scope, RUN_QUERY + " ORDER BY r.generation DESC LIMIT 100")
                .query((r,n) -> view(r, details, now)).list();
    }

    Saved run(Scope scope, String run, Instant now) {
        return query(scope, RUN_QUERY + " AND r.id=:run")
                .param("run", run).query((r,n) -> new Saved(view(r, true, now), r.getLong("generation"),
                        r.getString("snapshot_hash"), r.getString("local_version"), r.getString("fingerprint"),
                        r.getInt("people_count"), r.getInt("group_count"))).optional().orElseThrow(LdapSyncStore::conflict);
    }

    private Run view(ResultSet r, boolean details, Instant now) throws SQLException {
        Instant expires = time(r, "expires_at");
        String status = r.getString("status");
        if ("RUNNING".equals(status)) {
            Instant lease = time(r, "lease_until");
            if (lease == null || !now.isBefore(lease) || !now.isBefore(expires)) status = "STALE";
        } else if (!now.isBefore(expires) && ("READY".equals(status) || "SCOPE_CHANGED".equals(status))) {
            status = "STALE";
        }
        List<String> selected = List.of(decode(r, "selected", String[].class));
        return new Run(r.getString("id"), status, r.getString("trigger_kind"), time(r,"created_at"), expires,
                details && now.isBefore(expires) ? List.of(decode(r, "changes", Change[].class)) : List.of(),
                r.getString("diagnostic"), r.getInt("auto_suspended"), r.getInt("skipped_nested"), r.getInt("excluded"),
                details ? selected : List.of(), details ? r.getString("scope_summary") : null, r.getString("actor"),
                r.getLong("version"), r.getInt("total_changes"), selected.size(),
                r.getObject("people_count", Integer.class), r.getObject("group_count", Integer.class));
    }

    private static Instant time(ResultSet r, String column) throws SQLException {
        Timestamp timestamp = r.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }

    String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot encode directory state");
        }
    }

    private <T> T decode(ResultSet r, String name, Class<T> type) throws SQLException {
        String text = r.getString(name);
        try {
            return text == null ? null : json.readValue(text, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot read directory state");
        }
    }
}
