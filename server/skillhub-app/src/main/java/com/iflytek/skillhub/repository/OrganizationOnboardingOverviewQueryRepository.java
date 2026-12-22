package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.config.DirectoryPullProperties;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.RunStatus;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.ActiveProbeStatus;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.LoginProtocol;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.Mapping;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.Source;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** One projection per section keeps query count independent of connection, member and mapping counts. */
@Repository
public class OrganizationOnboardingOverviewQueryRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final DirectoryPullProperties pull;

    public OrganizationOnboardingOverviewQueryRepository(NamedParameterJdbcTemplate jdbc, DirectoryPullProperties pull) {
        this.pull = pull;
        this.jdbc = jdbc;
    }

    public long enabledDomainCount(String organizationId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM organization_domain
                WHERE organization_id = :organizationId AND status = 'VERIFIED' AND discovery_enabled
                """, Map.of("organizationId", organizationId), Long.class);
    }

    public List<LoginConnectionEvidence> loginConnections(String organizationId) {
        return jdbc.query("""
                SELECT c.id, c.display_name, c.status, c.adapter_key, r.id AS active_revision_id, r.revision,
                       (SELECT s.authenticated_at FROM identity_session_origin s
                        WHERE s.organization_id = c.organization_id AND s.login_connection_id = c.id
                        ORDER BY s.authenticated_at DESC LIMIT 1) AS authenticated_at,
                       (SELECT s.authenticated_at FROM identity_session_origin s
                        WHERE s.organization_id = c.organization_id AND s.login_connection_id = c.id
                          AND s.login_connection_revision_id = r.id
                        ORDER BY s.authenticated_at DESC LIMIT 1) AS revision_authenticated_at,
                       COALESCE(p.status, 'UNTESTED') AS active_probe_status,
                       p.completed_at AS active_probe_at,
                       p.request_id AS active_probe_request_id,
                       p.masked_subject_preview AS active_probe_masked_subject,
                       p.error_code AS active_probe_error_code,
                       r.saml_config ->> 'spCertificate' AS saml_sp_certificate,
                       r.saml_config -> 'idpCertificates' AS saml_idp_certificates
                FROM login_connection c
                LEFT JOIN login_connection_revision r ON r.connection_id = c.id AND r.id = c.active_revision_id
                LEFT JOIN identity_operation p ON p.id = 'oidc-test-' || r.id
                     AND p.organization_id = c.organization_id AND p.connection_id = c.id
                     AND p.source_reference = r.id AND p.operation_type = 'LOGIN_CONNECTION_TEST'
                     AND p.source_type = 'LOGIN_CONNECTION_REVISION' AND p.status IN ('SUCCEEDED', 'FAILED')
                WHERE c.organization_id = :organizationId AND c.adapter_key IN (:oidc, :ldap, :cas, :saml, :ding, :wecom, :gateway)
                ORDER BY c.display_name, c.id
                """, Map.of("organizationId", organizationId, "oidc", LoginConnection.OIDC_ADAPTER_KEY,
                        "ldap", LoginConnection.LDAP_ADAPTER_KEY, "cas", LoginConnection.CAS_ADAPTER_KEY,
                        "saml", LoginConnection.SAML_ADAPTER_KEY, "ding", Workplace.DINGTALK.key(), "wecom", Workplace.WECOM.key(),
                        "gateway", LoginConnection.GATEWAY_ADAPTER_KEY),
                (row, index) -> new LoginConnectionEvidence(row.getString("id"), row.getString("display_name"),
                        LoginConnectionStatus.valueOf(row.getString("status")), switch (row.getString("adapter_key")) {
                            case LoginConnection.LDAP_ADAPTER_KEY -> LoginProtocol.LDAP;
                            case LoginConnection.CAS_ADAPTER_KEY -> LoginProtocol.CAS;
                            case LoginConnection.SAML_ADAPTER_KEY -> LoginProtocol.SAML;
                            case LoginConnection.GATEWAY_ADAPTER_KEY -> LoginProtocol.GATEWAY;
                            case LoginConnection.OIDC_ADAPTER_KEY -> LoginProtocol.OIDC;
                            default -> LoginProtocol.valueOf(Workplace.fromKey(row.getString("adapter_key")).name());
                        }, row.getString("active_revision_id"), row.getObject("revision", Long.class),
                        ActiveProbeStatus.valueOf(row.getString("active_probe_status")),
                        instant(row, "revision_authenticated_at"), instant(row, "authenticated_at"),
                        instant(row, "active_probe_at"), row.getString("active_probe_request_id"),
                        row.getString("active_probe_masked_subject"), row.getString("active_probe_error_code"),
                        row.getString("saml_sp_certificate"), row.getString("saml_idp_certificates")));
    }

    public record LoginConnectionEvidence(String id, String displayName, LoginConnectionStatus status,
                                          LoginProtocol protocol, String activeRevisionId, Long activeRevisionNumber,
                                          ActiveProbeStatus activeProbeStatus, Instant activeRevisionLastSuccessfulLoginAt,
                                          Instant lastSuccessfulLoginAt, Instant activeProbeAt,
                                          String activeProbeRequestId, String activeProbeMaskedSubject,
                                          String activeProbeErrorCode, String samlSpCertificate,
                                          String samlIdpCertificates) {
        public LoginConnectionEvidence(String id, String displayName, LoginConnectionStatus status,
                                       LoginProtocol protocol, String activeRevisionId, Long activeRevisionNumber,
                                       ActiveProbeStatus activeProbeStatus, Instant activeRevisionLastSuccessfulLoginAt,
                                       Instant lastSuccessfulLoginAt) {
            this(id, displayName, status, protocol, activeRevisionId, activeRevisionNumber, activeProbeStatus,
                    activeRevisionLastSuccessfulLoginAt, lastSuccessfulLoginAt, null, null, null, null, null, null);
        }
    }

    public List<Source> directorySources(String organizationId, boolean feishuEnabled, String feishuAppId,
                                         Instant feishuPreviewCutoff) {
        // Only project aggregate evidence. Member labels, provider IDs and raw errors stay out of the overview.
        return jdbc.query("""
                SELECT d.id, d.protocol, d.status,
                       f.profile, f.app_id, f.group_id, f.last_read_at, f.last_applied_at, f.next_at,
                       s.received_at, s.http_status, r.profile_revision,
                       CASE WHEN d.protocol = 'SCIM_2_0' THEN EXISTS (
                           SELECT 1 FROM organization_membership m
                           WHERE m.organization_id = d.organization_id AND m.source_type = 'DIRECTORY'
                             AND split_part(m.source_id, ':', 1) = d.id AND strpos(m.source_id, ':') > 0
                       ) END AS has_received_members,
                       CASE WHEN r.status = 'READY' AND (
                           d.status <> 'ACTIVE' OR (d.protocol = 'FEISHU' AND (NOT :feishuEnabled OR f.app_id <> :feishuAppId))
                           OR r.authority_version <> d.authority_version OR r.source_revision <> f.revision
                           OR r.created_at <= :feishuPreviewCutoff
                       ) THEN 'FAILED' ELSE r.status END AS latest_run_status,
                       r.created_at AS latest_run_at
                FROM directory_connection d
                LEFT JOIN directory_reconciliation_source f
                       ON f.organization_id = d.organization_id AND f.directory_connection_id = d.id
                LEFT JOIN directory_scim_receipt s ON s.organization_id=d.organization_id AND s.directory_connection_id=d.id
                LEFT JOIN LATERAL (
                    SELECT status, created_at, authority_version, source_revision, payload->>'profileRevision' AS profile_revision
                    FROM directory_reconciliation_run
                    WHERE organization_id = f.organization_id AND directory_connection_id = f.directory_connection_id
                    ORDER BY created_at DESC, id DESC LIMIT 1
                ) r ON TRUE
                WHERE d.organization_id = :organizationId
                  AND (d.protocol = 'SCIM_2_0' OR f.directory_connection_id IS NOT NULL)
                ORDER BY d.created_at, d.id
                """, Map.of("organizationId", organizationId, "feishuEnabled", feishuEnabled,
                        "feishuAppId", feishuAppId, "feishuPreviewCutoff", Timestamp.from(feishuPreviewCutoff)),
                (row, index) -> {
                    String run = row.getString("latest_run_status");
                    var protocol = DirectoryConnectionProtocol.valueOf(row.getString("protocol"));
                    Boolean enabled = null;
                    if (protocol != DirectoryConnectionProtocol.SCIM_2_0 && protocol != DirectoryConnectionProtocol.FEISHU) {
                        enabled = available(organizationId, protocol, row);
                        if ("READY".equals(run) && (!enabled || !Long.toString(pull.getProfiles()
                                .get(row.getString("profile")).revision()).equals(row.getString("profile_revision")))) {
                            run = "FAILED";
                        }
                    }
                    return new Source(row.getString("id"), protocol,
                            DirectoryConnectionStatus.valueOf(row.getString("status")),
                            row.getObject("has_received_members", Boolean.class),
                            run == null ? null : RunStatus.valueOf(run), instant(row, "latest_run_at"), enabled,
                            instant(row, "last_read_at"), instant(row, "last_applied_at"), instant(row, "next_at"),
                            instant(row, "received_at"), row.getObject("http_status", Integer.class));
                });
    }

    private boolean available(String organizationId, DirectoryConnectionProtocol protocol, ResultSet row) throws SQLException {
        String key = row.getString("profile");
        var profile = key == null ? null : pull.getProfiles().get(key);
        return profile != null && profile.available(organizationId) && protocol == profile.protocol()
                && profile.scope().equals(row.getString("group_id")) && pull.identity(profile).equals(row.getString("app_id"));
    }

    public boolean hasManageableNamespace(boolean superAdmin, Set<Long> namespaceAdminIds) {
        if (!superAdmin && namespaceAdminIds.isEmpty()) {
            return false;
        }
        // SUPER_ADMIN may target any active TEAM Namespace. Regular viewers may target their effective admin scopes.
        String scope = superAdmin ? "" : " AND id IN (:namespaceIds)";
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM namespace WHERE type = 'TEAM' AND status = 'ACTIVE'
                """ + scope + ")", Map.of("namespaceIds", namespaceAdminIds), Boolean.class));
    }

    public List<Mapping> entitlementMappings(String organizationId, Map<Long, NamespaceRole> namespaceRoles,
                                              boolean canManage, boolean superAdmin, boolean scimGroupsEnabled,
                                              boolean feishuEnabled, String feishuAppId) {
        var params = new MapSqlParameterSource("organizationId", organizationId)
                .addValue("scimGroupsEnabled", scimGroupsEnabled)
                .addValue("feishuEnabled", feishuEnabled)
                .addValue("feishuAppId", feishuAppId);
        return jdbc.query("""
                SELECT m.id, m.status, m.namespace_id, m.namespace_role, g.display_name AS group_display_name,
                       d.protocol, f.profile, f.app_id, f.group_id,
                       n.display_name AS namespace_display_name, n.slug AS namespace_slug,
                       n.status = 'ACTIVE' AND n.type = 'TEAM' AND d.status = 'ACTIVE' AND g.id IS NOT NULL
                           AND CASE d.protocol
                               WHEN 'SCIM_2_0' THEN :scimGroupsEnabled
                               WHEN 'FEISHU' THEN :feishuEnabled AND COALESCE(f.app_id = :feishuAppId, FALSE)
                               ELSE f.directory_connection_id IS NOT NULL
                           END AS projection_available,
                       latest.status AS latest_run_status, successful.applied_at AS last_applied_at
                FROM organization_namespace_entitlement_mapping m
                JOIN namespace n ON n.id = m.namespace_id
                JOIN directory_connection d ON d.organization_id = m.organization_id AND d.id = m.directory_connection_id
                LEFT JOIN directory_group g ON g.organization_id = m.organization_id
                     AND g.directory_connection_id = m.directory_connection_id AND g.external_id = m.external_group_id
                LEFT JOIN directory_reconciliation_source f ON f.organization_id = m.organization_id
                     AND f.directory_connection_id = m.directory_connection_id
                LEFT JOIN LATERAL (
                    SELECT CASE
                               WHEN m.status <> 'ACTIVE' THEN r.status
                               WHEN r.mapping_revision = m.revision
                                    AND (r.status <> 'PREVIEWED' OR r.expires_at > CURRENT_TIMESTAMP) THEN r.status
                               ELSE 'PENDING_APPLY'
                           END AS status
                    FROM organization_namespace_entitlement_run r
                    WHERE r.organization_id = m.organization_id AND r.mapping_id = m.id
                    ORDER BY r.created_at DESC, r.id DESC LIMIT 1
                ) latest ON TRUE
                LEFT JOIN LATERAL (
                    SELECT MAX(applied_at) AS applied_at FROM organization_namespace_entitlement_run
                    WHERE organization_id = m.organization_id AND mapping_id = m.id AND status = 'APPLIED'
                ) successful ON TRUE
                WHERE m.organization_id = :organizationId
                ORDER BY m.created_at DESC, m.id DESC
                """, params, (row, index) -> {
                    NamespaceRole actorRole = namespaceRoles.get(row.getLong("namespace_id"));
                    NamespaceRole mappedRole = NamespaceRole.valueOf(row.getString("namespace_role"));
                    var protocol = DirectoryConnectionProtocol.valueOf(row.getString("protocol"));
                    boolean manageable = canManage && row.getBoolean("projection_available")
                            && (protocol == DirectoryConnectionProtocol.SCIM_2_0 || protocol == DirectoryConnectionProtocol.FEISHU
                                || available(organizationId, protocol, row))
                            && (superAdmin || actorRole == NamespaceRole.OWNER
                            || (actorRole == NamespaceRole.ADMIN && mappedRole != NamespaceRole.OWNER));
                    return new Mapping(row.getString("id"),
                            NamespaceEntitlementMappingStatus.valueOf(row.getString("status")),
                            row.getString("group_display_name"), row.getString("namespace_display_name"),
                            row.getString("namespace_slug"), row.getString("latest_run_status"),
                            instant(row, "last_applied_at"), manageable);
                });
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
