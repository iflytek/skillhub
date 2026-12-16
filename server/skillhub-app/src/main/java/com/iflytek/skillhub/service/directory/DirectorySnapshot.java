package com.iflytek.skillhub.service.directory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** A complete candidate with source-local stable identities and only direct edges. */
record DirectorySnapshot(String scopeFingerprint, Map<String, String> people, Map<String, Group> groups) {
    record Group(String name, Set<String> members) {
        Group { members = Set.copyOf(members); }
    }

    DirectorySnapshot {
        people = Map.copyOf(people);
        groups = Map.copyOf(groups);
        Set<String> ids = people.keySet();
        if (scopeFingerprint == null || scopeFingerprint.isBlank() || groups.isEmpty()
                || groups.values().stream().anyMatch(group -> !ids.containsAll(group.members()))) {
            throw new DirectoryReadFailure("INCOMPLETE");
        }
    }

    static String fingerprint(String... parts) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\0", parts).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static DirectorySnapshot feishu(String id, FeishuDirectoryClient.Snapshot single) {
        Builder builder = new Builder();
        builder.group(id, single.groupName());
        single.members().forEach(person -> builder.member(id, person.id(), person.displayName()));
        return builder.complete(List.of(id), single.scopeFingerprint());
    }

    static final class Builder {
        private final Map<String, String> people = new TreeMap<>();
        private final Map<String, String> names = new TreeMap<>();
        private final Map<String, Set<String>> edges = new TreeMap<>();

        void group(String id, String name) {
            if (!valid(id, 256) || !valid(name, 256) || names.putIfAbsent(id, name.strip()) != null) {
                throw new DirectoryReadFailure("INCOMPLETE");
            }
            edges.put(id, new TreeSet<>());
        }

        void member(String groupId, String id, String name) {
            if (!valid(id, 128) || !valid(name, 128) || !edges.containsKey(groupId)
                    || !edges.get(groupId).add(id)) {
                throw new DirectoryReadFailure("INCOMPLETE");
            }
            String previous = people.putIfAbsent(id, name.strip());
            if ((previous != null && !previous.equals(name.strip())) || people.size() > 1000) {
                throw new DirectoryReadFailure("INCOMPLETE");
            }
        }

        private boolean valid(String text, int limit) {
            return text != null && !text.isBlank() && text.length() <= limit
                    && text.chars().noneMatch(Character::isISOControl);
        }

        DirectorySnapshot complete(List<String> required, String fingerprint) {
            if (!names.keySet().equals(Set.copyOf(required))) {
                throw new DirectoryReadFailure("SCOPE");
            }
            Map<String, Group> groups = new TreeMap<>();
            names.forEach((id, name) -> groups.put(id, new Group(name, edges.get(id))));
            return new DirectorySnapshot(fingerprint, people, groups);
        }
    }
}
