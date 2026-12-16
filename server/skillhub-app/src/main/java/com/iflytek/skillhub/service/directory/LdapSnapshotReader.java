package com.iflytek.skillhub.service.directory;

import com.iflytek.skillhub.config.DirectoryPullProperties.Profile;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.unboundid.asn1.ASN1OctetString;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.DereferencePolicy;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchRequest;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;
import com.unboundid.ldap.sdk.controls.SimplePagedResultsControl;
import com.unboundid.util.ssl.HostNameSSLSocketVerifier;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocketFactory;
import org.springframework.stereotype.Component;

/** Read-only LDAPS. Select groups by immutable IDs, never by CN or DN. */
@Component
class LdapSnapshotReader {
    private static final Pattern RANGE = Pattern.compile("member;range=([0-9]{1,7})-([0-9]{1,7}|\\*)");
    private static final Filter PRESENT = Filter.createPresenceFilter("objectClass");

    DirectorySnapshot read(Profile profile) {
        try {
            URI endpoint = URI.create(profile.url());
            if (!"ldaps".equals(endpoint.getScheme()) || endpoint.getHost() == null || endpoint.getUserInfo() != null
                    || endpoint.getPort() > 65535 || endpoint.getPort() == 0 || !endpoint.getPath().isEmpty()
                    || endpoint.getQuery() != null || endpoint.getFragment() != null || new DN(profile.baseDn()).isNullDN()
                    || new DN(profile.bindDn()).isNullDN()) {
                throw new DirectoryReadFailure("CONFIGURATION");
            }
            var options = new LDAPConnectionOptions();
            options.setSSLSocketVerifier(new HostNameSSLSocketVerifier(true));
            options.setFollowReferrals(false);
            options.setConnectTimeoutMillis(3000);
            options.setResponseTimeoutMillis(5000);
            options.setMaxMessageSize(1024 * 1024);
            try (var connection = new LDAPConnection(SSLSocketFactory.getDefault(), options)) {
                connection.connect(endpoint.getHost(), endpoint.getPort() < 0 ? 636 : endpoint.getPort());
                connection.bind(profile.bindDn(), profile.secret());
                return snapshot(connection, profile);
            }
        } catch (IllegalArgumentException invalid) {
            throw new DirectoryReadFailure("CONFIGURATION");
        } catch (LDAPException failure) {
            ResultCode code = failure.getResultCode();
            for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof javax.net.ssl.SSLHandshakeException || cause instanceof java.security.cert.CertificateException) {
                    throw new DirectoryReadFailure("CONFIGURATION");
                }
            }
            if (code.equals(ResultCode.INVALID_CREDENTIALS) || code.equals(ResultCode.INVALID_DN_SYNTAX)) {
                throw new DirectoryReadFailure("CONFIGURATION");
            }
            if (code.equals(ResultCode.INSUFFICIENT_ACCESS_RIGHTS) || code.equals(ResultCode.NO_SUCH_OBJECT)) {
                throw new DirectoryReadFailure("SCOPE");
            }
            if (code.equals(ResultCode.BUSY) || code.equals(ResultCode.UNAVAILABLE) || code.equals(ResultCode.TIMEOUT)
                    || code.equals(ResultCode.SERVER_DOWN) || code.equals(ResultCode.CONNECT_ERROR)) {
                throw new DirectoryReadFailure("UPSTREAM_UNAVAILABLE");
            }
            throw new DirectoryReadFailure("INCOMPLETE");
        }
    }

    DirectorySnapshot snapshot(LDAPConnection connection, Profile profile) throws LDAPException {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        boolean ad = profile.protocol() == DirectoryConnectionProtocol.AD;
        DN base = new DN(profile.baseDn());
        DN bind = new DN(profile.bindDn());
        String identifier = ad ? "objectGUID" : "entryUUID";
        Filter selected = Filter.createORFilter(profile.groups().stream().map(id -> ad
                ? Filter.createEqualityFilter(identifier, guidBytes(id))
                : Filter.createEqualityFilter(identifier, id)).toList());
        Filter groups = Filter.createANDFilter(Filter.createEqualityFilter("objectClass", ad ? "group" : "groupOfNames"), selected);
        var builder = new DirectorySnapshot.Builder();
        var people = new HashMap<DN, String>();
        var subjects = new HashSet<String>();
        Map<DN, String> names = new HashMap<>();
        for (var group : pages(connection, base, groups, deadline, identifier, "cn", "member")) {
            String groupId = stableId(group, ad);
            if (!profile.groups().contains(groupId)) {
                throw new DirectoryReadFailure("SCOPE");
            }
            builder.group(groupId, one(group, "cn"));
            Set<DN> members = members(connection, group, ad, deadline);
            if (ad) {
                // AD omits 'member' for empty groups. Independently enumerate direct reverse links.
                var reverse = new HashSet<DN>();
                for (var direct : pages(connection, base, Filter.createEqualityFilter("memberOf", group.getDN()),
                        deadline, "1.1")) {
                    if (!reverse.add(direct.getParsedDN())) {
                        throw incomplete();
                    }
                }
                if (!members.equals(reverse)) {
                    throw incomplete();
                }
            }
            for (DN dn : members) {
                if (!dn.isDescendantOf(base, false) || dn.equals(bind)) {
                    throw new DirectoryReadFailure("SCOPE");
                }
                if (!people.containsKey(dn)) {
                    var user = entry(connection, dn, deadline, identifier, "objectClass", "cn", "displayName");
                    boolean person = ad ? user.hasObjectClass("user") : user.hasObjectClass("person")
                            || user.hasObjectClass("organizationalPerson") || user.hasObjectClass("inetOrgPerson");
                    if (!person || user.hasObjectClass("computer")
                            || user.hasObjectClass("group") || user.hasObjectClass("groupOfNames")) {
                        throw new DirectoryReadFailure("UNSUPPORTED_GROUP");
                    }
                    String subject = stableId(user, ad);
                    if (!subjects.add(subject)) {
                        throw incomplete();
                    }
                    people.put(dn, subject);
                    names.put(dn, one(user, user.hasAttribute("displayName") ? "displayName" : "cn"));
                }
                builder.member(groupId, people.get(dn), names.get(dn));
            }
            var check = entry(connection, group.getParsedDN(), deadline, identifier, "cn", "member");
            if (!stableId(check, ad).equals(groupId) || !one(check, "cn").equals(one(group, "cn"))
                    || !members.equals(members(connection, check, ad, deadline))) {
                throw incomplete();
            }
        }
        return builder.complete(profile.groups(), DirectorySnapshot.fingerprint(profile.protocol().name(), profile.url(),
                base.toNormalizedString(), bind.toNormalizedString(), profile.scope()));
    }

    private List<SearchResultEntry> pages(LDAPConnection connection, DN base, Filter filter, long deadline,
                                          String... attributes) throws LDAPException {
        var entries = new ArrayList<SearchResultEntry>();
        var cursors = new HashSet<String>();
        ASN1OctetString cookie = null;
        for (int page = 0; page < 100; page++) {
            checkTime(deadline);
            var request = new SearchRequest(base.toString(), SearchScope.SUB, DereferencePolicy.NEVER,
                    0, 5, false, filter, attributes);
            request.setControls(new SimplePagedResultsControl(100, cookie, true));
            var result = connection.search(request);
            var control = SimplePagedResultsControl.get(result);
            if (control == null || result.getReferenceCount() != 0 || entries.size() + result.getEntryCount() > 1000) {
                throw incomplete();
            }
            for (var entry : result.getSearchEntries()) {
                if (!entry.getParsedDN().isDescendantOf(base, false)) {
                    throw new DirectoryReadFailure("SCOPE");
                }
                entries.add(entry);
            }
            if (!control.moreResultsToReturn()) {
                return entries;
            }
            cookie = control.getCookie();
            if (result.getEntryCount() == 0 || !cursors.add(HexFormat.of().formatHex(cookie.getValue()))) {
                throw incomplete();
            }
        }
        throw incomplete();
    }

    private Set<DN> members(LDAPConnection connection, SearchResultEntry group, boolean ad, long deadline)
            throws LDAPException {
        var members = new HashSet<DN>();
        for (int page = 0; page < 100; page++) {
            var values = group.getAttributes().stream().filter(a -> a.getBaseName().equalsIgnoreCase("member")).toList();
            if (values.isEmpty() && ad && page == 0) {
                return members;
            }
            if (values.size() != 1) {
                throw incomplete();
            }
            Attribute attr = values.getFirst();
            String name = attr.getName().toLowerCase(Locale.ROOT);
            boolean last = true;
            if (!name.equals("member") || page != 0) {
                var range = RANGE.matcher(name);
                if (!ad || !range.matches() || Integer.parseInt(range.group(1)) != members.size()) {
                    throw incomplete();
                }
                last = range.group(2).equals("*");
                if (!last && Integer.parseInt(range.group(2)) + 1 != members.size() + attr.size()) {
                    throw incomplete();
                }
            }
            if (attr.size() == 0 || members.size() + attr.size() > 1000) {
                throw incomplete();
            }
            for (String value : attr.getValues()) {
                if (!members.add(new DN(value))) {
                    throw incomplete();
                }
            }
            if (last) {
                return members;
            }
            group = entry(connection, group.getParsedDN(), deadline, "member;range=" + members.size() + "-*");
        }
        throw incomplete();
    }

    private SearchResultEntry entry(LDAPConnection connection, DN dn, long deadline, String... fields) throws LDAPException {
        checkTime(deadline);
        var result = connection.search(new SearchRequest(dn.toString(), SearchScope.BASE,
                DereferencePolicy.NEVER, 1, 5, false, PRESENT, fields));
        if (result.getReferenceCount() != 0 || result.getEntryCount() != 1
                || !result.getSearchEntries().getFirst().getParsedDN().equals(dn)) {
            throw incomplete();
        }
        return result.getSearchEntries().getFirst();
    }

    private static void checkTime(long deadline) {
        if (System.nanoTime() - deadline >= 0) {
            throw new DirectoryReadFailure("UPSTREAM_UNAVAILABLE");
        }
    }

    private static String one(SearchResultEntry entry, String field) {
        String[] values = entry.getAttributeValues(field);
        if (values == null || values.length != 1 || values[0].isBlank()) {
            throw incomplete();
        }
        return values[0];
    }

    static String stableId(SearchResultEntry entry, boolean ad) {
        if (ad) {
            byte[][] values = entry.getAttributeValueByteArrays("objectGUID");
            if (values == null || values.length != 1 || values[0].length != 16) {
                throw incomplete();
            }
            ByteBuffer buf = ByteBuffer.wrap(values[0]).order(ByteOrder.LITTLE_ENDIAN);
            long high = (Integer.toUnsignedLong(buf.getInt()) << 32)
                    | (Short.toUnsignedLong(buf.getShort()) << 16) | Short.toUnsignedLong(buf.getShort());
            return new UUID(high, buf.order(ByteOrder.BIG_ENDIAN).getLong()).toString();
        }
        String id = one(entry, "entryUUID").toLowerCase(Locale.ROOT);
        if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw incomplete();
        }
        return id;
    }

    private static byte[] guidBytes(String id) {
        UUID uuid = UUID.fromString(id);
        long high = uuid.getMostSignificantBits();
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt((int) (high >>> 32))
                .putShort((short) (high >>> 16)).putShort((short) high)
                .order(ByteOrder.BIG_ENDIAN).putLong(uuid.getLeastSignificantBits()).array();
    }

    private static DirectoryReadFailure incomplete() { return new DirectoryReadFailure("INCOMPLETE"); }
}
