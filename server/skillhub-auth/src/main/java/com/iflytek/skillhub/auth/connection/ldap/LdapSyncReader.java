package com.iflytek.skillhub.auth.connection.ldap;

import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient.stableId;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_INVALID_USER;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_NOT_FOUND;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CREDENTIALS;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.UNAVAILABLE;

import com.unboundid.asn1.ASN1OctetString;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.DereferencePolicy;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchRequest;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchResultListener;
import com.unboundid.ldap.sdk.SearchResultReference;
import com.unboundid.ldap.sdk.SearchScope;
import com.unboundid.ldap.sdk.controls.SimplePagedResultsControl;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** A scan uses a single authenticated TLS session. Neither pages nor partial results escape a failed read. */
@Component
public class LdapSyncReader {
    private static final Pattern RANGE = Pattern.compile("member;range=([0-9]+)-([0-9]+|\\*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPTIONAL_UID = Pattern.compile("#'[01]*'B$", Pattern.CASE_INSENSITIVE);
    private final LdapDirectoryClient client;

    public LdapSyncReader(LdapDirectoryClient client) {
        this.client = client;
    }

    public record Snapshot(List<Person> people, List<Group> groups, int skippedNested, int excluded) {
        public Snapshot {
            people = List.copyOf(people);
            groups = List.copyOf(groups);
        }

        @Override
        public String toString() {
            return "Snapshot[people=" + people.size() + ", groups=" + groups.size() + "]";
        }
    }

    public record Person(String id, String login, String displayName, String email, String department,
                         String employeeNumber, boolean disabled) {
        @Override
        public String toString() {
            return "Person[redacted]";
        }
    }

    public record Group(String id, String name, List<String> members) {
        public Group {
            members = List.copyOf(members);
        }

        @Override
        public String toString() {
            return "Group[redacted]";
        }
    }

    public static final class ReadFailure extends RuntimeException {
        private final boolean groups;

        private ReadFailure(String code) {
            this(code, "GROUPS".equals(code));
        }

        private ReadFailure(String code, boolean groups) {
            super(code);
            this.groups = groups;
        }

        public boolean groups() {
            return groups;
        }

        public String code() {
            return getMessage();
        }
    }

    public Snapshot read(LdapSyncProfile profile, String password) {
        return client.withDirectoryConnection(profile.connection(), password,
                service -> new Scan(profile, service).read());
    }

    public LdapDirectoryIdentity lookup(LdapSyncProfile profile, String password, String loginName) {
        LdapDirectoryClient.requireLoginName(loginName);
        var config = profile.connection();
        return client.withDirectoryConnection(config, password, service -> {
            var login = Filter.createEqualityFilter(config.loginAttribute(), loginName);
            // authentik must prove a single literal cn match before checking the entry type.
            var filter = config.directoryType() == LdapDirectoryType.AUTHENTIK ? login
                    : Filter.createANDFilter(LdapDirectoryClient.userFilter(config.directoryType(), profile.userClass()), login);
            var entry = LdapDirectoryClient.search(service, config.baseDn(), SearchScope.SUB, filter, attributes(profile));
            if (entry == null) {
                throw new LdapDirectoryException(INVALID_CREDENTIALS, LDAP_NOT_FOUND);
            }
            try {
                DN dn = parseDn(entry.getDN(), "IDENTITY");
                if (!dn.isDescendantOf(parseDn(config.baseDn(), "IDENTITY"), config.directoryType() != LdapDirectoryType.AUTHENTIK)
                        || dn.equals(parseDn(config.bindDn(), "IDENTITY"))) {
                    throw new LdapDirectoryException(INVALID_CREDENTIALS, LDAP_INVALID_USER);
                }
                String id = personId(profile, entry, loginName);
                return new LdapDirectoryIdentity(id, required(entry, config.loginAttribute(), 512, "IDENTITY"),
                        field(entry, profile.displayAttribute(), 512), field(entry, profile.emailAttribute(), 320));
            } catch (ReadFailure failure) {
                throw new LdapDirectoryException(INVALID_CREDENTIALS, LDAP_INVALID_USER);
            }
        });
    }

    private static String[] attributes(LdapSyncProfile profile) {
        return Stream.of("objectClass", profile.stableAttribute(), profile.connection().loginAttribute(),
                        profile.displayAttribute(), profile.emailAttribute(), profile.departmentAttribute(),
                        profile.employeeNumberAttribute(), profile.disabledAttribute(), memberUid(profile) ? "uid" : null)
                .filter(Objects::nonNull).distinct().toArray(String[]::new);
    }

    private static boolean memberUid(LdapSyncProfile profile) {
        return profile.groups() && "memberUid".equalsIgnoreCase(profile.memberAttribute());
    }

    private static String personId(LdapSyncProfile profile, SearchResultEntry entry, String login) {
        var config = profile.connection();
        if (!entry.hasObjectClass(profile.userClass()) || entry.hasObjectClass("alias") || entry.hasObjectClass("referral")
                || entry.hasObjectClass("computer") || (profile.groups() && entry.hasObjectClass(profile.groupClass()))) {
            throw new ReadFailure("IDENTITY");
        }
        if (config.directoryType() == LdapDirectoryType.CUSTOM) {
            LdapDirectoryClient.requireCustomUser(entry, profile.userClass());
        }
        return config.directoryType() == LdapDirectoryType.AUTHENTIK
                ? LdapDirectoryClient.authentikUid(entry, login) : stableId(entry, profile.stableAttribute());
    }

    private static Person person(LdapSyncProfile profile, SearchResultEntry entry) {
        String login = required(entry, profile.connection().loginAttribute(), 512, "IDENTITY");
        String id = personId(profile, entry, login);
        return new Person(id, login, field(entry, profile.displayAttribute(), 512), field(entry, profile.emailAttribute(), 320),
                field(entry, profile.departmentAttribute(), 512), field(entry, profile.employeeNumberAttribute(), 256),
                disabled(profile, entry));
    }

    private static boolean disabled(LdapSyncProfile profile, SearchResultEntry entry) {
        // D6: an absent signal is not an explicit disable and must never suspend or abort a member.
        if (!profile.supportsDisable() || !entry.hasAttribute(profile.disabledAttribute())) {
            return false;
        }
        String value = required(entry, profile.disabledAttribute(), 256, "IDENTITY");
        if (profile.connection().directoryType() != LdapDirectoryType.ACTIVE_DIRECTORY) {
            return profile.disabledValue().equals(value);
        }
        try {
            if (!value.chars().allMatch(c -> c >= '0' && c <= '9')) {
                throw new ReadFailure("IDENTITY");
            }
            return (Integer.parseUnsignedInt(value) & 0x0002) != 0;
        } catch (NumberFormatException invalid) {
            throw new ReadFailure("IDENTITY");
        }
    }

    private static String field(SearchResultEntry entry, String attribute, int maxLength) {
        // An optional profile attribute that exists but is blank means "no value", as in login lookup.
        // A malformed or ambiguous optional value is still a failed read.
        if (attribute == null || !entry.hasAttribute(attribute)) return null;
        var value = entry.getAttribute(attribute);
        if (value == null || value.size() != 1) throw new ReadFailure("IDENTITY");
        String text = LdapDirectoryClient.singleUtf8Value(entry, attribute, UNAVAILABLE, LDAP_INVALID_USER);
        if (text.isBlank()) return null;
        if (text.length() > maxLength || text.chars().anyMatch(Character::isISOControl)) throw new ReadFailure("IDENTITY");
        return text;
    }

    private static String required(SearchResultEntry entry, String attribute, int maxLength, String code) {
        var value = entry.getAttribute(attribute);
        if (value == null || value.size() != 1) {
            throw new ReadFailure(code);
        }
        String text = LdapDirectoryClient.singleUtf8Value(entry, attribute, UNAVAILABLE, LDAP_INVALID_USER);
        if (text.isBlank() || text.length() > maxLength || text.chars().anyMatch(Character::isISOControl)) {
            throw new ReadFailure(code);
        }
        return text;
    }

    private static DN parseDn(String value, String code) {
        try {
            DN dn = new DN(value);
            if (dn.isNullDN()) {
                throw new ReadFailure(code);
            }
            return dn;
        } catch (LDAPException invalid) {
            throw new ReadFailure(code);
        }
    }

    private static final class Scan {
        private final LdapSyncProfile profile;
        private final LDAPConnection service;
        private final DN userBase;
        private final DN groupBase;
        private final DN bindDn;
        private final Map<DN, String> peopleByDn = new HashMap<>();
        private final Map<String, String> peopleByUid = new HashMap<>();
        private final Set<DN> groupDns = new HashSet<>();
        private final Map<String, Person> people = new HashMap<>();
        private final Map<String, PendingGroup> groups = new HashMap<>();
        private int pages;
        private int edges;
        private int nested;
        private int excluded;

        private Scan(LdapSyncProfile profile, LDAPConnection service) {
            this.profile = profile;
            this.service = service;
            userBase = parseDn(profile.connection().baseDn(), "IDENTITY");
            groupBase = profile.groups() ? parseDn(profile.groupBaseDn(), "GROUPS") : null;
            bindDn = parseDn(profile.connection().bindDn(), "IDENTITY");
        }

        private Snapshot read() {
            var type = profile.connection().directoryType();
            try {
                paged(userBase, LdapDirectoryClient.userFilter(type, profile.userClass()), attributes(profile),
                        "PAGING", this::addUser);
            } catch (LdapDirectoryException invalid) {
                throw new ReadFailure("IDENTITY");
            }
            if (profile.groups()) {
                try {
                    paged(groupBase, Filter.createEqualityFilter("objectClass", profile.groupClass()),
                            new String[]{"objectClass", "cn", profile.groupIdAttribute(), profile.memberAttribute()},
                            "GROUPS", this::addGroup);
                } catch (LdapDirectoryException invalid) {
                    throw new ReadFailure("GROUPS");
                } catch (ReadFailure failure) {
                    throw failure.groups() ? failure : new ReadFailure(failure.code(), true);
                }
            }
            // Only classify a reference as nested after the complete group set is known.
            List<Group> resolved = groups.values().stream().map(this::resolve).sorted(Comparator.comparing(Group::id)).toList();
            return new Snapshot(people.values().stream().sorted(Comparator.comparing(Person::id)).toList(),
                    resolved, nested, excluded);
        }

        private void addUser(SearchResultEntry entry) {
            DN dn = parseDn(entry.getDN(), "IDENTITY");
            if (!dn.isDescendantOf(userBase, profile.connection().directoryType() != LdapDirectoryType.AUTHENTIK)
                    || peopleByDn.containsKey(dn)) {
                throw new ReadFailure("IDENTITY");
            }
            if (peopleByDn.size() >= profile.maxUsers()) {
                throw new ReadFailure("LIMIT");
            }
            if (dn.equals(bindDn)) {
                peopleByDn.put(dn, null);
                excluded++;
                return;
            }
            Person user = person(profile, entry);
            if (people.putIfAbsent(user.id(), user) != null) {
                throw new ReadFailure("IDENTITY");
            }
            peopleByDn.put(dn, user.id());
            if (memberUid(profile)) {
                String uid = required(entry, "uid", 512, "GROUPS");
                if (peopleByUid.putIfAbsent(uid, user.id()) != null) {
                    throw new ReadFailure("GROUPS");
                }
            }
        }

        private record PendingGroup(String id, String name, List<String> references) { }

        private void addGroup(SearchResultEntry entry) {
            if (groups.size() >= profile.maxGroups()) {
                throw new ReadFailure("LIMIT");
            }
            DN dn = parseDn(entry.getDN(), "GROUPS");
            if (!dn.isDescendantOf(groupBase, true) || peopleByDn.containsKey(dn) || !groupDns.add(dn)
                    || !entry.hasObjectClass(profile.groupClass()) || entry.hasObjectClass(profile.userClass())
                    || entry.hasObjectClass("alias") || entry.hasObjectClass("referral")) {
                throw new ReadFailure("GROUPS");
            }
            String id = stableId(entry, profile.groupIdAttribute());
            if (groups.containsKey(id)) {
                throw new ReadFailure("GROUPS");
            }
            String name = required(entry, "cn", 512, "GROUPS");
            groups.put(id, new PendingGroup(id, name, members(entry, dn, id)));
        }

        private Group resolve(PendingGroup group) {
            Set<String> ids = new HashSet<>();
            for (String reference : group.references()) {
                String id;
                if (memberUid(profile)) {
                    id = peopleByUid.get(reference);
                } else {
                    // RFC 4517 NameAndOptionalUID can identify an older occupant of the same DN.
                    if ("uniqueMember".equalsIgnoreCase(profile.memberAttribute()) && OPTIONAL_UID.matcher(reference).find()) {
                        throw new ReadFailure("GROUPS");
                    }
                    DN dn = parseDn(reference, "GROUPS");
                    if (groupDns.contains(dn)) {
                        nested++;
                        continue;
                    }
                    if (dn.equals(bindDn) || (!dn.isDescendantOf(userBase, true) && !dn.isDescendantOf(groupBase, true))) {
                        excluded++;
                        continue;
                    }
                    id = peopleByDn.get(dn);
                }
                if (id == null || !ids.add(id)) {
                    throw new ReadFailure("GROUPS");
                }
            }
            return new Group(group.id(), group.name(), ids.stream().sorted().toList());
        }

        private List<String> members(SearchResultEntry entry, DN dn, String id) {
            List<String> values = new ArrayList<>();
            while (true) {
                Attribute member = memberAttribute(entry, values.isEmpty());
                if (member == null) {
                    // Active Directory omits the member attribute on a group with no members. A
                    // later page that loses the attribute is still an incomplete read.
                    return List.of();
                }
                if (member.size() > profile.maxEdges() - edges) {
                    throw new ReadFailure("LIMIT");
                }
                boolean last = lastRange(member, values.size());
                edges += member.size();
                for (byte[] bytes : member.getValueByteArrays()) {
                    try {
                        String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                        if (value.isBlank() || value.length() > 4096 || value.chars().anyMatch(Character::isISOControl)) {
                            throw new ReadFailure("GROUPS");
                        }
                        values.add(value);
                    } catch (CharacterCodingException invalid) {
                        throw new ReadFailure("GROUPS");
                    }
                }
                if (last) {
                    return values;
                }
                nextPage();
                entry = LdapDirectoryClient.search(service, dn.toString(), SearchScope.BASE,
                        Filter.createEqualityFilter("objectClass", profile.groupClass()), profile.groupIdAttribute(),
                        "member;range=" + values.size() + "-*");
                if (entry == null || !dn.equals(parseDn(entry.getDN(), "GROUPS"))
                        || !id.equals(stableId(entry, profile.groupIdAttribute()))) {
                    throw new ReadFailure("GROUPS");
                }
            }
        }

        private Attribute memberAttribute(SearchResultEntry entry, boolean firstPage) {
            Attribute found = null;
            for (Attribute attribute : entry.getAttributes()) {
                if (!attribute.getBaseName().equalsIgnoreCase(profile.memberAttribute())) {
                    continue;
                }
                // AD can include an empty unqualified attribute alongside the actual ranged result.
                if (attribute.size() == 0 && attribute.getName().equalsIgnoreCase(profile.memberAttribute())
                        && profile.connection().directoryType() == LdapDirectoryType.ACTIVE_DIRECTORY) {
                    continue;
                }
                if (found != null) {
                    throw new ReadFailure("GROUPS");
                }
                found = attribute;
            }
            if (found == null) {
                if (firstPage && profile.connection().directoryType() == LdapDirectoryType.ACTIVE_DIRECTORY) {
                    return null;
                }
                throw new ReadFailure("GROUPS");
            }
            return found;
        }

        private boolean lastRange(Attribute member, int expected) {
            if (expected == 0 && member.getName().equalsIgnoreCase(profile.memberAttribute())) {
                return true;
            }
            var range = RANGE.matcher(member.getName());
            if (profile.connection().directoryType() != LdapDirectoryType.ACTIVE_DIRECTORY || !range.matches()
                    || !range.group(1).equals(Integer.toString(expected))) {
                throw new ReadFailure("GROUPS");
            }
            if (range.group(2).equals("*")) {
                return true;
            }
            if (member.size() == 0 || !range.group(2).equals(Integer.toString(expected + member.size() - 1))) {
                throw new ReadFailure("GROUPS");
            }
            return false;
        }

        private void nextPage() {
            if (pages >= profile.maxPages()) {
                throw new ReadFailure("LIMIT");
            }
            pages++;
        }

        private void paged(DN base, Filter filter, String[] attributes, String failureCode,
                           Consumer<SearchResultEntry> consume) {
            Set<ASN1OctetString> seen = new HashSet<>();
            ASN1OctetString cookie = new ASN1OctetString();
            while (true) {
                nextPage();
                Page page = new Page(profile.pageSize(), failureCode);
                var request = new SearchRequest(page, base.toString(), SearchScope.SUB, DereferencePolicy.NEVER,
                        0, 10, false, filter, attributes);
                request.addControl(new SimplePagedResultsControl(profile.pageSize(), cookie, true));
                try {
                    var result = service.search(request);
                    var control = SimplePagedResultsControl.get(result);
                    if (control == null || control.getSize() < 0 || result.getReferenceCount() != 0
                            || result.getReferralURLs().length != 0 || result.getEntryCount() != page.entries.size()) {
                        throw new ReadFailure(failureCode);
                    }
                    int pagingControls = 0;
                    for (var response : result.getResponseControls()) {
                        if (control.getOID().equals(response.getOID()) && ++pagingControls > 1) {
                            throw new ReadFailure(failureCode);
                        }
                    }
                    cookie = control.getCookie();
                    if (control.moreResultsToReturn() && (page.entries.isEmpty() || !seen.add(cookie))) {
                        throw new ReadFailure(failureCode);
                    }
                } catch (LDAPException failure) {
                    if (failure.getResultCode() == ResultCode.INSUFFICIENT_ACCESS_RIGHTS) {
                        throw new ReadFailure("ACCESS");
                    }
                    throw new ReadFailure(failureCode);
                }
                page.entries.forEach(consume);
                if (cookie.getValueLength() == 0) {
                    return;
                }
            }
        }
    }

    /** A server ignoring the critical control must not cause unbounded buffering. */
    private static final class Page implements SearchResultListener {
        private final List<SearchResultEntry> entries = new ArrayList<>();
        private final int limit;
        private final String code;

        private Page(int limit, String code) {
            this.limit = limit;
            this.code = code;
        }

        @Override
        public void searchEntryReturned(SearchResultEntry entry) {
            if (entries.size() >= limit) {
                throw new ReadFailure(code);
            }
            entries.add(entry);
        }

        @Override
        public void searchReferenceReturned(SearchResultReference reference) {
            throw new ReadFailure(code);
        }
    }
}
