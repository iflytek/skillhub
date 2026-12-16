import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.util.ssl.KeyStoreKeyManager;
import com.unboundid.util.ssl.SSLUtil;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/** LDAPS protocol fixture exercising both entryUUID and binary objectGUID authentication. */
class Directory {
    public static void main(String[] args) throws Exception {
        var tls = new SSLUtil(new KeyStoreKeyManager("/server.p12", "changeit".toCharArray(), "PKCS12", null), null);
        String root = "dc=fixture,dc=test";
        var config = new InMemoryDirectoryServerConfig(root);
        config.setSchema(null);
        config.setGenerateOperationalAttributes(false);
        config.setListenerConfigs(InMemoryListenerConfig.createLDAPSConfig("ldaps", 1636,
                tls.createSSLServerSocketFactory()));
        String password = System.getenv("CLIENT_SECRET");
        config.addAdditionalBindCredentials("cn=reader," + root, password);
        var server = new InMemoryDirectoryServer(config);
        server.add("dn: " + root, "objectClass: domain", "dc: fixture");
        for (String kind : new String[]{"ldap", "ad"}) {
            var user = new Entry("uid=" + kind + "," + root);
            user.addAttribute("objectClass", kind.equals("ad") ? "user" : "inetOrgPerson");
            user.addAttribute("uid", kind);
            user.addAttribute("displayName", "Employee " + kind);
            user.addAttribute("userPassword", password);
            if (kind.equals("ad")) {
                user.addAttribute("sAMAccountName", kind);
                user.addAttribute("objectGUID", new SecureRandom().generateSeed(16));
            } else {
                user.addAttribute("entryUUID", UUID.randomUUID().toString());
            }
            server.add(user);
        }
        server.startListening();
        new CountDownLatch(1).await();
    }
}
