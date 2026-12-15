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
