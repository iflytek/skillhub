package com.iflytek.skillhub.service.directory;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.iflytek.skillhub.config.DirectoryPullProperties.Profile;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import io.netty.channel.ChannelOption;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

/** Enterprise directory credentials are used only with fixed contact service origins. */
@Component
class WorkplaceSnapshotReader {
    private final ObjectReader json;
    private final WebClient ding;
    private final WebClient wecom;

    @Autowired
    WorkplaceSnapshotReader(ObjectMapper mapper) {
        this(mapper, "https://oapi.dingtalk.com", "https://qyapi.weixin.qq.com");
    }

    WorkplaceSnapshotReader(ObjectMapper mapper, String dingOrigin, String wecomOrigin) {
        json = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        var transport = HttpClient.create().followRedirect(false).option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 3000)
                .responseTimeout(Duration.ofSeconds(5));
        var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(transport))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(4 * 1024 * 1024));
        ding = client.baseUrl(dingOrigin).build();
        wecom = client.baseUrl(wecomOrigin).build();
    }

    DirectorySnapshot read(Profile profile) {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        boolean isDing = profile.protocol() == DirectoryConnectionProtocol.DINGTALK;
        var request = isDing ? ding.get().uri("/gettoken?appkey={key}&appsecret={secret}", profile.appId(), profile.secret())
                : wecom.get().uri("/cgi-bin/gettoken?corpid={corp}&corpsecret={secret}", profile.appId(), profile.secret());
        String token = text(exchange(request, deadline).path("access_token"));
        String scope = authorization(profile, token, deadline);
        var result = new DirectorySnapshot.Builder();
        var parents = new HashMap<String, String>();
        var departments = new HashMap<String, Set<String>>();
        for (String id : profile.groups()) {
            long number = Long.parseLong(id);
            var details = isDing ? post("/topapi/v2/department/get", token, Map.of("dept_id", number), deadline)
                    : exchange(wecom.get().uri("/cgi-bin/department/get?access_token={token}&id={id}", token, id), deadline)
                            .path("department");
            if (number(details.path(isDing ? "dept_id" : "id")) != number) {
                throw incomplete();
            }
            var parent = details.path(isDing ? "parent_id" : "parentid");
            if (!id.equals("1") || !parent.isMissingNode()) {
                parents.put(id, Long.toString(number(parent)));
            }
            result.group(id, text(details.path("name")));
            Set<String> expected = new HashSet<>();
            if (isDing) {
                var ids = post("/topapi/user/listid", token, Map.of("dept_id", number), deadline);
                for (var user : array(ids.path("userid_list"))) {
                    if (!expected.add(text(user))) {
                        throw incomplete();
                    }
                }
                var cursors = new HashSet<Long>();
                long cursor = 0;
                while (true) {
                    if (!cursors.add(cursor) || cursors.size() > 100) {
                        throw incomplete();
                    }
                    var page = post("/topapi/v2/user/list", token,
                            Map.of("dept_id", number, "size", 100, "cursor", cursor, "contain_access_limit", true), deadline);
                    collect(page.path("list"), "dept_id_list", id, expected, result, departments);
                    if (!page.path("has_more").isBoolean()) {
                        throw incomplete();
                    }
                    if (!page.path("has_more").booleanValue()) {
                        break;
                    }
                    cursor = number(page.path("next_cursor"));
                }
            } else {
                var ids = exchange(wecom.get().uri("/cgi-bin/user/simplelist?access_token={token}&department_id={id}&fetch_child=0",
                        token, id), deadline);
                for (var user : array(ids.path("userlist"))) {
                    if (!expected.add(text(user.path("userid")))) {
                        throw incomplete();
                    }
                }
                var users = exchange(wecom.get().uri("/cgi-bin/user/list?access_token={token}&department_id={id}&fetch_child=0",
                        token, id), deadline);
                collect(users.path("userlist"), "department", id, expected, result, departments);
            }
            if (!expected.isEmpty()) {
                throw incomplete();
            }
        }
        for (String id : profile.groups()) {
            Set<String> seen = new HashSet<>();
            for (String current = id; current != null; current = parents.get(current)) {
                if (!seen.add(current)) {
                    throw incomplete();
                }
            }
        }
        if (!scope.equals(authorization(profile, token, deadline))) {
            throw new DirectoryReadFailure("SCOPE_CHANGED");
        }
        var snapshot = result.complete(profile.groups(), scope);
        departments.forEach((user, ids) -> ids.forEach(id -> {
            if (snapshot.groups().containsKey(id) && !snapshot.groups().get(id).members().contains(user)) {
                throw incomplete();
            }
        }));
        return snapshot;
    }

    private void collect(JsonNode users, String field, String id, Set<String> expected, DirectorySnapshot.Builder result,
                         Map<String, Set<String>> departments) {
        for (var user : array(users)) {
            String key = text(user.path("userid"));
            Set<String> affiliations = numbers(user.path(field));
            Set<String> previous = departments.putIfAbsent(key, affiliations);
            if (!expected.remove(key) || !affiliations.contains(id) || previous != null && !previous.equals(affiliations)) {
                throw incomplete();
            }
            result.member(id, key, text(user.path("name")));
        }
    }

    private String authorization(Profile profile, String token, long deadline) {
        Set<String> scope;
        if (profile.protocol() == DirectoryConnectionProtocol.DINGTALK) {
            var response = exchange(ding.get().uri("/auth/scopes?access_token={token}", token), deadline);
            scope = numbers(response.path("auth_org_scopes").path("authed_dept"));
        } else {
            var agent = exchange(wecom.get().uri("/cgi-bin/agent/get?access_token={token}&agentid={id}",
                    token, profile.agentId()), deadline);
            if (!profile.agentId().equals(Long.toString(number(agent.path("agentid")))) || number(agent.path("close")) != 0) {
                throw new DirectoryReadFailure("SCOPE");
            }
            scope = numbers(agent.path("allow_partys").path("partyid"));
        }
        // A few individually visible users are never proof of access to a whole department.
        if (!scope.containsAll(profile.groups()) && !scope.contains("1")) {
            throw new DirectoryReadFailure("SCOPE");
        }
        return DirectorySnapshot.fingerprint(profile.protocol().name(), profile.appId(), String.valueOf(profile.agentId()),
                profile.scope(), String.join(",", scope));
    }

    private JsonNode post(String path, String token, Map<String, Object> params, long deadline) {
        return exchange(ding.post().uri(path + "?access_token={token}", token).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(params), deadline).path("result");
    }

    private JsonNode exchange(WebClient.RequestHeadersSpec<?> request, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new DirectoryReadFailure("UPSTREAM_UNAVAILABLE");
        }
        byte[] body;
        try {
            body = request.accept(MediaType.APPLICATION_JSON).exchangeToMono(response -> {
                int status = response.statusCode().value();
                if (status == 200) {
                    return response.bodyToMono(byte[].class);
                }
                if (status == 429 || status >= 500) {
                    return Mono.error(DirectoryReadFailure.temporary(status,
                            response.headers().asHttpHeaders().getFirst("Retry-After")));
                }
                return Mono.error(new DirectoryReadFailure(status == 401 || status == 403 ? "SCOPE" : "UPSTREAM_HTTP"));
            }).block(Duration.ofNanos(Math.min(remaining, Duration.ofSeconds(5).toNanos())));
        } catch (DirectoryReadFailure failure) {
            throw failure;
        } catch (DataBufferLimitException failure) {
            throw incomplete();
        } catch (org.springframework.web.reactive.function.client.WebClientException | IllegalStateException failure) {
            throw new DirectoryReadFailure("UPSTREAM_UNAVAILABLE");
        }
        if (body == null || body.length == 0) {
            throw incomplete();
        }
        try {
            JsonNode response = json.readTree(body);
            JsonNode code = response.path("errcode");
            if (!code.isIntegralNumber() || !code.canConvertToInt()) {
                throw incomplete();
            }
            return switch (code.intValue()) {
                case 0 -> response;
                case -1 -> throw new DirectoryReadFailure("UPSTREAM_UNAVAILABLE");
                case 88, 130101, 45009, 45011 -> throw new DirectoryReadFailure("RATE_LIMITED");
                case 40001, 40013, 40014, 40125, 42001 -> throw new DirectoryReadFailure("CONFIGURATION");
                case 50001, 50002, 50004, 60003, 60011, 60020, 48002 -> throw new DirectoryReadFailure("SCOPE");
                default -> throw new DirectoryReadFailure("UPSTREAM_BUSINESS");
            };
        } catch (IOException invalidJson) {
            throw incomplete();
        }
    }

    private static Set<String> numbers(JsonNode values) {
        var result = new TreeSet<String>();
        for (var item : array(values)) {
            if (!result.add(Long.toString(number(item)))) {
                throw incomplete();
            }
        }
        return result;
    }

    private static long number(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw incomplete();
        }
        return value.longValue();
    }

    private static String text(JsonNode value) {
        if (!value.isTextual() || value.textValue().isBlank() || !value.textValue().equals(value.textValue().strip())
                || value.textValue().chars().anyMatch(Character::isISOControl)) {
            throw incomplete();
        }
        return value.textValue();
    }

    private static JsonNode array(JsonNode value) {
        if (!value.isArray()) {
            throw incomplete();
        }
        return value;
    }

    private static DirectoryReadFailure incomplete() { return new DirectoryReadFailure("INCOMPLETE"); }
}
