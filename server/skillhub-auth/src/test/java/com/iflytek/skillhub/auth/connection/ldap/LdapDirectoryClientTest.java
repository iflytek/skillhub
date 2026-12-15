package com.iflytek.skillhub.auth.connection.ldap;

import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.AMBIGUOUS_IDENTITY;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CREDENTIALS;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchEntry;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchResult;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindResult;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Control;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPResult;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.unboundid.ldap.sdk.OperationType;
import com.unboundid.ldap.sdk.RDN;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchResultReference;
import com.unboundid.ldap.sdk.SearchScope;
import com.unboundid.util.ssl.KeyStoreKeyManager;
import com.unboundid.util.ssl.SSLUtil;
import com.unboundid.util.ssl.TrustStoreTrustManager;
import com.unboundid.util.ssl.cert.ManageCertificates;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocketFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LdapDirectoryClientTest {
    private static final String AUTHORITY = "corp";
    private static final String ROOT_DN = "dc=example,dc=org";
    private static final String BASE_DN = "ou=people," + ROOT_DN;
    private static final String USERS_DN = "ou=users," + ROOT_DN;
    private static final String GROUPS_DN = "ou=groups," + ROOT_DN;
    private static final String ALICE_DN = "cn=alice," + USERS_DN;
    private static final String AUTHENTIK_UID = "CaseSensitive-员工-42";
    private static final String BIND_DN = "cn=reader," + ROOT_DN;
    private static final String USER_DN = "uid=alice," + BASE_DN;
    private static final String SERVICE_PASSWORD = "test-directory-reader";
    private static final String USER_PASSWORD = "test-directory-employee";
    private static final String SUBJECT = "00112233-4455-6677-8899-aabbccddeeff";
    private static final String SECOND_SUBJECT = "fedcba98-7654-3210-ffff-1234567890ab";
    private static final byte[] AD_GUID = HexFormat.of().parseHex("33221100554477668899aabbccddeeff");

    @TempDir
    static Path tlsDirectory;

    private static InetAddress listenAddress;
    private static SSLServerSocketFactory serverSsl;
    private static SSLSocketFactory serverStartTls;
    private static SSLSocketFactory trustedClientSsl;
    private final AtomicInteger binds = new AtomicInteger();
    private InMemoryDirectoryServer directory;
    private LdapDirectoryClient client;
    private LdapConnectionConfiguration configuration;

    @BeforeAll
    static void createTestCertificate() throws Exception {
        Path keyStore = tlsDirectory.resolve("directory.jks");
        String password = "fixture-keystore-password";
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ResultCode result = ManageCertificates.main(InputStream.nullInputStream(), output, output,
                "generate-self-signed-certificate", "--keystore", keyStore.toString(),
                "--keystore-type", "JKS", "--keystore-password", password, "--alias", "directory",
                "--subject-dn", "CN=localhost", "--subject-alternative-name-dns", "localhost");
        assertThat(result).withFailMessage(output::toString).isEqualTo(ResultCode.SUCCESS);

        KeyStoreKeyManager keyManager = new KeyStoreKeyManager(keyStore.toFile(), password.toCharArray(),
                "JKS", "directory");
        SSLUtil server = new SSLUtil(keyManager, null);
        serverSsl = server.createSSLServerSocketFactory();
        serverStartTls = server.createSSLSocketFactory();
        trustedClientSsl = new SSLUtil(new TrustStoreTrustManager(keyStore.toFile(), password.toCharArray(),
                "JKS", true)).createSSLSocketFactory();
        listenAddress = InetAddress.getByName("localhost");
    }

    @AfterEach
    void shutDownDirectory() {
        if (directory != null) {
            directory.shutDown(true);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ldap", "ldaps"})
    void probesAndAuthenticatesOverBothTrustedTlsTransports(String scheme) throws Exception {
        start(scheme, true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT.toUpperCase(java.util.Locale.ROOT))));

        client.probe(configuration, SERVICE_PASSWORD);
        assertThat(client.lookup(configuration, SERVICE_PASSWORD, "alice"))
                .isEqualTo(new LdapDirectoryIdentity(SUBJECT, "alice", "Alice Example", "alice@example.org"));
        assertThat(client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD).subject())
                .isEqualTo(SUBJECT);
        assertFailure(INVALID_CONFIGURATION, "LDAP_SERVICE_BIND", () -> client.probe(configuration, USER_PASSWORD));
        assertFailure(INVALID_CREDENTIALS,
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", SERVICE_PASSWORD));
    }

    @Test
    void refusesMissingSearchBase() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        LdapConnectionConfiguration wrongRoot = new LdapConnectionConfiguration(AUTHORITY, configuration.url(),
                LdapDirectoryType.OPENLDAP, "ou=missing," + ROOT_DN, null, BIND_DN);

        assertFailure(INVALID_CONFIGURATION, "LDAP_BASE", () -> client.probe(wrongRoot, SERVICE_PASSWORD));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void distinguishesTemporaryFailureFromBadServiceCredentialsOrMissingBase(boolean busyAtBind) throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() {
            @Override
            public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest request) throws LDAPException {
                if (busyAtBind) {
                    throw new LDAPException(ResultCode.BUSY);
                }
            }

            @Override
            public void processSearchRequest(InMemoryInterceptedSearchRequest request) throws LDAPException {
                throw new LDAPException(ResultCode.BUSY);
            }
        });

        assertFailure(UNAVAILABLE, "LDAP_UNAVAILABLE", () -> client.probe(configuration, SERVICE_PASSWORD));
        assertFailure(UNAVAILABLE, "LDAP_UNAVAILABLE", () -> client.lookup(configuration, SERVICE_PASSWORD, "alice"));
        assertFailure(UNAVAILABLE, "LDAP_UNAVAILABLE",
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
    }

    @Test
    void authentikSearchesOnlyUsersWithOneLiteralCnAndPreservesTheBuiltInUid() throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchRequest(InMemoryInterceptedSearchRequest search) throws LDAPException {
                var request = search.getRequest();
                if (request.getScope() == SearchScope.SUB
                        && (request.getFilter().getFilterType() != Filter.FILTER_TYPE_EQUALITY
                        || !"cn".equals(request.getFilter().getAttributeName()))) {
                    throw new LDAPException(ResultCode.FILTER_ERROR, "Only direct cn equality supported");
                }
            }
        });
        directory.add(authentikUser("alice", AUTHENTIK_UID));
        String groups = "ou=virtual-groups," + ROOT_DN;
        directory.add(new Entry(groups, new Attribute("objectClass", "organizationalUnit")));
        directory.add(new Entry("cn=alice," + groups, new Attribute("cn", "alice"),
                new Attribute("objectClass", "group", "goauthentik.io/ldap/virtual-group")));
        String literal = "literal*)(cn=*\\)";
        directory.add(authentikUser(literal, "Second"));

        client.probe(configuration, SERVICE_PASSWORD);
        assertThat(client.lookup(configuration, SERVICE_PASSWORD, "alice"))
                .isEqualTo(new LdapDirectoryIdentity(AUTHENTIK_UID, "alice", "Alice Example", "alice@example.org"));
        assertThat(client.lookup(configuration, SERVICE_PASSWORD, literal).subject()).isEqualTo("Second");
        assertFailure(INVALID_CREDENTIALS, "LDAP_NOT_FOUND", () -> client.lookup(configuration, SERVICE_PASSWORD, "*"));
        assertThat(binds.get()).isEqualTo(4);
        assertThat(client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD).subject())
                .isEqualTo(AUTHENTIK_UID);
        assertThat(binds.get()).isEqualTo(6);
    }

    @Test
    void endpointPermissionAloneCannotContactAnAuthentikDirectory() throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() { });
        var restricted = trustedClient(approval(configuration.url()));
        assertFailure(INVALID_CONFIGURATION, "LDAP_TARGET", () -> restricted.probe(configuration, SERVICE_PASSWORD));
        assertFailure(INVALID_CONFIGURATION, "LDAP_TARGET",
                () -> restricted.lookup(configuration, SERVICE_PASSWORD, "alice"));
        assertFailure(INVALID_CONFIGURATION, "LDAP_TARGET",
                () -> restricted.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isZero();
    }

    @Test
    void refusesTheServiceAccountEvenWhenItIsAnAuthentikUser() throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() { });
        directory.add(authentikUser("alice", AUTHENTIK_UID));
        var service = new LdapConnectionConfiguration(AUTHORITY, configuration.url(), LdapDirectoryType.AUTHENTIK,
                USERS_DN, null, "CN=Alice," + USERS_DN);
        assertFailure(INVALID_CREDENTIALS, "LDAP_INVALID_USER",
                () -> client.authenticate(service, USER_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"outside", "root", "nonUser", "group", "wrongCn", "multipleCn", "missingCn"})
    void refusesIneligibleAuthentikEntriesBeforeUserBind(String anomaly) throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchEntry(InMemoryInterceptedSearchEntry search) {
                Entry entry = search.getSearchEntry().duplicate();
                switch (anomaly) {
                    case "outside" -> entry.setDN("cn=alice,ou=virtual-groups," + ROOT_DN);
                    case "root" -> entry.setDN(USERS_DN);
                    case "nonUser" -> entry.setAttribute("objectClass", "user", "organizationalPerson");
                    case "group" -> entry.addAttribute("objectClass", "goauthentik.io/ldap/virtual-group");
                    case "wrongCn" -> entry.setAttribute("cn", "someoneElse");
                    case "multipleCn" -> entry.addAttribute("cn", "someoneElse");
                    case "missingCn" -> entry.removeAttribute("cn");
                    default -> throw new AssertionError(anomaly);
                }
                search.setSearchEntry(entry);
            }
        });
        directory.add(authentikUser("alice", AUTHENTIK_UID));
        assertFailure(INVALID_CREDENTIALS, "LDAP_INVALID_USER",
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isOne();
    }

    @Test
    void rejectsInvalidAuthentikSubjectsWithoutFallbackOrEmployeeBind() throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() { });
        var employee = authentikUser("alice", "x".repeat(1024));
        employee.setAttribute("entryUUID", SUBJECT);
        directory.add(employee);
        assertThat(client.lookup(configuration, SERVICE_PASSWORD, "alice").subject()).isEqualTo("x".repeat(1024));
        var invalidSubjects = List.of(
                new Modification(ModificationType.DELETE, "uid"),
                new Modification(ModificationType.REPLACE, "uid", ""),
                new Modification(ModificationType.REPLACE, "uid", " first"),
                new Modification(ModificationType.REPLACE, "uid", "last\u00a0"),
                new Modification(ModificationType.REPLACE, "uid", "embedded\ncontrol"),
                new Modification(ModificationType.REPLACE, "uid", "x".repeat(1025)),
                new Modification(ModificationType.REPLACE, "uid", "first", "second"),
                new Modification(ModificationType.REPLACE, "uid", new byte[]{(byte) 0xc3, 0x28}),
                new Modification(ModificationType.REPLACE, "uid", new byte[]{(byte) 0xe4, (byte) 0xb8}));
        for (var modification : invalidSubjects) {
            directory.modify(ALICE_DN, modification);
            assertFailure(UNAVAILABLE, "LDAP_INVALID_SUBJECT",
                    () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        }
        assertThat(binds.get()).isEqualTo(1 + invalidSubjects.size());
    }

    @Test
    void authentikRefusesMultipleMatchesEvenWhenOnlyOneIsAUser() throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() { });
        directory.add(authentikUser("alice", AUTHENTIK_UID));
        directory.add(new Entry("uid=second," + USERS_DN, new Attribute("objectClass", "group"),
                new Attribute("cn", "alice"), new Attribute("uid", "second")));
        assertFailure(AMBIGUOUS_IDENTITY, "LDAP_MULTIPLE",
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isOne();
    }

    @Test
    void authentikRejectsAValidEntryFollowedByAnIncompleteSearch() throws Exception {
        start("ldap", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchResult(InMemoryInterceptedSearchResult search) {
                search.setResult(new LDAPResult(search.getResult().getMessageID(), ResultCode.TIME_LIMIT_EXCEEDED));
            }
        });
        directory.add(authentikUser("alice", AUTHENTIK_UID));
        assertFailure(UNAVAILABLE, "LDAP_UNAVAILABLE",
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"dn", "uid"})
    void rechecksAuthentikDnAndCaseSensitiveUidAfterEmployeeBind(String change) throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchEntry(InMemoryInterceptedSearchEntry search) {
                if (binds.get() == 2) {
                    Entry entry = search.getSearchEntry().duplicate();
                    if (change.equals("dn")) {
                        entry.setDN("cn=moved," + USERS_DN);
                    } else {
                        entry.setAttribute("uid", AUTHENTIK_UID.toLowerCase(java.util.Locale.ROOT));
                    }
                    search.setSearchEntry(entry);
                }
            }
        });
        directory.add(authentikUser("alice", AUTHENTIK_UID));
        assertFailure(INVALID_CREDENTIALS,
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isEqualTo(2);
    }

    @Test
    void matchesLiteralLoginValuesAndRejectsDuplicateEntriesBeforeUserBind() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));
        String literal = "literal*)(uid=*\\)";
        directory.add(user("uid=special," + BASE_DN, literal, new Attribute("entryUUID", SECOND_SUBJECT)));

        assertThat(client.lookup(configuration, SERVICE_PASSWORD, literal).subject()).isEqualTo(SECOND_SUBJECT);
        assertFailure(INVALID_CREDENTIALS, () -> client.lookup(configuration, SERVICE_PASSWORD, "*"));
        assertFailure(INVALID_CREDENTIALS,
                () -> client.lookup(configuration, SERVICE_PASSWORD, "alice*)(objectClass=*)"));

        directory.add(user("uid=second," + BASE_DN, "alice", new Attribute("entryUUID", SECOND_SUBJECT)));
        int bindCount = binds.get();
        assertFailure(AMBIGUOUS_IDENTITY,
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get() - bindCount).isEqualTo(1);
    }

    @Test
    void mapsBinaryAdGuidAndExcludesComputerAccounts() throws Exception {
        start("ldaps", true, LdapDirectoryType.ACTIVE_DIRECTORY, new InMemoryOperationInterceptor() { });
        Entry employee = user(USER_DN, "alice", new Attribute("objectGUID", AD_GUID));
        employee.setAttribute("objectClass", "top", "person", "user");
        employee.setAttribute("sAMAccountName", "alice");
        directory.add(employee);
        Entry machine = user("uid=machine," + BASE_DN, "alice", new Attribute("objectGUID", new byte[16]));
        machine.setAttribute("objectClass", "top", "person", "user", "computer");
        machine.setAttribute("sAMAccountName", "alice");
        directory.add(machine);

        assertThat(client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD).subject())
                .isEqualTo(SUBJECT);
        directory.modify(USER_DN, new Modification(ModificationType.REPLACE, "objectGUID", new byte[15]));
        assertFailure(UNAVAILABLE, "LDAP_INVALID_SUBJECT", () -> client.lookup(configuration, SERVICE_PASSWORD, "alice"));
        directory.modify(USER_DN, new Modification(ModificationType.REPLACE, "objectGUID", AD_GUID, new byte[16]));
        assertFailure(UNAVAILABLE, () -> client.lookup(configuration, SERVICE_PASSWORD, "alice"));
    }

    @Test
    void rejectsMissingMalformedAndMultipleOpenLdapSubjects() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        Entry employee = user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT));
        employee.removeAttribute("entryUUID");
        directory.add(employee);

        assertFailure(UNAVAILABLE, "LDAP_INVALID_SUBJECT", () -> client.lookup(configuration, SERVICE_PASSWORD, "alice"));
        directory.modify(USER_DN, new Modification(ModificationType.REPLACE, "entryUUID", "1-2-3-4-5"));
        assertFailure(UNAVAILABLE, () -> client.lookup(configuration, SERVICE_PASSWORD, "alice"));
        directory.modify(USER_DN, new Modification(ModificationType.REPLACE, "entryUUID", SUBJECT, SECOND_SUBJECT));
        assertFailure(UNAVAILABLE, () -> client.lookup(configuration, SERVICE_PASSWORD, "alice"));
    }

    @Test
    void refusesResultDnOutsideSearchBase() throws Exception {
        start("ldap", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchEntry(InMemoryInterceptedSearchEntry search) {
                Entry returned = search.getSearchEntry().duplicate();
                returned.setDN("uid=alice,ou=other," + ROOT_DN);
                search.setSearchEntry(returned);
            }
        });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));

        assertFailure(INVALID_CREDENTIALS,
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isEqualTo(1);
    }

    @Test
    void refusesReferralAlongsideAnOtherwiseValidIdentity() throws Exception {
        start("ldap", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchResult(InMemoryInterceptedSearchResult search) {
                try {
                    search.sendSearchReference(new SearchResultReference(
                            new String[]{"ldap://127.0.0.1:1/"}, new Control[0]));
                } catch (LDAPException exception) {
                    throw new AssertionError(exception);
                }
            }
        });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));

        assertFailure(UNAVAILABLE,
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(binds.get()).isEqualTo(1);
    }

    @Test
    void refusesIdentityReplacementBetweenSearchAndSuccessfulUserBind() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() {
            @Override
            public void processSimpleBindResult(InMemoryInterceptedSimpleBindResult bind) {
                if (USER_DN.equals(bind.getRequest().getBindDN())
                        && bind.getResult().getResultCode() == ResultCode.SUCCESS) {
                    try {
                        directory.modify(USER_DN, new Modification(ModificationType.REPLACE, "entryUUID", SECOND_SUBJECT));
                    } catch (LDAPException exception) {
                        throw new AssertionError(exception);
                    }
                }
            }
        });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));

        assertFailure(INVALID_CREDENTIALS,
                () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD));
        assertThat(client.lookup(configuration, SERVICE_PASSWORD, "alice").subject()).isEqualTo(SECOND_SUBJECT);
    }

    @Test
    void rejectsUnapprovedDestinationAndBlankPasswordsBeforeDirectoryBind() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        LdapDirectoryClient unapproved = trustedClient(new LdapAccessProperties());

        assertFailure(INVALID_CONFIGURATION, () -> unapproved.probe(configuration, SERVICE_PASSWORD));
        assertFailure(INVALID_CONFIGURATION, () -> client.probe(configuration, ""));
        assertFailure(INVALID_CREDENTIALS, () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", " "));
        assertThat(binds.get()).isZero();
    }

    @Test
    void startTlsDoesNotSendCredentialsToAPlaintextDirectory() throws Exception {
        start("ldap", false, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });

        assertFailure(UNAVAILABLE, "LDAP_TLS", () -> client.probe(configuration, SERVICE_PASSWORD));
        assertThat(binds.get()).isZero();
    }

    @Test
    void directorySearchTimeoutDoesNotBindAsTheEmployee() throws Exception {
        var release = new CountDownLatch(1);
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchRequest(InMemoryInterceptedSearchRequest request) throws LDAPException {
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new LDAPException(ResultCode.LOCAL_ERROR, "Test directory interrupted");
                }
            }
        });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));

        try {
            assertTimeoutPreemptively(Duration.ofSeconds(12), () -> assertFailure(UNAVAILABLE,
                    () -> client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD)));
            assertThat(binds.get()).isEqualTo(1);
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ldap", "ldaps"})
    void rejectsUntrustedCertificatesAndWrongHostNamesBeforeBind(String scheme) throws Exception {
        start(scheme, true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        LdapDirectoryClient jvmTrustClient = new LdapDirectoryClient(approval(configuration.url()));
        String ip = listenAddress.getHostAddress();
        String endpointHost = ip.contains(":") ? "[" + ip + "]" : ip;
        String wrongHostname = scheme + "://" + endpointHost + ":" + directory.getListenPort();
        LdapConnectionConfiguration mismatch = new LdapConnectionConfiguration(AUTHORITY, wrongHostname,
                LdapDirectoryType.OPENLDAP, BASE_DN, null, BIND_DN);
        LdapDirectoryClient trustedWrongHostname = trustedClient(approval(wrongHostname));

        assertFailure(UNAVAILABLE, "LDAP_TLS", () -> jvmTrustClient.probe(configuration, SERVICE_PASSWORD));
        assertFailure(UNAVAILABLE, "LDAP_TLS", () -> trustedWrongHostname.probe(mismatch, SERVICE_PASSWORD));
        assertThat(binds.get()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"member", "uniqueMember", "memberUid"})
    void readsSeparateUserAndGroupPagesWithoutLoginApproval(String member) throws Exception {
        start("ldap", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        var reader = new LdapSyncReader(trustedClient(new LdapAccessProperties()));
        var profile = openProfile(member, 12, 10, 10, 10);
        String bob = "uid=bob," + BASE_DN;
        directory.add(user(bob, "bob", new Attribute("entryUUID", SECOND_SUBJECT)));
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT.toUpperCase(java.util.Locale.ROOT))));
        addGroupBase();
        boolean uid = member.equals("memberUid");
        String nested = "cn=team," + GROUPS_DN;
        directory.add(new Entry(nested, new Attribute("objectClass", "groupOfNames"), new Attribute("cn", "team"),
                new Attribute("entryUUID", SECOND_SUBJECT), new Attribute(member, uid ? "bob" : bob)));
        var references = uid ? new String[]{"alice"}
                : new String[]{"UID=Alice," + BASE_DN, nested, "uid=external,ou=elsewhere," + ROOT_DN};
        directory.add(new Entry("cn=engineering," + GROUPS_DN, new Attribute("objectClass", "groupOfNames"),
                new Attribute("cn", "engineering"), new Attribute("entryUUID", SUBJECT), new Attribute(member, references)));
        assertThat(reader.lookup(profile, SERVICE_PASSWORD, "alice").subject()).isEqualTo(SUBJECT);
        var snapshot = reader.read(profile, SERVICE_PASSWORD);
        assertThat(snapshot.people()).extracting(LdapSyncReader.Person::id).containsExactly(SUBJECT, SECOND_SUBJECT);
        assertThat(snapshot.groups()).containsExactly(new LdapSyncReader.Group(SUBJECT, "engineering", List.of(SUBJECT)),
                new LdapSyncReader.Group(SECOND_SUBJECT, "team", List.of(SECOND_SUBJECT)));
        assertThat(snapshot.skippedNested()).isEqualTo(uid ? 0 : 1);
        assertThat(snapshot.excluded()).isEqualTo(uid ? 0 : 1);
        assertThat(reader.read(profile, SERVICE_PASSWORD)).isEqualTo(snapshot);
        assertReadFailure(reader, openProfile(member, 1, 10, 10, 10), "LIMIT");
        assertReadFailure(reader, openProfile(member, 12, 1, 10, 10), "LIMIT");
        assertReadFailure(reader, openProfile(member, 12, 10, 1, 10), "LIMIT");
        assertReadFailure(reader, openProfile(member, 12, 10, 10, 1), "LIMIT");
        directory.modify(nested, new Modification(ModificationType.REPLACE, member,
                uid ? "missing" : "uid=missing," + BASE_DN));
        assertReadFailure(reader, profile, "GROUPS");
        directory.modify(nested, new Modification(ModificationType.DELETE, member));
        assertReadFailure(reader, profile, "GROUPS");
        assertThat(reader.read(openProfile(null, 12, 10, 0, 0), SERVICE_PASSWORD).people()).hasSize(2);
    }

    @Test
    void batchLookupUsesOneLoginServiceBindAndDoesNotWeakenLookupOrApproval() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));
        directory.add(user("uid=bob," + BASE_DN, "bob", new Attribute("entryUUID", SECOND_SUBJECT)));
        var settings = approval(configuration.url());
        var login = trustedClient(settings);
        var checked = login.withLoginLookup(configuration, SERVICE_PASSWORD, lookup -> {
            var first = lookup.apply("alice");
            assertFailure(INVALID_CREDENTIALS, "LDAP_NOT_FOUND", () -> lookup.apply("*"));
            var second = lookup.apply("bob");
            settings.setEnabled(false);
            assertFailure(INVALID_CONFIGURATION, () -> lookup.apply("alice"));
            return List.of(first.subject(), second.subject());
        });
        assertThat(checked).containsExactly(SUBJECT, SECOND_SUBJECT);
        assertThat(binds.get()).isOne();
    }

    @Test
    void rejectsDuplicateStableIdentitiesAcrossPagesAndDoesNotInferAnEmptyScope() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        var reader = new LdapSyncReader(client);
        var profile = openProfile(null, 10, 10, 0, 0);
        assertThat(reader.read(profile, SERVICE_PASSWORD).people()).isEmpty();
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));
        directory.add(user("uid=other," + BASE_DN, "other", new Attribute("entryUUID", SUBJECT)));
        assertReadFailure(reader, profile, "IDENTITY");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "repeated", "timeout", "denied", "reference"})
    void discardsPartialReadsAndRejectsBrokenPaging(String failure) throws Exception {
        var pages = new AtomicInteger();
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() {
            private Control[] previous;

            @Override
            public void processSearchResult(InMemoryInterceptedSearchResult search) {
                LDAPResult result = search.getResult();
                if (pages.incrementAndGet() == 1) {
                    previous = result.getResponseControls();
                    return;
                }
                int id = result.getMessageID();
                switch (failure) {
                    case "missing" -> search.setResult(new LDAPResult(id, ResultCode.SUCCESS));
                    case "repeated" -> search.setResult(new LDAPResult(id, ResultCode.SUCCESS, null, null,
                            (String[]) null, previous));
                    case "timeout" -> search.setResult(new LDAPResult(id, ResultCode.TIME_LIMIT_EXCEEDED));
                    case "denied" -> search.setResult(new LDAPResult(id, ResultCode.INSUFFICIENT_ACCESS_RIGHTS));
                    case "reference" -> {
                        try {
                            search.sendSearchReference(new SearchResultReference(new String[]{"ldap://localhost:1/"},
                                    new Control[0]));
                        } catch (LDAPException invalid) {
                            throw new AssertionError(invalid);
                        }
                    }
                }
            }
        });
        directory.add(user(USER_DN, "alice", new Attribute("entryUUID", SUBJECT)));
        directory.add(user("uid=bob," + BASE_DN, "bob", new Attribute("entryUUID", SECOND_SUBJECT)));
        assertReadFailure(new LdapSyncReader(client), openProfile(null, 10, 10, 0, 0),
                failure.equals("denied") ? "ACCESS" : "PAGING");
        assertThat(pages.get()).isEqualTo(2);
    }

    @Test
    void blankOptionalProfileAttributeIsReadAsNoValue() throws Exception {
        // authentik returns an empty mail value for a user without an address; that is not a bad identity.
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchResult(InMemoryInterceptedSearchResult search) {
                search.setResult(new LDAPResult(search.getResult().getMessageID(), ResultCode.SUCCESS));
            }
        });
        var entry = authentikUser("alice", AUTHENTIK_UID);
        entry.setAttribute("mail", "");
        directory.add(entry);
        var profile = new LdapSyncProfile(configuration, "uid", "goauthentik.io/ldap/user", "displayName", "mail",
                null, null, null, null, null, null, null, null, 1, 10, 10, 0, 0);
        var identity = new LdapSyncReader(client).lookup(profile, SERVICE_PASSWORD, "alice");
        assertThat(identity.subject()).isEqualTo(AUTHENTIK_UID);
        assertThat(identity.email()).isNull();
    }

    @Test
    void authentikEmployeeLookupDoesNotProveCompleteDirectoryPaging() throws Exception {
        start("ldaps", true, LdapDirectoryType.AUTHENTIK, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchResult(InMemoryInterceptedSearchResult search) {
                search.setResult(new LDAPResult(search.getResult().getMessageID(), ResultCode.SUCCESS));
            }
        });
        directory.add(authentikUser("alice", AUTHENTIK_UID));
        var reader = new LdapSyncReader(client);
        var profile = new LdapSyncProfile(configuration, "uid", "goauthentik.io/ldap/user", "displayName", "mail",
                null, null, null, null, null, null, null, null, 1, 10, 10, 0, 0);
        assertThat(reader.lookup(profile, SERVICE_PASSWORD, "alice").subject()).isEqualTo(AUTHENTIK_UID);
        assertReadFailure(reader, profile, "PAGING");
        assertThat(client.authenticate(configuration, SERVICE_PASSWORD, "alice", USER_PASSWORD).subject())
                .isEqualTo(AUTHENTIK_UID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"complete", "gap", "missing", "wrongId", "wrongCount", "interrupted"})
    void adRequiresContiguousRangesFromTheSameGroupAndOnlyUsesAccountDisableBit(String outcome) throws Exception {
        String bob = "cn=bob," + BASE_DN;
        String groupDn = "cn=west," + GROUPS_DN;
        var ranges = new AtomicInteger();
        start("ldaps", true, LdapDirectoryType.ACTIVE_DIRECTORY, new InMemoryOperationInterceptor() {
            @Override
            public void processSearchRequest(InMemoryInterceptedSearchRequest search) throws LDAPException {
                var request = search.getRequest();
                if (request.getScope() == SearchScope.BASE && request.getBaseDN().equalsIgnoreCase(groupDn)) {
                    if (!request.getAttributeList().contains("member;range=1-*") || outcome.equals("interrupted")) {
                        throw new LDAPException(ResultCode.TIME_LIMIT_EXCEEDED);
                    }
                    ranges.incrementAndGet();
                }
            }

            @Override
            public void processSearchEntry(InMemoryInterceptedSearchEntry search) {
                var entry = search.getSearchEntry().duplicate();
                if (!entry.getDN().equalsIgnoreCase(groupDn)) {
                    return;
                }
                entry.removeAttribute("member");
                if (ranges.get() == 0) {
                    entry.setAttribute(outcome.equals("wrongCount") ? "member;range=0-1" : "member;range=0-0", USER_DN);
                } else if (!outcome.equals("missing")) {
                    entry.setAttribute(outcome.equals("gap") ? "member;range=2-*" : "member;range=1-*", bob);
                    if (outcome.equals("wrongId")) {
                        entry.setAttribute("objectGUID", new byte[16]);
                    }
                }
                search.setSearchEntry(entry);
            }
        });
        directory.add(adUser(USER_DN, "alice", AD_GUID, "514"));
        directory.add(adUser(bob, "bob", new byte[16], "528"));
        addGroupBase();
        directory.add(new Entry(groupDn, new Attribute("objectClass", "group"), new Attribute("cn", "west"),
                new Attribute("objectGUID", AD_GUID), new Attribute("member", USER_DN, bob)));
        var reader = new LdapSyncReader(client);
        var profile = new LdapSyncProfile(configuration, "objectGUID", "user", null, null, null, null, GROUPS_DN,
                "group", "objectGUID", "member", "userAccountControl", "ACCOUNTDISABLE", 2, 10, 10, 2, 10);
        if (!outcome.equals("complete")) {
            assertReadFailure(reader, profile, "GROUPS");
            return;
        }
        var snapshot = reader.read(profile, SERVICE_PASSWORD);
        assertThat(snapshot.people()).extracting(LdapSyncReader.Person::disabled).containsExactly(false, true);
        assertThat(snapshot.groups()).containsExactly(new LdapSyncReader.Group(SUBJECT, "west",
                List.of("00000000-0000-0000-0000-000000000000", SUBJECT)));
        assertThat(ranges.get()).isOne();
        // D6: a missing disable signal is not an explicit disable and must not abort the round.
        directory.modify(USER_DN, new Modification(ModificationType.DELETE, "userAccountControl"));
        var peopleOnly = new LdapSyncProfile(configuration, "objectGUID", "user", null, null, null, null, null,
                null, null, null, "userAccountControl", "ACCOUNTDISABLE", 2, 10, 10, 0, 0);
        assertThat(reader.read(peopleOnly, SERVICE_PASSWORD).people())
                .extracting(LdapSyncReader.Person::disabled).containsExactly(false, false);
    }

    @Test
    void adGroupWithoutMemberAttributeReadsAsAnEmptyGroup() throws Exception {
        start("ldaps", true, LdapDirectoryType.ACTIVE_DIRECTORY, new InMemoryOperationInterceptor() { });
        addGroupBase();
        directory.add(adUser(USER_DN, "alice", AD_GUID, "512"));
        directory.add(new Entry("cn=empty," + GROUPS_DN, new Attribute("objectClass", "group"),
                new Attribute("cn", "empty"), new Attribute("objectGUID", AD_GUID)));
        var profile = new LdapSyncProfile(configuration, "objectGUID", "user", null, null, null, null, GROUPS_DN,
                "group", "objectGUID", "member", "userAccountControl", "ACCOUNTDISABLE", 2, 10, 10, 2, 10);
        assertThat(new LdapSyncReader(client).read(profile, SERVICE_PASSWORD).groups())
                .containsExactly(new LdapSyncReader.Group(SUBJECT, "empty", List.of()));
    }

    @Test
    void customLoginAndSyncUseTheSameExactSingleValuedIdentityRule() throws Exception {
        start("ldaps", true, LdapDirectoryType.OPENLDAP, new InMemoryOperationInterceptor() { });
        String url = configuration.url();
        var settings = approval(url);
        settings.setAllowedOrganizations(Set.of("corp"));
        settings.setApprovedCustomProfiles(Map.of(AUTHORITY, new LdapAccessProperties.CustomProfile(
                "corp", url, BASE_DN, List.of("uid"), "inetOrgPerson", "staffKey")));
        var login = settings.loginConfiguration(AUTHORITY, url, LdapDirectoryType.CUSTOM, BASE_DN, "uid", BIND_DN);
        var profile = new LdapSyncProfile(login, "staffKey", "inetOrgPerson", "displayName", "mail", "department",
                "employeeNumber", null, null, null, null, "status", "off", 1, 10, 10, 0, 0);
        var employee = user(USER_DN, "alice", new Attribute("staffKey", "Case-Exact"));
        employee.setAttribute("department", "Sales");
        employee.setAttribute("employeeNumber", "415");
        employee.setAttribute("status", "off");
        directory.add(employee);
        var custom = trustedClient(settings);
        assertThat(custom.authenticate(login, SERVICE_PASSWORD, "alice", USER_PASSWORD).subject()).isEqualTo("Case-Exact");
        var reader = new LdapSyncReader(custom);
        assertThat(reader.read(profile, SERVICE_PASSWORD).people()).containsExactly(new LdapSyncReader.Person(
                "Case-Exact", "alice", "Alice Example", "alice@example.org", "Sales", "415", true));
        directory.modify(USER_DN, new Modification(ModificationType.REPLACE, "staffKey", "one", "two"));
        assertFailure(UNAVAILABLE, "LDAP_INVALID_SUBJECT", () -> custom.lookup(login, SERVICE_PASSWORD, "alice"));
        settings.setApprovedCustomProfiles(Map.of());
        assertFailure(INVALID_CONFIGURATION, () -> custom.lookup(login, SERVICE_PASSWORD, "alice"));
    }

    private static Entry adUser(String dn, String login, byte[] guid, String status) {
        var user = user(dn, login, new Attribute("objectGUID", guid));
        user.setAttribute("objectClass", "person", "user");
        user.setAttribute("sAMAccountName", login);
        user.setAttribute("userAccountControl", status);
        return user;
    }

    private void addGroupBase() throws LDAPException {
        directory.add(new Entry(GROUPS_DN, new Attribute("objectClass", "organizationalUnit"),
                new Attribute("ou", "groups")));
    }

    private LdapSyncProfile openProfile(String member, int pages, int users, int groups, int edges) {
        return new LdapSyncProfile(configuration, "entryUUID", "inetOrgPerson", "displayName", "mail", null, null,
                member == null ? null : GROUPS_DN, "groupOfNames", "entryUUID", member, null, null,
                1, pages, users, groups, edges);
    }

    private static void assertReadFailure(LdapSyncReader reader, LdapSyncProfile profile, String code) {
        assertThatThrownBy(() -> reader.read(profile, SERVICE_PASSWORD))
                .isInstanceOfSatisfying(LdapSyncReader.ReadFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(code);
                    assertThat(failure.getCause()).isNull();
                });
    }

    private void start(String scheme, boolean startTls, LdapDirectoryType type,
                       InMemoryOperationInterceptor interceptor) throws Exception {
        InMemoryListenerConfig listener = scheme.equals("ldaps")
                ? InMemoryListenerConfig.createLDAPSConfig("directory", listenAddress, 0, serverSsl, null)
                : InMemoryListenerConfig.createLDAPConfig("directory", listenAddress, 0, startTls ? serverStartTls : null);
        InMemoryDirectoryServerConfig memoryConfig = new InMemoryDirectoryServerConfig(ROOT_DN);
        memoryConfig.setListenerConfigs(listener);
        memoryConfig.setSchema(null);
        memoryConfig.setGenerateOperationalAttributes(false);
        memoryConfig.setAuthenticationRequiredOperationTypes(OperationType.SEARCH);
        memoryConfig.addAdditionalBindCredentials(BIND_DN, SERVICE_PASSWORD);
        memoryConfig.addInMemoryOperationInterceptor(interceptor);
        memoryConfig.addInMemoryOperationInterceptor(new InMemoryOperationInterceptor() {
            @Override
            public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest bind) {
                binds.incrementAndGet();
            }
        });
        directory = new InMemoryDirectoryServer(memoryConfig);
        directory.startListening();
        directory.add(new Entry(ROOT_DN, new Attribute("objectClass", "top", "domain"),
                new Attribute("dc", "example")));
        boolean authentik = type == LdapDirectoryType.AUTHENTIK;
        String base = authentik ? USERS_DN : BASE_DN;
        directory.add(new Entry(base, new Attribute("objectClass", "top", "organizationalUnit"),
                new Attribute("ou", authentik ? "users" : "people")));
        String url = scheme + "://localhost:" + directory.getListenPort();
        configuration = new LdapConnectionConfiguration(AUTHORITY, url, type, base, null, BIND_DN);
        var properties = approval(url);
        if (authentik) {
            properties.setApprovedAuthentikEndpoints(Map.of(AUTHORITY, List.of(url)));
        }
        client = trustedClient(properties);
    }

    private static Entry authentikUser(String login, String uid) {
        return new Entry(new RDN("cn", login) + "," + USERS_DN,
                new Attribute("objectClass", "user", "organizationalPerson", "goauthentik.io/ldap/user"),
                new Attribute("cn", login), new Attribute("uid", uid), new Attribute("displayName", "Alice Example"),
                new Attribute("mail", "alice@example.org"), new Attribute("userPassword", USER_PASSWORD));
    }

    private static Entry user(String dn, String loginName, Attribute subject) {
        return new Entry(dn, new Attribute("objectClass", "top", "inetOrgPerson"),
                new Attribute("uid", loginName), new Attribute("displayName", "Alice Example"),
                new Attribute("mail", "alice@example.org"), new Attribute("userPassword", USER_PASSWORD), subject);
    }

    private static LdapDirectoryClient trustedClient(LdapAccessProperties properties) {
        return new LdapDirectoryClient(properties, () -> trustedClientSsl);
    }

    private static LdapAccessProperties approval(String url) {
        LdapAccessProperties properties = new LdapAccessProperties();
        properties.setEnabled(true);
        properties.setApprovedEndpoints(Map.of(AUTHORITY, Set.of(url)));
        return properties;
    }

    private static void assertFailure(LdapDirectoryException.Reason reason, Executable operation) {
        assertFailure(reason, null, operation);
    }

    private static void assertFailure(LdapDirectoryException.Reason reason, String diagnostic, Executable operation) {
        assertThatThrownBy(operation::execute).isInstanceOfSatisfying(LdapDirectoryException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            if (diagnostic != null) {
                assertThat(failure.diagnosticCode()).isEqualTo(diagnostic);
            }
            assertThat(failure.getMessage()).isEqualTo(reason.name());
            assertThat(failure.getCause()).isNull();
        });
    }
}
