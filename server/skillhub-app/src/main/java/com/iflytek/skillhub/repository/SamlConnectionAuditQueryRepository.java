package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.SamlConnectionAuditItemResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Organization-scoped read model for login connection diagnostics.
 *
 * <p>The query never selects the raw detail JSON. Revision is projected from
 * its allowlisted {@code revisionId} value for backwards-compatible rows.
 */
@Repository
public class SamlConnectionAuditQueryRepository {
    private static final String CATEGORY_EXPRESSION = """
            CASE
                WHEN action IN ('SAML_TRIAL_COMPLETED', 'LOGIN_CONNECTION_TESTED') THEN 'TRIAL'
                WHEN action LIKE '%_AUTHENTICATION_%' THEN 'AUTHENTICATION'
                WHEN action LIKE '%_REGISTRATION_%' THEN 'REGISTRATION'
                WHEN action LIKE '%_IDENTITY_LINKED' OR action LIKE '%_BOUND' THEN 'BINDING'
                WHEN action LIKE 'SAML_%' OR action LIKE 'LOGIN_CONNECTION_%' OR action LIKE 'GATEWAY_%'
                     OR action LIKE 'DINGTALK_%' OR action LIKE 'WECOM_%' THEN 'CONFIGURATION'
                ELSE 'OTHER'
            END
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public SamlConnectionAuditQueryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PageResponse<SamlConnectionAuditItemResponse> list(
            String organizationId,
            String connectionId,
            int page,
            int size,
            String revision,
            String category,
            String result,
            String requestId,
            Instant startTime,
            Instant endTime
    ) {
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("organizationId", organizationId)
                .addValue("connectionId", connectionId)
                .addValue("limit", size)
                .addValue("offset", (long) page * size);

        // Only bound predicates are appended: nullable bound parameters inside
        // "(:param IS NULL OR ...)" leave PostgreSQL unable to infer their type.
        StringBuilder where = new StringBuilder("""
                FROM audit_log
                WHERE organization_id = :organizationId
                  AND target_type = 'LOGIN_CONNECTION'
                  AND target_ref = :connectionId
                """);
        if (revision != null) {
            where.append("  AND detail_json ->> 'revisionId' = :revision\n");
            parameters.addValue("revision", revision);
        }
        if (category != null) {
            where.append("  AND (").append(CATEGORY_EXPRESSION).append(") = :category\n");
            parameters.addValue("category", category);
        }
        if (result != null) {
            where.append("  AND result = :result\n");
            parameters.addValue("result", result);
        }
        if (requestId != null) {
            where.append("  AND request_id = :requestId\n");
            parameters.addValue("requestId", requestId);
        }
        if (startTime != null) {
            where.append("  AND created_at >= :startTime\n");
            parameters.addValue("startTime", toUtcOffsetDateTime(startTime));
        }
        if (endTime != null) {
            where.append("  AND created_at <= :endTime\n");
            parameters.addValue("endTime", toUtcOffsetDateTime(endTime));
        }

        var items = jdbc.query("""
                SELECT id, action,
                       %s AS category,
                       result,
                       detail_json ->> 'revisionId' AS revision_id,
                       request_id,
                       actor_user_id,
                       created_at
                %s
                ORDER BY created_at DESC, id DESC
                LIMIT :limit OFFSET :offset
                """.formatted(CATEGORY_EXPRESSION, where), parameters, SamlConnectionAuditQueryRepository::mapRow);
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + where, parameters, Long.class);
        return new PageResponse<>(items, total == null ? 0 : total, page, size);
    }

    private static SamlConnectionAuditItemResponse mapRow(ResultSet row, int rowNum) throws SQLException {
        return new SamlConnectionAuditItemResponse(
                row.getLong("id"),
                row.getString("action"),
                row.getString("category"),
                row.getString("result"),
                row.getString("revision_id"),
                row.getString("request_id"),
                row.getString("actor_user_id"),
                readInstant(row, "created_at")
        );
    }

    private static Instant readInstant(ResultSet row, String column) throws SQLException {
        Object value = row.getObject(column);
        if (value == null) {
            return null;
        }
        if (value instanceof OffsetDateTime timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        throw new SQLException("Unsupported audit timestamp type: " + value.getClass());
    }

    private static OffsetDateTime toUtcOffsetDateTime(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
