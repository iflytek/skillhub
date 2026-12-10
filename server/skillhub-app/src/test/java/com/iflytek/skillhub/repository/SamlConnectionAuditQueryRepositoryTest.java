package com.iflytek.skillhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.dto.SamlConnectionAuditItemResponse;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class SamlConnectionAuditQueryRepositoryTest {
    private NamedParameterJdbcTemplate jdbc;
    private SamlConnectionAuditQueryRepository repository;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        repository = new SamlConnectionAuditQueryRepository(jdbc);
    }

    @Test
    @SuppressWarnings("unchecked")
    void projectsAllowlistedFieldsWithoutSelectingRawDetailJson() throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(7L);
        when(row.getString("action")).thenReturn("SAML_AUTHENTICATION_DENIED");
        when(row.getString("category")).thenReturn("AUTHENTICATION");
        when(row.getString("result")).thenReturn("FAILED");
        when(row.getString("revision_id")).thenReturn("revision-2");
        when(row.getString("request_id")).thenReturn("request-2");
        when(row.getString("actor_user_id")).thenReturn("actor-2");
        when(row.getObject("created_at")).thenReturn(OffsetDateTime.of(2026, 12, 9, 10, 0, 0, 0, ZoneOffset.UTC));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(invocation -> {
                    RowMapper<SamlConnectionAuditItemResponse> mapper = invocation.getArgument(2);
                    return List.of(mapper.mapRow(row, 0));
                });
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), any(Class.class))).thenReturn(1L);

        var page = repository.list("org", "connection", 0, 20, "revision-2", "AUTHENTICATION", "FAILED",
                "request-2", null, null);

        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(7L);
            assertThat(item.action()).isEqualTo("SAML_AUTHENTICATION_DENIED");
            assertThat(item.category()).isEqualTo("AUTHENTICATION");
            assertThat(item.result()).isEqualTo("FAILED");
            assertThat(item.revisionId()).isEqualTo("revision-2");
            assertThat(item.requestId()).isEqualTo("request-2");
            assertThat(item.actorUserId()).isEqualTo("actor-2");
        });
        var query = org.mockito.Mockito.mockingDetails(jdbc).getInvocations().stream()
                .map(invocation -> invocation.getArgument(0, String.class))
                .filter(sql -> sql.startsWith("SELECT id"))
                .findFirst().orElseThrow();
        assertThat(query).doesNotContain("SELECT detail_json").doesNotContain("detail_json,");
    }
}
