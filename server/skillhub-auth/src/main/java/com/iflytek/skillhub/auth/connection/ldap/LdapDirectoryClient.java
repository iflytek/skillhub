package com.iflytek.skillhub.auth.connection.ldap;

import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_BASE;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_INVALID_SUBJECT;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_INVALID_USER;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_NOT_FOUND;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_SERVICE_BIND;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_TLS;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.AMBIGUOUS_IDENTITY;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CREDENTIALS;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.UNAVAILABLE;

import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.DereferencePolicy;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchRequest;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchResultListener;
import com.unboundid.ldap.sdk.SearchResultReference;
import com.unboundid.ldap.sdk.SearchScope;
import com.unboundid.ldap.sdk.SimpleBindRequest;
import com.unboundid.ldap.sdk.StartTLSPostConnectProcessor;
import com.unboundid.util.args.IPAddressArgumentValueValidator;
import com.unboundid.util.ssl.HostNameSSLSocketVerifier;
import com.unboundid.util.ssl.SSLSocketVerifier;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class LdapDirectoryClient {
    private static final int CONNECT_TIMEOUT_MILLIS = 2000;
    private static final int SEARCH_TIMEOUT_SECONDS = 2;
    private static final int RESPONSE_TIMEOUT_MILLIS = 3000;
    private static final int MAX_MESSAGE_BYTES = 256 * 1024;
    private static final int MAX_CONCURRENT_REQUESTS = 8;
    private static final int MAX_CONCURRENT_PER_AUTHORITY = 2;
    private static final int MAX_LOGIN_LENGTH = 512;
    private static final int MAX_PASSWORD_LENGTH = 4096;
    private static final LDAPConnectionOptions CONNECTION_OPTIONS = connectionOptions();
    private static final Filter OPENLDAP_ENTRIES = Filter.createNOTFilter(Filter.createORFilter(
            Filter.createEqualityFilter("objectClass", "alias"),
            Filter.createEqualityFilter("objectClass", "referral")));
    private static final Filter AD_USERS = Filter.createANDFilter(
            Filter.createEqualityFilter("objectClass", "user"),
            Filter.createNOTFilter(Filter.createEqualityFilter("objectClass", "computer")));

    private final LdapAccessProperties accessProperties;
    private final Supplier<SSLSocketFactory> tlsFactory;
    private final Map<String, Integer> activeByAuthority = new HashMap<>();
    private int activeRequests;

    @Autowired
    public LdapDirectoryClient(LdapAccessProperties accessProperties) {
        this(accessProperties, LdapDirectoryClient::jvmDefaultSocketFactory);
    }

    LdapDirectoryClient(LdapAccessProperties accessProperties, Supplier<SSLSocketFactory> tlsFactory) {
        this.accessProperties = accessProperties;
        this.tlsFactory = tlsFactory;
    }

    public void probe(LdapConnectionConfiguration configuration, String servicePassword) {
        withServiceConnection(configuration, servicePassword, service -> {
            try {
                SearchResultEntry root = search(service, configuration.baseDn(), SearchScope.BASE,
                        Filter.createPresenceFilter("objectClass"), "1.1");
                if (root == null || !parsedDn(root.getDN()).equals(parsedDn(configuration.baseDn()))) {
                    throw new LdapDirectoryException(INVALID_CONFIGURATION);
                }
            } catch (LdapDirectoryException failure) {
                if (failure.reason() == UNAVAILABLE) {
                    throw failure;
                }
                throw new LdapDirectoryException(failure.reason(), LDAP_BASE);
            }
            return null;
        });
    }

    public LdapDirectoryIdentity lookup(
            LdapConnectionConfiguration configuration, String servicePassword, String loginName) {
        requireLoginName(loginName);
        return withServiceConnection(configuration, servicePassword,
                service -> findIdentity(service, configuration, loginName).identity());
    }

    /** Reuse one approved login bind for a batch of independent, size-limited employee checks. */
    public <T> T withLoginLookup(LdapConnectionConfiguration configuration, String servicePassword,
                                 Function<Function<String, LdapDirectoryIdentity>, T> operation) {
        return withServiceConnection(configuration, servicePassword, service -> operation.apply(loginName -> {
            requireLoginName(loginName);
            accessProperties.validateApproval(configuration);
            return findIdentity(service, configuration, loginName).identity();
        }));
    }

    public LdapDirectoryIdentity authenticate(
            LdapConnectionConfiguration configuration, String servicePassword, String loginName, String password) {
        requireLoginName(loginName);
        if (!validPassword(password)) {
            throw new LdapDirectoryException(INVALID_CREDENTIALS);
        }
        return withServiceConnection(configuration, servicePassword, service -> {
            DirectoryMatch beforeBind = findIdentity(service, configuration, loginName);
            // Use the same directory server address while preserving TLS verification of the approved host.
            try (LDAPConnection user = open(configuration, service.getConnectedInetAddress())) {
                bind(user, beforeBind.dn().toString(), password, true);
            }
            DirectoryMatch afterBind = findIdentity(service, configuration, loginName);
            if (!beforeBind.dn().equals(afterBind.dn())
                    || !beforeBind.identity().subject().equals(afterBind.identity().subject())) {
                throw new LdapDirectoryException(INVALID_CREDENTIALS);
            }
            return afterBind.identity();
        });
    }

    private <T> T withServiceConnection(
            LdapConnectionConfiguration configuration, String password, Function<LDAPConnection, T> operation) {
        accessProperties.validateApproval(configuration);
        return withDirectoryConnection(configuration, password, operation);
    }

    // Directory sync has its own deployment approval and credentials, independent of login enablement.
    <T> T withDirectoryConnection(LdapConnectionConfiguration configuration, String password,
                                  Function<LDAPConnection, T> operation) {
        if (!validPassword(password)) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION, LDAP_SERVICE_BIND);
        }
        String authority = configuration.authority();
        acquireSlot(authority);
        try (LDAPConnection service = open(configuration, null)) {
            bind(service, configuration.bindDn(), password, false);
            return operation.apply(service);
        } finally {
            releaseSlot(authority);
        }
    }

    private LDAPConnection open(LdapConnectionConfiguration configuration, InetAddress address) {
        URI endpoint = URI.create(configuration.url());
        String host = endpoint.getHost();
        if (host.startsWith("[")) {
            host = host.substring(1, host.length() - 1);
        }
        int port = endpoint.getPort();
        boolean directTls = endpoint.getScheme().equals("ldaps");
        SSLSocketFactory ssl = tlsFactory.get();
        LDAPConnection connection = new LDAPConnection(
                directTls ? ssl : SocketFactory.getDefault(), CONNECTION_OPTIONS);
        try {
            if (address == null) {
                connection.connect(host, port);
            } else {
                connection.connect(host, address, port, CONNECT_TIMEOUT_MILLIS);
            }
            if (!directTls) {
                new StartTLSPostConnectProcessor(ssl).processPreAuthenticatedConnection(connection);
            }
            return connection;
        } catch (LDAPException exception) {
            connection.close();
            throw new LdapDirectoryException(UNAVAILABLE, LDAP_TLS);
        }
    }

    private static void bind(LDAPConnection connection, String dn, String password, boolean userBind) {
        try {
            connection.bind(new SimpleBindRequest(dn, password));
        } catch (LDAPException exception) {
            ResultCode code = exception.getResultCode();
            boolean rejected = code == ResultCode.INVALID_CREDENTIALS || code == ResultCode.NO_SUCH_OBJECT;
            var reason = directoryFailureReason(code);
            if (userBind || (!rejected && reason == UNAVAILABLE)) {
                throw new LdapDirectoryException(rejected ? INVALID_CREDENTIALS : reason);
            }
            throw new LdapDirectoryException(INVALID_CONFIGURATION, LDAP_SERVICE_BIND);
        }
    }

    private static DirectoryMatch findIdentity(
            LDAPConnection service, LdapConnectionConfiguration configuration, String loginName) {
        Filter login = Filter.createEqualityFilter(configuration.loginAttribute(), loginName);
        String base = configuration.baseDn();
        SearchResultEntry entry = switch (configuration.directoryType()) {
            case OPENLDAP -> search(service, base, SearchScope.SUB, Filter.createANDFilter(OPENLDAP_ENTRIES, login),
                    "entryUUID", "displayName", "mail");
            case ACTIVE_DIRECTORY -> search(service, base, SearchScope.SUB, Filter.createANDFilter(AD_USERS, login),
                    "objectGUID", "displayName", "mail");
            case AUTHENTIK -> search(service, base, SearchScope.SUB, login,
                    "objectClass", "cn", "uid", "displayName", "mail");
            case CUSTOM -> search(service, base, SearchScope.SUB,
                    Filter.createANDFilter(userFilter(configuration.directoryType(), configuration.userClass()), login),
                    "objectClass", configuration.stableAttribute(), "displayName", "mail");
        };
        if (entry == null) {
            throw new LdapDirectoryException(INVALID_CREDENTIALS, LDAP_NOT_FOUND);
        }
        DN dn = parsedDn(entry.getDN());
        boolean includeBase = configuration.directoryType() != LdapDirectoryType.AUTHENTIK;
        if (!dn.isDescendantOf(parsedDn(base), includeBase) || dn.equals(parsedDn(configuration.bindDn()))) {
            throw new LdapDirectoryException(INVALID_CREDENTIALS);
        }
        String subject = switch (configuration.directoryType()) {
            case OPENLDAP -> entryUuid(entry);
            case ACTIVE_DIRECTORY -> objectGuid(entry);
            case AUTHENTIK -> authentikUid(entry, loginName);
            case CUSTOM -> {
                requireCustomUser(entry, configuration.userClass());
                yield stableId(entry, configuration.stableAttribute());
            }
        };
        return new DirectoryMatch(dn, new LdapDirectoryIdentity(subject, loginName,
                optionalProfileValue(entry, "displayName", 512), optionalProfileValue(entry, "mail", 320)));
    }

    static Filter userFilter(LdapDirectoryType type, String userClass) {
        if (type == LdapDirectoryType.ACTIVE_DIRECTORY) {
            return AD_USERS;
        }
        Filter people = Filter.createEqualityFilter("objectClass", userClass);
        return type == LdapDirectoryType.AUTHENTIK ? people : Filter.createANDFilter(OPENLDAP_ENTRIES, people);
    }

    static void requireCustomUser(SearchResultEntry entry, String userClass) {
        if (!entry.hasObjectClass(userClass) || entry.hasObjectClass("goauthentik.io/ldap/user")
                || entry.hasObjectClass("goauthentik.io/ldap/group") || entry.hasObjectClass("computer")
                || entry.hasObjectClass("group") || entry.hasObjectClass("groupOfNames")
                || entry.hasObjectClass("groupOfUniqueNames") || entry.hasObjectClass("posixGroup")
                || entry.hasObjectClass("alias") || entry.hasObjectClass("referral")) {
            throw new LdapDirectoryException(INVALID_CREDENTIALS, LDAP_INVALID_USER);
        }
    }

    static SearchResultEntry search(LDAPConnection connection, String baseDn, SearchScope scope,
                                           Filter filter, String... attributes) {
        UniqueEntry result = new UniqueEntry();
        SearchRequest request = new SearchRequest(result, baseDn, scope, DereferencePolicy.NEVER,
                2, SEARCH_TIMEOUT_SECONDS, false, filter, attributes);
        try {
            connection.search(request);
            return result.entry;
        } catch (LDAPException exception) {
            ResultCode code = exception.getResultCode();
            if (code == ResultCode.SIZE_LIMIT_EXCEEDED) {
                throw new LdapDirectoryException(AMBIGUOUS_IDENTITY);
            }
            var reason = directoryFailureReason(code);
            if (reason == INVALID_CONFIGURATION) {
                throw new LdapDirectoryException(reason, LDAP_BASE);
            }
            throw new LdapDirectoryException(reason);
        }
    }

    private static DN parsedDn(String value) {
        try {
            return new DN(value);
        } catch (LDAPException exception) {
            throw new LdapDirectoryException(UNAVAILABLE, LDAP_INVALID_USER);
        }
    }

    static String authentikUid(SearchResultEntry entry, String loginName) {
        if (!entry.hasObjectClass("goauthentik.io/ldap/user") || entry.hasObjectClass("group")
                || entry.hasObjectClass("goauthentik.io/ldap/group")
                || entry.hasObjectClass("goauthentik.io/ldap/virtual-group")
                || !loginName.equals(singleUtf8Value(entry, "cn", INVALID_CREDENTIALS, LDAP_INVALID_USER))) {
            throw new LdapDirectoryException(INVALID_CREDENTIALS);
        }
        return opaqueId(entry, "uid", LdapDirectoryType.AUTHENTIK);
    }

    static String stableId(SearchResultEntry entry, String attribute) {
        if ("objectGUID".equalsIgnoreCase(attribute)) {
            return objectGuid(entry);
        }
        if ("entryUUID".equalsIgnoreCase(attribute)) {
            return entryUuid(entry);
        }
        return opaqueId(entry, attribute, LdapDirectoryType.CUSTOM);
    }

    private static String opaqueId(SearchResultEntry entry, String attribute, LdapDirectoryType type) {
        String uid = singleUtf8Value(entry, attribute, UNAVAILABLE, LDAP_INVALID_SUBJECT);
        if (uid.isEmpty() || !uid.equals(uid.strip()) || Character.isSpaceChar(uid.codePointAt(0))
                || Character.isSpaceChar(uid.codePointBefore(uid.length()))) {
            throw new LdapDirectoryException(UNAVAILABLE, LDAP_INVALID_SUBJECT);
        }
        try {
            return new SubjectRef(type.subjectType(), uid).value();
        } catch (IllegalArgumentException invalid) {
            throw new LdapDirectoryException(UNAVAILABLE, LDAP_INVALID_SUBJECT);
        }
    }

    static String singleUtf8Value(SearchResultEntry entry, String attribute,
                                          LdapDirectoryException.Reason reason,
                                          LdapDirectoryException.Diagnostic diagnostic) {
        byte[][] values = entry.getAttributeValueByteArrays(attribute);
        if (values == null || values.length != 1) {
            throw new LdapDirectoryException(reason, diagnostic);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(values[0])).toString();
        } catch (CharacterCodingException invalid) {
            throw new LdapDirectoryException(reason, diagnostic);
        }
    }

    private static String entryUuid(SearchResultEntry entry) {
        String[] values = entry.getAttributeValues("entryUUID");
        if (values != null && values.length == 1 && values[0].length() == 36) {
            try {
                String canonical = UUID.fromString(values[0]).toString();
                if (canonical.equalsIgnoreCase(values[0])) {
                    return canonical;
                }
            } catch (IllegalArgumentException exception) {
                throw new LdapDirectoryException(UNAVAILABLE, LDAP_INVALID_SUBJECT);
            }
        }
        throw new LdapDirectoryException(UNAVAILABLE, LDAP_INVALID_SUBJECT);
    }

    private static String objectGuid(SearchResultEntry entry) {
        byte[][] values = entry.getAttributeValueByteArrays("objectGUID");
        if (values == null || values.length != 1 || values[0].length != 16) {
            throw new LdapDirectoryException(UNAVAILABLE, LDAP_INVALID_SUBJECT);
        }
        // Active Directory stores the first three UUID fields little-endian and the last two in network order.
        ByteBuffer bytes = ByteBuffer.wrap(values[0]).order(ByteOrder.LITTLE_ENDIAN);
        long first = Integer.toUnsignedLong(bytes.getInt());
        long second = Short.toUnsignedLong(bytes.getShort());
        long third = Short.toUnsignedLong(bytes.getShort());
        return new UUID((first << 32) | (second << 16) | third,
                bytes.order(ByteOrder.BIG_ENDIAN).getLong()).toString();
    }

    private static String optionalProfileValue(SearchResultEntry entry, String attribute, int maximumLength) {
        String[] values = entry.getAttributeValues(attribute);
        if (values == null || values.length != 1 || values[0].isBlank() || values[0].length() > maximumLength
                || values[0].chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return values[0];
    }

    private static LdapDirectoryException.Reason directoryFailureReason(ResultCode code) {
        if (code == ResultCode.NO_SUCH_OBJECT || code == ResultCode.INSUFFICIENT_ACCESS_RIGHTS
                || code == ResultCode.INVALID_DN_SYNTAX || code == ResultCode.INAPPROPRIATE_MATCHING
                || code == ResultCode.UNDEFINED_ATTRIBUTE_TYPE || code == ResultCode.FILTER_ERROR) {
            return INVALID_CONFIGURATION;
        }
        return UNAVAILABLE;
    }

    static void requireLoginName(String loginName) {
        if (loginName == null || loginName.length() > MAX_LOGIN_LENGTH || loginName.isBlank()
                || loginName.codePoints().anyMatch(c -> Character.isISOControl(c) || isUnpairedSurrogate(c))) {
            throw new LdapDirectoryException(INVALID_CREDENTIALS);
        }
    }

    private static boolean validPassword(String password) {
        return password != null && password.length() <= MAX_PASSWORD_LENGTH && !password.isBlank()
                && password.codePoints().noneMatch(LdapDirectoryClient::isUnpairedSurrogate);
    }

    private static boolean isUnpairedSurrogate(int codePoint) {
        return codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
    }

    private synchronized void acquireSlot(String authority) {
        int directoryRequests = activeByAuthority.getOrDefault(authority, 0);
        if (activeRequests >= MAX_CONCURRENT_REQUESTS || directoryRequests >= MAX_CONCURRENT_PER_AUTHORITY) {
            throw new LdapDirectoryException(UNAVAILABLE);
        }
        activeByAuthority.put(authority, directoryRequests + 1);
        activeRequests++;
    }

    private synchronized void releaseSlot(String authority) {
        int directoryRequests = activeByAuthority.get(authority);
        if (directoryRequests == 1) {
            activeByAuthority.remove(authority);
        } else {
            activeByAuthority.put(authority, directoryRequests - 1);
        }
        activeRequests--;
    }

    private static LDAPConnectionOptions connectionOptions() {
        LDAPConnectionOptions options = new LDAPConnectionOptions();
        options.setConnectTimeoutMillis(CONNECT_TIMEOUT_MILLIS);
        options.setResponseTimeoutMillis(RESPONSE_TIMEOUT_MILLIS);
        options.setFollowReferrals(false);
        options.setUseSchema(false);
        options.setUseSynchronousMode(true);
        options.setMaxMessageSize(MAX_MESSAGE_BYTES);
        options.setSSLSocketVerifier(new EndpointVerifier());
        return options;
    }

    private static final class EndpointVerifier extends SSLSocketVerifier {
        private final HostNameSSLSocketVerifier dns = new HostNameSSLSocketVerifier(true, false);

        @Override
        public void verifySSLSocket(String host, int port, SSLSocket socket) throws LDAPException {
            if (!IPAddressArgumentValueValidator.isValidNumericIPAddress(host)) {
                dns.verifySSLSocket(host, port, socket);
                return;
            }
            // The SDK's hostname verifier accepts any trusted certificate for a loopback IP.
            // IP endpoints must match an IP SAN, including loopback and private addresses.
            try {
                var expected = InetAddress.getByName(host);
                var certificate = (X509Certificate) socket.getSession().getPeerCertificates()[0];
                var names = certificate.getSubjectAlternativeNames();
                if (names != null) {
                    for (var name : names) {
                        if (Integer.valueOf(7).equals(name.get(0)) && name.get(1) instanceof String address
                                && IPAddressArgumentValueValidator.isValidNumericIPAddress(address)
                                && expected.equals(InetAddress.getByName(address))) {
                            return;
                        }
                    }
                }
            } catch (UnknownHostException | SSLPeerUnverifiedException | CertificateParsingException invalid) {
                throw new LDAPException(ResultCode.CONNECT_ERROR, "Unable to verify directory endpoint address");
            }
            throw new LDAPException(ResultCode.CONNECT_ERROR, "Directory certificate does not match endpoint address");
        }
    }

    private static SSLSocketFactory jvmDefaultSocketFactory() {
        try {
            return SSLContext.getDefault().getSocketFactory();
        } catch (NoSuchAlgorithmException exception) {
            throw new LdapDirectoryException(UNAVAILABLE, LDAP_TLS);
        }
    }

    private record DirectoryMatch(DN dn, LdapDirectoryIdentity identity) {
        @Override
        public String toString() {
            return "DirectoryMatch[redacted]";
        }
    }

    private static final class UniqueEntry implements SearchResultListener {
        private SearchResultEntry entry;

        @Override
        public void searchEntryReturned(SearchResultEntry received) {
            if (entry != null) {
                throw new LdapDirectoryException(AMBIGUOUS_IDENTITY);
            }
            entry = received;
        }

        @Override
        public void searchReferenceReturned(SearchResultReference reference) {
            throw new LdapDirectoryException(UNAVAILABLE);
        }
    }
}
