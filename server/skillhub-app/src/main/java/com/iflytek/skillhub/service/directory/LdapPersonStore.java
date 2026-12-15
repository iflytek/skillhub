package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.service.directory.LdapSyncStore.conflict;

import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Person;
import com.iflytek.skillhub.dto.LdapSyncDtos.Candidate;
import com.iflytek.skillhub.dto.LdapSyncDtos.Context;
import com.iflytek.skillhub.dto.LdapSyncDtos.Employee;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Batched projections join login evidence to directory facts without exposing identity coordinates in DTOs. */
@Repository
class LdapPersonStore {
    private final JdbcClient jdbc;

    LdapPersonStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Member(String id, String user, String status, String source, String sourceId, String display,
                  String login, String email, String department, String number, long version, boolean owner,
                  String subject, boolean managed, String contact, boolean suspended, String reference,
                  String binding, String registration, String accountEmail, String accountLogin) {
        String label() { return display == null ? login : display; }
        boolean ownedBy(Context context) {
            return managed && "DIRECTORY".equals(source) && (context.connectionId() + ":" + subject).equals(sourceId);
        }
    }
    record Binding(String id, String subject, String user, long lifecycle, boolean active, boolean paired) {}
    record GroupRow(String id, String external, String name, long revision, boolean deleted) {}
    record Link(Person person, String membership, Binding binding) {}

    private JdbcClient.StatementSpec query(Context context, String sql) {
        return jdbc.sql(sql).param("org", context.organizationId()).param("source", context.connectionId());
    }

    // Read related members in a single, stable order. The organization and source locks are held by the caller.
    // SCIM can write its own member without those locks, so take membership locks before reading the evidence.
    void lockMembers(Context context) {
        query(context, """
                SELECT m.id FROM organization_membership m WHERE m.organization_id = :org AND
                   (EXISTS (SELECT 1 FROM ldap_sync_person p WHERE p.organization_id = :org
                        AND p.connection_id = :source AND p.membership_id = m.id)
                    OR EXISTS (SELECT 1 FROM external_identity e WHERE e.organization_id = :org
                        AND e.connection_id = :login AND e.user_id = m.user_id))
                ORDER BY m.id FOR UPDATE OF m
                """).param("login", context.loginConnectionId()).query(String.class).list();
    }

    List<Member> members(Context context) {
        return query(context, """
                SELECT m.id, m.user_id, m.status, m.source_type, m.source_id, m.display_name,
                       m.source_user_name, m.primary_email, m.department, m.employee_number, m.version,
                       owner.id IS NOT NULL AS protected, p.subject, p.managed, p.contact_email, p.source_suspended,
                       p.reference_version, p.binding_id, a.id AS registration, u.email, l.username
                  FROM organization_membership m
                  LEFT JOIN ldap_sync_person p ON p.organization_id = m.organization_id AND p.membership_id = m.id
                       AND p.connection_id = :source
                  LEFT JOIN organization_role_binding owner ON owner.organization_id = m.organization_id
                       AND owner.user_id = m.user_id AND owner.role = 'ORG_OWNER' AND owner.status = 'ACTIVE'
                  LEFT JOIN preprovisioned_login_subject a ON a.organization_id = m.organization_id
                       AND a.membership_id = m.id AND a.status = 'ACTIVE' AND a.first_login_only
                  LEFT JOIN user_account u ON u.id = m.user_id
                  LEFT JOIN local_credential l ON l.user_id = m.user_id
                 WHERE m.organization_id = :org ORDER BY m.id
                """).query((r, n) -> new Member(r.getString("id"), r.getString("user_id"), r.getString("status"),
                        r.getString("source_type"), r.getString("source_id"), r.getString("display_name"),
                        r.getString("source_user_name"), r.getString("primary_email"), r.getString("department"),
                        r.getString("employee_number"), r.getLong("version"), r.getBoolean("protected"),
                        r.getString("subject"), r.getBoolean("managed"), r.getString("contact_email"),
                        r.getBoolean("source_suspended"), r.getString("reference_version"), r.getString("binding_id"),
                        r.getString("registration"), r.getString("email"), r.getString("username"))).list();
    }

    List<Binding> bindings(Context context) {
        return query(context, """
                SELECT e.id, e.subject_value, e.user_id, e.namespace_enrollment_lifecycle,
                       e.status = 'ACTIVE' AND u.status = 'ACTIVE' AND u.merged_to_user_id IS NULL AS active,
                       e.connection_id = :login AND c.status = 'ACTIVE' AS paired
                  FROM external_identity e JOIN login_connection c ON c.id = e.connection_id AND c.adapter_key = 'ldap'
                  JOIN user_account u ON u.id = e.user_id
                 WHERE e.organization_id = :org AND e.issuer = :issuer AND e.subject_type = :type ORDER BY e.id
                """).param("login", context.loginConnectionId()).param("issuer", "urn:skillhub:ldap:" + context.authority())
                .param("type", context.subjectType()).query((r, n) -> new Binding(r.getString(1), r.getString(2),
                        r.getString(3), r.getLong(4), r.getBoolean(5), r.getBoolean(6))).list();
    }

