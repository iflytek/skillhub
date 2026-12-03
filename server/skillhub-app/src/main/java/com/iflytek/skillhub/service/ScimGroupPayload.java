package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.exception.ScimProtocolException;
import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/** Decodes the supported SCIM Group fields and operations before any persistent mutation. */
final class ScimGroupPayload {

    private static final String STRING_LITERAL = "(\"(?:[^\"\\\\]|\\\\.)*\")";
    private static final Pattern FILTER = Pattern.compile(
            "(externalId|displayName)\\s+eq\\s+" + STRING_LITERAL, Pattern.CASE_INSENSITIVE);
    private static final Pattern MEMBER_PATH = Pattern.compile(
            "members\\[\\s*value\\s+eq\\s+" + STRING_LITERAL + "\\s*\\]", Pattern.CASE_INSENSITIVE);

    private final DirectoryProvisioningProperties properties;
    private final ObjectMapper mapper;

    ScimGroupPayload(DirectoryProvisioningProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
    }

    GroupData read(JsonNode body) {
        requireObject(body);
        return new GroupData(
                optionalText(field(body, "externalId"), "externalId", fieldLimit()),
                requiredText(field(body, "displayName"), "displayName", fieldLimit()),
                readMembers(field(body, "members")));
    }

    GroupData patch(GroupData original, JsonNode body, Set<String> referencedMembers) {
        requireObject(body);
        JsonNode operations = field(body, "Operations");
        if (!operations.isArray() || operations.isEmpty() || operations.size() > properties.getMaxPatchOperations()) {
            throw badRequest("invalidValue", "Invalid number of SCIM PATCH operations");
        }
        GroupData state = new GroupData(original.externalId(), original.displayName(), new HashSet<>(original.members()));
        for (JsonNode operation : operations) {
            state = apply(state, operation, referencedMembers);
            checkMemberCount(state.members().size());
        }
        return state;
    }

    private GroupData apply(GroupData state, JsonNode operation, Set<String> referencedMembers) {
        requireObject(operation);
        String op = requiredText(field(operation, "op"), "op", 16).toLowerCase(Locale.ROOT);
        if (!Set.of("add", "replace", "remove").contains(op)) {
            throw badRequest("invalidSyntax", "Unsupported SCIM PATCH operation");
        }
        String path = optionalText(field(operation, "path"), "path", properties.getMaxFilterLength() + 16);
        JsonNode value = field(operation, "value");
        if (path == null) {
            if (op.equals("remove")) {
                throw badRequest("noTarget", "SCIM remove requires a path");
            }
            requireObject(value);
            var entries = value.fields();
            if (!entries.hasNext()) {
                throw badRequest("invalidValue", "SCIM PATCH value is empty");
            }
            while (entries.hasNext()) {
                var entry = entries.next();
                state = applyField(state, op, entry.getKey(), entry.getValue(), referencedMembers);
            }
            return state;
        }
        var member = MEMBER_PATH.matcher(path);
        if (op.equals("remove") && member.matches()) {
            state.members().remove(literal(member.group(1), "invalidPath"));
            return state;
        }
        return applyField(state, op, path, value, referencedMembers);
    }

    private GroupData applyField(
            GroupData state, String op, String path, JsonNode value, Set<String> referencedMembers
    ) {
        return switch (path.toLowerCase(Locale.ROOT)) {
            case "displayname" -> {
                if (op.equals("remove")) {
                    throw badRequest("mutability", "SCIM displayName is required");
                }
                yield new GroupData(state.externalId(), requiredText(value, "displayName", fieldLimit()), state.members());
            }
            case "members" -> {
                applyMembers(state.members(), op, value, referencedMembers);
                yield state;
            }
            case "externalid" -> {
                if (op.equals("remove")
                        || !Objects.equals(state.externalId(), optionalText(value, "externalId", fieldLimit()))) {
                    throw badRequest("mutability", "SCIM group externalId cannot be changed");
                }
                yield state;
            }
            default -> throw badRequest("invalidPath", "Unsupported SCIM Group PATCH path");
        };
    }

