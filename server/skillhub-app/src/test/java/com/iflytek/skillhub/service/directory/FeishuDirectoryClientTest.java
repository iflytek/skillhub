package com.iflytek.skillhub.service.directory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeishuDirectoryClientTest {

    private static final String AUTH = "/open-apis/auth/v3/tenant_access_token/internal";
    private static final String API = "/open-apis/contact/v3";
    private static final String SCOPE = API + "/scopes";
    private static final String GROUP = API + "/group/g-fixture";
    private static final String MEMBERS = GROUP + "/member/simplelist";
    private static final String PROFILES = API + "/users/batch";
    private static final String TOKEN = "t-fixture-token";
    private static final String SECRET = "fixture-only-secret";

    private final ObjectMapper mapper = new ObjectMapper();
    private final Deque<Reply> replies = new ArrayDeque<>();
    private final List<Request> requests = new ArrayList<>();
    private HttpServer server;
    private FeishuDirectoryClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        client = new FeishuDirectoryClient(mapper, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsCompleteScopeAndMembershipBeforeReturningDeterministicSnapshot() throws Exception {
        enqueueToken();
        ok(SCOPE, """
                {"user_ids":["ou_scope"],"has_more":true,"page_token":"scope+/="}
                """);
        enqueueScope();
        enqueueGroup(2);
        ok(MEMBERS, """
                {"memberlist":[{"member_id":"ou_z","member_type":"user"}],"has_more":true,"page_token":"next+/="}
                """);
        ok(MEMBERS, """
                {"memberlist":[{"member_id":"ou_a","member_type":"user"}],"has_more":false}
                """);
        ok(PROFILES, """
                {"items":[{"open_id":"ou_z","name":"乙"},{"open_id":"ou_a","name":"甲"}]}
                """);
        enqueueGroup(2);
        ok(SCOPE, """
                {"group_ids":["g-fixture"],"user_ids":["ou_scope"],"has_more":false}
                """);

        var snapshot = read();

        assertThat(snapshot.groupName()).isEqualTo("研发组");
        assertThat(snapshot.scopeFingerprint()).matches("[0-9a-f]{64}");
        assertThat(snapshot.members()).containsExactly(
                new FeishuDirectoryClient.Member("ou_a", "甲"),
                new FeishuDirectoryClient.Member("ou_z", "乙"));
        var calls = capturedRequests();
        assertThat(calls).extracting(Request::path)
                .containsExactly(AUTH, SCOPE, SCOPE, GROUP, MEMBERS, MEMBERS, PROFILES, GROUP, SCOPE);
        assertThat(calls.getFirst().method()).isEqualTo("POST");
        assertThat(calls.getFirst().authorization()).isNull();
        var credential = mapper.readTree(calls.getFirst().body());
        assertThat(credential.path("app_id").asText()).isEqualTo("cli_fixture");
        assertThat(SECRET.equals(credential.path("app_secret").asText())).isTrue();
        assertThat(calls.subList(1, calls.size())).allSatisfy(request -> {
            assertThat(request.method()).isEqualTo("GET");
            assertThat(request.authorization()).isEqualTo("Bearer " + TOKEN);
        });
        assertThat(calls.get(2).query()).contains("page_token=scope%2B%2F%3D");
        assertThat(calls.get(5).query()).contains("page_token=next%2B%2F%3D", "member_type=user",
                "member_id_type=open_id");
        assertThat(calls.get(6).query()).contains("user_id_type=open_id", "user_ids=ou_a&user_ids=ou_z");
    }

    @Test
    void acceptsTheCurrentFeishuOrdinaryGroupShapeWhenTypeIsOmitted() throws Exception {
        enqueueToken();
        enqueueScope();
        ok(GROUP, """
                {"group":{"id":"g-fixture","name":"研发组","member_user_count":1,
                "member_department_count":0}}
                """);
        ok(MEMBERS, """
                {"memberlist":[{"member_id":"ou_a","member_type":"user"}],"has_more":false}
                """);
        ok(PROFILES, """
                {"items":[{"open_id":"ou_a","name":"甲"}]}
                """);
        ok(GROUP, """
                {"group":{"id":"g-fixture","name":"研发组","member_user_count":1,
                "member_department_count":0}}
                """);
        enqueueScope();

        assertThat(read().members()).containsExactly(new FeishuDirectoryClient.Member("ou_a", "甲"));
    }

    @Test
    void aValidTokenWithoutTheSelectedGroupInScopeCannotReadContacts() {
        enqueueToken();
        ok(SCOPE, """
                {"group_ids":["g-some-other-group"],"has_more":false}
                """);

        assertFailure("SCOPE");
        assertThat(capturedRequests()).extracting(Request::path).containsExactly(AUTH, SCOPE);
    }

    @Test
    void laterHttpFailureDoesNotReturnTheFirstPageAsASnapshot() {
        startMembers(2);
        ok(MEMBERS, """
                {"memberlist":[{"member_id":"ou_a","member_type":"user"}],"has_more":true,"page_token":"next"}
                """);
        add(MEMBERS, 503, "{\"error\":\"" + SECRET + "\"}");

        assertFailure("UPSTREAM_HTTP");
        assertThat(capturedRequests()).extracting(Request::path).containsExactly(AUTH, SCOPE, GROUP, MEMBERS, MEMBERS);
    }

    @Test
    void rejectsBusinessFailureWithinSuccessfulHttpResponseWithoutExposingItsMessage() {
        enqueueToken();
        enqueueScope();
        add(GROUP, 200, "{\"code\":50101,\"msg\":\"" + SECRET + "\"}");

        assertFailure("UPSTREAM_BUSINESS");
    }

    @Test
    void missingAndRepeatedContinuationTokensFailClosed() {
        startMembers(1);
        ok(MEMBERS, """
                {"memberlist":[],"has_more":true}
                """);
        assertFailure("INCOMPLETE");

        startMembers(1);
        ok(MEMBERS, """
                {"memberlist":[],"has_more":true,"page_token":"same"}
                """);
        ok(MEMBERS, """
                {"memberlist":[],"has_more":true,"page_token":"same"}
                """);
        assertFailure("INCOMPLETE");
    }

    @Test
    void filtersAndMissingProfilesAreDistinguishedFromAnEmptyGroup() {
        startMembers(2);
        ok(MEMBERS, """
                {"memberlist":[{"member_id":"ou_a","member_type":"user"}],"has_more":false}
                """);
        assertFailure("INCOMPLETE");

        startMembers(1);
        enqueueOneMember();
        ok(PROFILES, """
                {"items":[]}
                """);
        assertFailure("SCOPE");
    }

    @Test
    void profileMustBelongToTheRequestedMembers() {
        startMembers(1);
        enqueueOneMember();
        ok(PROFILES, """
                {"items":[{"open_id":"ou_other","name":"Unrelated user"}]}
                """);

        assertFailure("INCOMPLETE");
    }

    @Test
    void authorizationRangeChangeInvalidatesAnOtherwiseSuccessfulRead() {
        startMembers(1);
        enqueueOneMember();
        ok(PROFILES, """
                {"items":[{"open_id":"ou_a","name":"甲"}]}
                """);
        enqueueGroup(1);
        ok(SCOPE, """
                {"group_ids":["g-fixture"],"department_ids":["od_new"],"has_more":false}
                """);

        assertFailure("SCOPE_CHANGED");
    }

    @Test
    void rejectsDynamicAndDepartmentBackedGroups() {
        enqueueToken();
        enqueueScope();
        ok(GROUP, """
                {"group":{"type":2,"id":"g-fixture","name":"Dynamic","member_user_count":4,"member_department_count":0}}
                """);
        assertFailure("UNSUPPORTED_GROUP");

        enqueueToken();
        enqueueScope();
        ok(GROUP, """
                {"group":{"type":1,"id":"g-fixture","name":"Department","member_user_count":4,"member_department_count":1}}
                """);
        assertFailure("UNSUPPORTED_GROUP");
    }

    @Test
    void acceptsExplicitEmptyGroupWhenAllChecksAgree() {
        startMembers(0);
        ok(MEMBERS, """
                {"memberlist":[],"has_more":false}
                """);
        enqueueGroup(0);
        enqueueScope();

        assertThat(read().members()).isEmpty();
        assertThat(capturedRequests()).extracting(Request::path)
                .containsExactly(AUTH, SCOPE, GROUP, MEMBERS, GROUP, SCOPE);
    }

    @Test
    void responseSizeAndGroupSizeAreBounded() {
        enqueueToken();
        add(SCOPE, 200, " ".repeat(256 * 1024 + 1));
        assertFailure("INCOMPLETE");

        startMembers(101);
        assertFailure("INCOMPLETE");
        assertThat(capturedRequests()).extracting(Request::path).doesNotContain(MEMBERS, PROFILES);
    }

    @Test
    void doesNotFollowAProviderRedirect() {
        enqueueToken();
        synchronized (this) {
            replies.add(new Reply(SCOPE, 302, "", "/redirect-target"));
        }

        assertFailure("UPSTREAM_HTTP");
        assertThat(capturedRequests()).extracting(Request::path).containsExactly(AUTH, SCOPE);
    }

    private FeishuDirectoryClient.Snapshot read() {
        return client.read("cli_fixture", SECRET, "g-fixture");
    }

    private void assertFailure(String code) {
        assertThatThrownBy(this::read).isInstanceOfSatisfying(FeishuDirectoryClient.Failure.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.getMessage()).isEqualTo(code);
            assertThat(failure.getCause()).isNull();
        });
    }

    private void startMembers(int count) {
        enqueueToken();
        enqueueScope();
        enqueueGroup(count);
    }

    private void enqueueToken() {
        add(AUTH, 200, """
                {"code":0,"tenant_access_token":"%s","expire":7200}
                """.formatted(TOKEN));
    }

    private void enqueueScope() {
        ok(SCOPE, """
                {"group_ids":["g-fixture"],"has_more":false}
                """);
    }

    private void enqueueGroup(int count) {
        ok(GROUP, """
                {"group":{"type":1,"id":"g-fixture","name":"研发组","member_user_count":%d,"member_department_count":0}}
                """.formatted(count));
    }

    private void enqueueOneMember() {
        ok(MEMBERS, """
                {"memberlist":[{"member_id":"ou_a","member_type":"user"}],"has_more":false}
                """);
    }

    private void ok(String path, String data) {
        add(path, 200, "{\"code\":0,\"data\":" + data + "}");
    }

    private synchronized void add(String path, int status, String body) {
        replies.add(new Reply(path, status, body, null));
    }

    private synchronized List<Request> capturedRequests() {
        return List.copyOf(requests);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Reply reply;
            synchronized (this) {
                requests.add(new Request(exchange.getRequestMethod(), path, exchange.getRequestURI().getRawQuery(),
                        exchange.getRequestHeaders().getFirst("Authorization"), body));
                reply = replies.poll();
            }
            if (reply == null || !Objects.equals(reply.path(), path)) {
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            if (reply.location() != null) {
                exchange.getResponseHeaders().set("Location", reply.location());
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            byte[] content = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), content.length == 0 ? -1 : content.length);
            exchange.getResponseBody().write(content);
        }
    }

    private record Reply(String path, int status, String body, String location) {}

    private record Request(String method, String path, String query, String authorization, String body) {}
}