    // A mismatched identity on the configured login can block provisioning, but cannot identify a member.
    List<String> mismatchedSubjects(Context context) {
        return query(context, """
                SELECT DISTINCT e.subject_value FROM ldap_sync_source s
                  JOIN external_identity e ON e.organization_id = s.organization_id AND e.connection_id = s.login_connection_id
                 WHERE s.organization_id = :org AND s.connection_id = :source
                   AND (e.issuer <> :issuer OR e.subject_type <> :type)
                """).param("issuer", "urn:skillhub:ldap:" + context.authority()).param("type", context.subjectType())
                .query(String.class).list();
    }

    List<GroupRow> groups(Context context) {
        return query(context, """
                SELECT id, external_id, display_name, revision, deleted_at IS NOT NULL FROM directory_group
                 WHERE organization_id = :org AND directory_connection_id = :source ORDER BY external_id
                """).query((r, n) -> new GroupRow(r.getString(1), r.getString(2), r.getString(3), r.getLong(4),
                        r.getBoolean(5))).list();
    }

    void insert(Context context, Link link) {
        Binding binding = link.binding();
        query(context, """
                INSERT INTO ldap_sync_person (organization_id, connection_id, subject, membership_id, login_name,
                                              contact_email, managed, login_connection_id, binding_id, binding_lifecycle)
                VALUES (:org, :source, :subject, :member, :name, :email, :managed, :login, :binding, :lifecycle)
                """).param("subject", link.person().id()).param("member", link.membership()).param("name", link.person().login())
                .param("email", binding == null ? link.person().email() : null).param("managed", binding == null)
                .param("login", binding == null ? null : context.loginConnectionId())
                .param("binding", binding == null ? null : binding.id())
                .param("lifecycle", binding == null ? null : binding.lifecycle()).update();
    }

    void profile(Context context, Person person) {
        query(context, """
                UPDATE ldap_sync_person SET login_name = :name, contact_email = :email
                 WHERE organization_id = :org AND connection_id = :source AND subject = :subject AND managed
                """).param("name", person.login()).param("email", person.email()).param("subject", person.id()).update();
    }

    void markSuspended(Context context, String membership) {
        query(context, """
                UPDATE ldap_sync_person SET source_suspended = true
                 WHERE organization_id = :org AND connection_id = :source AND membership_id = :member AND managed
                """).param("member", membership).update();
    }

    void unlink(Context context, String membership, String version) {
        if (query(context, """
                DELETE FROM ldap_sync_person WHERE organization_id = :org AND connection_id = :source
                 AND membership_id = :member AND NOT managed AND reference_version::text = :version
                """).param("member", membership).param("version", version).update() != 1) throw conflict();
    }

    List<Employee> employees(Context context) {
        return query(context, """
                SELECT m.id, coalesce(m.display_name, p.login_name), p.managed,
                       CASE WHEN m.status = 'ACTIVE' THEN 'LINKED'
                            WHEN m.status <> 'PROVISIONED' THEN m.status
                            WHEN EXISTS (SELECT 1 FROM preprovisioned_login_subject a
                                         WHERE a.membership_id = m.id AND a.status = 'ACTIVE') THEN 'REGISTERED'
                            ELSE 'PENDING' END,
                       CASE WHEN NOT p.managed THEN p.reference_version::text END
                  FROM ldap_sync_person p JOIN organization_membership m ON m.id = p.membership_id
                 WHERE p.organization_id = :org AND p.connection_id = :source ORDER BY 2, m.id
                """).query((r, n) -> new Employee(r.getString(1), r.getString(2), r.getBoolean(3), r.getString(4),
                        r.getString(5))).list();
    }

    List<Candidate> candidates(Context context) {
        return query(context, """
                SELECT m.id, coalesce(m.display_name, p.login_name), p.login_name,
                       ARRAY(SELECT g.display_name FROM directory_group_member e JOIN directory_group g ON g.id = e.group_id
                            WHERE e.organization_id = :org AND e.directory_connection_id = :source AND e.membership_id = m.id
                              AND g.deleted_at IS NULL ORDER BY g.display_name, g.id)
                  FROM ldap_sync_person p JOIN organization_membership m ON m.id = p.membership_id
                 WHERE p.organization_id = :org AND p.connection_id = :source AND p.managed
                   AND m.status = 'PROVISIONED' AND m.user_id IS NULL AND m.source_type = 'DIRECTORY'
                   AND m.source_id = p.connection_id || ':' || p.subject
                   AND NOT EXISTS (SELECT 1 FROM preprovisioned_login_subject a WHERE a.membership_id = m.id AND a.status = 'ACTIVE')
                 ORDER BY 2, m.id
                """).query((r, n) -> new Candidate(r.getString(1), r.getString(2), r.getString(3),
                        Arrays.asList((String[]) r.getArray(4).getArray()))).list();
    }
}
