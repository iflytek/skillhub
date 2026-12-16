package com.iflytek.skillhub.service.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.config.DirectoryPullProperties.Profile;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.unboundid.ldap.sdk.SearchResultEntry;
import java.net.InetAddress;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class LdapSnapshotReaderTest {
    private static final String BASE = "dc=example,dc=test";
    private static final String GROUP = "cn=Group," + BASE;
    private static final String GROUP_ID = "63152d69-aaaa-4e30-baf3-f160c370fb00";
    private static final String USER_ID = "63152d69-aaaa-4e30-baf3-f160c370fb01";
    private final LdapSnapshotReader reader = new LdapSnapshotReader();
    private final Profile profile = new Profile(true, "org", DirectoryConnectionProtocol.LDAP, List.of(GROUP_ID),
            "test", null, null, "ldap://localhost", BASE, "cn=reader," + BASE, 1);

    @Test
    void followsStableIdentitiesAndRefusesMissingAndOutOfScopeMembers() throws Exception {
        var config = new InMemoryDirectoryServerConfig(BASE);
        config.setListenerConfigs(InMemoryListenerConfig.createLDAPConfig("local", InetAddress.getLoopbackAddress(), 0, null));
        config.setSchema(null);
        config.setGenerateOperationalAttributes(false);
        var directory = new InMemoryDirectoryServer(config);
        directory.startListening();
        try (var connection = directory.getConnection()) {
            directory.add(new Entry(BASE, new Attribute("objectClass", "domain"), new Attribute("dc", "example")));
            String user = "cn=Alice," + BASE;
            directory.add(new Entry(user, new Attribute("objectClass", "inetOrgPerson"), new Attribute("cn", "Alice"),
                    new Attribute("entryUUID", USER_ID)));
            directory.add(new Entry(GROUP, new Attribute("objectClass", "groupOfNames"), new Attribute("cn", "Group"),
                    new Attribute("entryUUID", GROUP_ID), new Attribute("member", user)));
            var snapshot = reader.snapshot(connection, profile);
            assertThat(snapshot.groups().get(GROUP_ID).members()).containsExactly(USER_ID);
            assertThat(snapshot.people()).containsEntry(USER_ID, "Alice");
            directory.modifyDN(user, "cn=Renamed", true);
            String renamed = "cn=Renamed," + BASE;
            directory.modify(GROUP, new Modification(ModificationType.REPLACE, "member", renamed));
            var changed = reader.snapshot(connection, profile);
            assertThat(changed.groups()).isEqualTo(snapshot.groups());
            assertThat(changed.people()).containsEntry(USER_ID, "Renamed");
            directory.modify(renamed, new Modification(ModificationType.DELETE, "entryUUID"));
            assertThatThrownBy(() -> reader.snapshot(connection, profile)).hasMessage("INCOMPLETE");
            directory.modify(GROUP, new Modification(ModificationType.REPLACE, "member", "cn=other,dc=test"));
            assertThatThrownBy(() -> reader.snapshot(connection, profile)).hasMessage("SCOPE");
        } finally {
            directory.shutDown(true);
        }
    }

    @Test
    void decodesTheMixedEndianAdGuidWithoutUsingTheDistinguishedName() {
        var raw = HexFormat.of().parseHex("692d1563aaaA304ebaf3f160c370fb01");
        var person = new SearchResultEntry(new Entry("cn=User," + BASE, new Attribute("objectGUID", raw)));
        assertThat(LdapSnapshotReader.stableId(person, true)).isEqualTo(USER_ID);
        var invalid = new SearchResultEntry(new Entry("cn=User," + BASE, new Attribute("objectGUID", "display name")));
        assertThatThrownBy(() -> LdapSnapshotReader.stableId(invalid, true)).hasMessage("INCOMPLETE");
        assertThatThrownBy(() -> reader.read(profile)).hasMessage("CONFIGURATION");
    }
}