    private void applyMembers(Set<String> members, String op, JsonNode value, Set<String> referencedMembers) {
        if (op.equals("remove")) {
            if (value.isMissingNode()) {
                members.clear();
            } else if (value.isArray()) {
                // Entra can send a member array with an unfiltered path.
                members.removeAll(readMembers(value));
            } else {
                throw badRequest("invalidValue", "SCIM remove members value must be an array when provided");
            }
            return;
        }
        if (value.isMissingNode()) {
            throw badRequest("invalidValue", "SCIM members value is required");
        }
        Set<String> incoming = readMembers(value);
        referencedMembers.addAll(incoming);
        if (op.equals("replace")) {
            members.clear();
        }
        members.addAll(incoming);
    }

    private Set<String> readMembers(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return Set.of();
        }
        if (!value.isArray()) {
            throw badRequest("invalidValue", "SCIM members must be an array");
        }
        checkMemberCount(value.size());
        Set<String> members = new HashSet<>();
        for (JsonNode member : value) {
            requireObject(member);
            String id = requiredText(field(member, "value"), "member value", 64);
            String type = optionalText(field(member, "type"), "member type", 16);
            String ref = optionalText(field(member, "$ref"), "member reference", 2048);
            if ((type != null && !type.equalsIgnoreCase("User")) || !isUserReference(ref, id)) {
                throw badRequest("invalidValue", "SCIM group members must reference Users");
            }
            members.add(id);
        }
        return members;
    }

    private boolean isUserReference(String ref, String id) {
        if (ref == null) {
            return true;
        }
        try {
            String path = URI.create(ref).getPath();
            if (path == null) {
                return false;
            }
            String suffix = "Users/" + id;
            return path.equals(suffix) || path.endsWith("/" + suffix);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private int fieldLimit() {
        return Math.min(256, properties.getMaxFieldLength());
    }

    private void checkMemberCount(int count) {
        if (count > properties.getMaxGroupMembers()) {
            throw badRequest("invalidValue", "SCIM group member count exceeds the configured limit");
        }
    }

    GroupFilter filter(String raw) {
        if (raw == null || raw.isBlank()) {
            return new GroupFilter(null, null);
        }
        if (raw.length() > properties.getMaxFilterLength()) {
            throw badRequest("invalidFilter", "SCIM filter is too long");
        }
        var matcher = FILTER.matcher(raw.trim());
        if (!matcher.matches()) {
            throw badRequest("invalidFilter", "Only externalId and displayName equality filters are supported");
        }
        String value = literal(matcher.group(2), "invalidFilter");
        return matcher.group(1).equalsIgnoreCase("externalId")
                ? new GroupFilter(value, null) : new GroupFilter(null, value);
    }

    private String literal(String literal, String errorType) {
        try {
            String value = mapper.readValue(literal, String.class);
            if (value.indexOf(0) >= 0) {
                throw badRequest(errorType, "Invalid SCIM string literal");
            }
            return value;
        } catch (JsonProcessingException ex) {
            throw badRequest(errorType, "Invalid SCIM string literal");
        }
    }

    private String requiredText(JsonNode value, String name, int limit) {
        String text = optionalText(value, name, limit);
        if (text == null) {
            throw badRequest("invalidValue", "SCIM " + name + " is required");
        }
        return text;
    }

    private String optionalText(JsonNode value, String name, int limit) {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.textValue().indexOf(0) >= 0
                || value.textValue().length() > limit) {
            throw badRequest("invalidValue", "Invalid SCIM " + name);
        }
        String text = value.textValue().trim();
        return text.isEmpty() ? null : text;
    }

    private static JsonNode field(JsonNode node, String name) {
        var fields = node.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return MissingNode.getInstance();
    }

    private static void requireObject(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw badRequest("invalidSyntax", "A SCIM JSON object is required");
        }
    }

    static ScimProtocolException badRequest(String type, String detail) {
        return new ScimProtocolException(HttpStatus.BAD_REQUEST, type, detail);
    }

    record GroupData(String externalId, String displayName, Set<String> members) {}

    record GroupFilter(String externalId, String displayName) {}
}
