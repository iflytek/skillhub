package com.iflytek.skillhub.service.directory;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriBuilder;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Pulls one authorized ordinary user group from the Feishu contacts API. */
@Component
public class FeishuDirectoryClient {

    private static final String FEISHU_ORIGIN = "https://open.feishu.cn";
    private static final String TOKEN_PATH = "/open-apis/auth/v3/tenant_access_token/internal";
    private static final String CONTACTS_PATH = "/open-apis/contact/v3";
    private static final int PAGE_SIZE = 50;
    private static final int MAX_PAGES = 100;
    private static final int MAX_MEMBERS = 100;
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int MAX_PAGE_TOKEN_LENGTH = 4096;
    private static final int ORDINARY_GROUP = 1;
    private static final Duration SNAPSHOT_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private final WebClient client;
    private final ObjectReader json;

    @Autowired
    public FeishuDirectoryClient(ObjectMapper mapper) {
        this(mapper, FEISHU_ORIGIN);
    }

    FeishuDirectoryClient(ObjectMapper mapper, String origin) {
        HttpClient transport = HttpClient.create()
                .followRedirect(false)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 3000)
                .responseTimeout(REQUEST_TIMEOUT);
        client = WebClient.builder()
                .baseUrl(origin)
                .clientConnector(new ReactorClientHttpConnector(transport))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(MAX_RESPONSE_BYTES))
                .build();
        json = mapper.reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    }

    public Snapshot read(String appId, String appSecret, String groupId) {
        if (appId == null || !ID.matcher(appId).matches() || appSecret == null || appSecret.isBlank()
                || appSecret.length() > 1024 || groupId == null || !ID.matcher(groupId).matches()) {
            throw new Failure("CONFIGURATION");
        }
        long deadline = System.nanoTime() + SNAPSHOT_TIMEOUT.toNanos();
        String token = token(appId, appSecret, deadline);
        Scope before = scope(token, deadline);
        if (!before.groupIds().contains(groupId)) {
            throw new Failure("SCOPE");
        }
        Group group = group(token, groupId, deadline);
        List<String> ids = memberIds(token, groupId, deadline);
        if (ids.size() != group.userCount()) {
            throw new Failure("INCOMPLETE");
        }
        List<Member> members = profiles(token, ids, deadline);
        Group after = group(token, groupId, deadline);
        if (!group.equals(after)) {
            throw new Failure("INCOMPLETE");
        }
        if (!before.equals(scope(token, deadline))) {
            throw new Failure("SCOPE_CHANGED");
        }
        return new Snapshot(group.name(), before.fingerprint(), members);
    }

    private String token(String appId, String appSecret, long deadline) {
        JsonNode response = exchange(client.post()
                .uri(TOKEN_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("app_id", appId, "app_secret", appSecret)), deadline);
        String token = requiredText(response, "tenant_access_token", 8192);
        if (!token.chars().allMatch(character -> character > 32 && character < 127)) {
            throw new Failure("INCOMPLETE");
        }
        return token;
    }

    private Scope scope(String token, long deadline) {
        Set<String> groups = new TreeSet<>();
        Set<String> departments = new TreeSet<>();
        Set<String> users = new TreeSet<>();
        pages(token, CONTACTS_PATH + "/scopes", uri -> uri
                .queryParam("user_id_type", "open_id")
                .queryParam("department_id_type", "open_department_id"), data -> {
                    addScopeIds(data, "group_ids", groups);
                    addScopeIds(data, "department_ids", departments);
                    addScopeIds(data, "user_ids", users);
                }, deadline);
        return new Scope(groups, departments, users);
    }

    private void addScopeIds(JsonNode data, String field, Set<String> ids) {
        JsonNode values = data.path(field);
        if (values.isMissingNode() || values.isNull()) {
            return;
        }
        requireArray(values);
        for (JsonNode value : values) {
            ids.add(identifier(value));
        }
    }

    private Group group(String token, String groupId, long deadline) {
        JsonNode group = get(token, CONTACTS_PATH + "/group/" + groupId, uri -> {}, deadline).path("group");
        if (!groupId.equals(identifier(group.path("id")))) {
            throw new Failure("INCOMPLETE");
        }
        int departments = requiredInt(group, "member_department_count");
        JsonNode type = group.get("type");
        JsonNode dynamicRule = group.get("dynamic_group_rule");
        boolean ordinary = type == null || type.isNull()
                ? dynamicRule == null || dynamicRule.isNull()
                : requiredInt(group, "type") == ORDINARY_GROUP;
        if (!ordinary || departments != 0) {
            throw new Failure("UNSUPPORTED_GROUP");
        }
        int users = requiredInt(group, "member_user_count");
        if (users < 0 || users > MAX_MEMBERS) {
            throw new Failure("INCOMPLETE");
        }
        return new Group(requiredText(group, "name", 256), users);
    }

    private List<String> memberIds(String token, String groupId, long deadline) {
        Set<String> ids = new TreeSet<>();
        pages(token, CONTACTS_PATH + "/group/" + groupId + "/member/simplelist", uri -> uri
                .queryParam("member_type", "user")
                .queryParam("member_id_type", "open_id"), data -> {
                    JsonNode items = requireArray(data.path("memberlist"));
                    for (JsonNode item : items) {
                        String id = identifier(item.path("member_id"));
                        if (!"user".equals(item.path("member_type").asText())
                                || !ids.add(id) || ids.size() > MAX_MEMBERS) {
                            throw new Failure("INCOMPLETE");
                        }
                    }
                }, deadline);
        return List.copyOf(ids);
    }

    private List<Member> profiles(String token, List<String> ids, long deadline) {
        Map<String, Member> members = new TreeMap<>();
        for (int offset = 0; offset < ids.size(); offset += PAGE_SIZE) {
            List<String> batch = ids.subList(offset, Math.min(offset + PAGE_SIZE, ids.size()));
            JsonNode users = get(token, CONTACTS_PATH + "/users/batch", uri -> uri
                    .queryParam("user_id_type", "open_id")
                    .queryParam("user_ids", batch), deadline).path("items");
            Set<String> outstanding = new TreeSet<>(batch);
            for (JsonNode user : requireArray(users)) {
                String id = identifier(user.path("open_id"));
                if (!outstanding.remove(id)) {
                    throw new Failure("INCOMPLETE");
                }
                members.put(id, new Member(id, requiredText(user, "name", 128)));
            }
            if (!outstanding.isEmpty()) {
                throw new Failure("SCOPE");
            }
        }
        return List.copyOf(members.values());
    }

    private void pages(String token, String path, Consumer<UriBuilder> query,
                       Consumer<JsonNode> collect, long deadline) {
        Set<String> cursors = new TreeSet<>();
        String cursor = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            String current = cursor;
            JsonNode data = get(token, path, query, (uri, values) -> {
                uri.queryParam("page_size", PAGE_SIZE);
                if (current != null) {
                    uri.queryParam("page_token", "{cursor}");
                    values.put("cursor", current);
                }
            }, deadline);
            collect.accept(data);
            JsonNode hasMore = data.path("has_more");
            if (!hasMore.isBoolean()) {
                throw new Failure("INCOMPLETE");
            }
            if (!hasMore.booleanValue()) {
                return;
            }
            cursor = requiredText(data, "page_token", MAX_PAGE_TOKEN_LENGTH);
            if (!cursors.add(cursor)) {
                throw new Failure("INCOMPLETE");
            }
        }
        throw new Failure("INCOMPLETE");
    }

    private JsonNode get(String token, String path, Consumer<UriBuilder> query, long deadline) {
        return get(token, path, query, (uri, values) -> {}, deadline);
    }

    private JsonNode get(String token, String path, Consumer<UriBuilder> query,
                         BiConsumer<UriBuilder, Map<String, String>> expandedQuery, long deadline) {
        JsonNode data = exchange(client.get().uri(uri -> {
                    Map<String, String> values = new TreeMap<>();
                    uri.path(path);
                    query.accept(uri);
                    expandedQuery.accept(uri, values);
                    return uri.build(values);
                }).headers(headers -> headers.setBearerAuth(token)), deadline)
                .path("data");
        if (!data.isObject()) {
            throw new Failure("INCOMPLETE");
        }
        return data;
    }

    private JsonNode exchange(WebClient.RequestHeadersSpec<?> request, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new Failure("UPSTREAM_UNAVAILABLE");
        }
        byte[] body;
        try {
            body = request.accept(MediaType.APPLICATION_JSON).exchangeToMono(response -> {
                if (response.statusCode().is2xxSuccessful()) {
                    return response.bodyToMono(byte[].class);
                }
                int status = response.statusCode().value();
                if (status == 429 || status >= 500) {
                    return Mono.error(DirectoryReadFailure.temporary(status,
                            response.headers().asHttpHeaders().getFirst("Retry-After")));
                }
                return Mono.error(new Failure(status == 401 || status == 403 ? "SCOPE" : "UPSTREAM_HTTP"));
            }).block(Duration.ofNanos(Math.min(remaining, REQUEST_TIMEOUT.toNanos())));
        } catch (Failure failure) {
            throw failure;
        } catch (DirectoryReadFailure failure) {
            throw failure;
        } catch (DataBufferLimitException failure) {
            throw new Failure("INCOMPLETE");
        } catch (RuntimeException failure) {
            throw new Failure("UPSTREAM_UNAVAILABLE");
        }
        if (body == null || body.length == 0) {
            throw new Failure("INCOMPLETE");
        }
        try {
            JsonNode response = json.readTree(body);
            int code = requiredInt(response, "code");
            if (code != 0) {
                if (code == 99991400 || code == 99991401) {
                    throw new DirectoryReadFailure("RATE_LIMITED");
                }
                throw new Failure(code == 42009 ? "SCOPE" : "UPSTREAM_BUSINESS");
            }
            return response;
        } catch (IOException failure) {
            throw new Failure("INCOMPLETE");
        }
    }

    private static int requiredInt(JsonNode data, String field) {
        JsonNode value = data.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new Failure("INCOMPLETE");
        }
        return value.intValue();
    }

    private static String requiredText(JsonNode data, String field, int limit) {
        JsonNode value = data.path(field);
        if (!value.isTextual()) {
            throw new Failure("INCOMPLETE");
        }
        String text = value.textValue();
        if (text.length() > limit || text.isBlank() || text.chars().anyMatch(Character::isISOControl)) {
            throw new Failure("INCOMPLETE");
        }
        return text;
    }

    private static String identifier(JsonNode value) {
        if (!value.isTextual() || !ID.matcher(value.textValue()).matches()) {
            throw new Failure("INCOMPLETE");
        }
        return value.textValue();
    }

    private static JsonNode requireArray(JsonNode value) {
        if (!value.isArray()) {
            throw new Failure("INCOMPLETE");
        }
        return value;
    }

    public record Snapshot(String groupName, String scopeFingerprint, List<Member> members) {
        public Snapshot {
            members = List.copyOf(members);
        }
    }

    public record Member(String id, String displayName) {}

    private record Group(String name, int userCount) {}

    private record Scope(Set<String> groupIds, Set<String> departmentIds, Set<String> userIds) {
        private String fingerprint() {
            // ID validation excludes every delimiter used by the canonical representation.
            String data = String.join(",", groupIds) + "|" + String.join(",", departmentIds)
                    + "|" + String.join(",", userIds);
            try {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.US_ASCII));
                return java.util.HexFormat.of().formatHex(hash);
            } catch (NoSuchAlgorithmException error) {
                throw new IllegalStateException("SHA-256 unavailable", error);
            }
        }
    }

    public static final class Failure extends DirectoryReadFailure {
        Failure(String code) {
            super(code);
        }
    }
}
