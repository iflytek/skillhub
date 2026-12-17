package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol.DINGTALK;
import static com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol.WECOM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.DirectoryPullProperties.Profile;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorkplaceSnapshotReaderTest {
    private final ConcurrentLinkedQueue<String> replies = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> requests = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private WorkplaceSnapshotReader reader;
    private static final String TOKEN = "{\"errcode\":0,\"access_token\":\"local-token\"}";
    private static final String SCOPE = "{\"errcode\":0,\"auth_org_scopes\":{\"authed_dept\":[2,3]}}";
    private static final String AGENT = "{\"errcode\":0,\"agentid\":42,\"close\":0,\"allow_partys\":{\"partyid\":[2,3]}}";
    private static final String GROUP = "{\"errcode\":0,\"department\":{\"id\":2,\"name\":\"Research\",\"parentid\":1}}";
    private static final String EMPTY = "{\"errcode\":0,\"userlist\":[]}";

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + " "
                        + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                var reply = replies.poll();
                byte[] body = (reply == null ? "{}" : reply).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        reader = new WorkplaceSnapshotReader(new ObjectMapper(), origin, origin);
    }

    @AfterEach
    void stop() { server.stop(0); }

    private Profile profile(DirectoryConnectionProtocol protocol, String... groups) {
        return new Profile(true, "org", protocol, List.of(groups), "test", "app", "42", null, null, null, 1);
    }

    private String result(String fields) {
        return "{\"errcode\":0,\"result\":{" + fields + "}}";
    }

    @Test
    void paginatesDingTalkAndSeparatesSameNameUsersWhilePreservingEveryDirectAffiliation() {
        String shared = "{\"userid\":\"u1\",\"name\":\"Li\",\"dept_id_list\":[2,3]}";
        String other = "{\"userid\":\"u2\",\"name\":\"Li\",\"dept_id_list\":[2]}";
        replies.addAll(List.of(TOKEN, SCOPE,
                result("\"dept_id\":2,\"name\":\"Parent\",\"parent_id\":1"), result("\"userid_list\":[\"u1\",\"u2\"]"),
                result("\"list\":[" + shared + "],\"has_more\":true,\"next_cursor\":1"),
                result("\"list\":[" + other + "],\"has_more\":false"),
                result("\"dept_id\":3,\"name\":\"Child\",\"parent_id\":2"), result("\"userid_list\":[\"u1\"]"),
                result("\"list\":[" + shared + "],\"has_more\":false"), SCOPE));
        var snapshot = reader.read(profile(DINGTALK, "2", "3"));
        assertThat(snapshot.people()).containsOnlyKeys("u1", "u2");
        assertThat(snapshot.groups().get("2").members()).containsExactlyInAnyOrder("u1", "u2");
        assertThat(snapshot.groups().get("3").members()).containsExactly("u1");
        assertThat(requests).anySatisfy(request -> assertThat(request).startsWith("POST /topapi/v2/user/list ").contains("\"cursor\":1"));
        assertThat(replies).isEmpty();
    }

    @Test
    void rejectsRepeatedCursorAndLaterBusinessFailureEvenAfterValidFirstPage() {
        for (String last : List.of(result("\"list\":[],\"has_more\":true,\"next_cursor\":1"),
                "{\"errcode\":60011,\"errmsg\":\"do not disclose\"}")) {
            replies.addAll(List.of(TOKEN, SCOPE, result("\"dept_id\":2,\"name\":\"Group\",\"parent_id\":1"),
                    result("\"userid_list\":[\"u1\"]"),
                    result("\"list\":[{\"userid\":\"u1\",\"name\":\"Li\",\"dept_id_list\":[2]}],\"has_more\":true,\"next_cursor\":1"), last));
            assertThatThrownBy(() -> reader.read(profile(DINGTALK, "2"))).isInstanceOf(DirectoryReadFailure.class)
                    .hasMessageMatching("INCOMPLETE|SCOPE");
            assertThat(replies).isEmpty();
        }
    }

    @Test
    void weComRequiresWholeDepartmentAccessAndIndependentRosterAgreementForAnEmptyResult() {
        replies.addAll(List.of(TOKEN, AGENT, GROUP, EMPTY, EMPTY, AGENT));
        assertThat(reader.read(profile(WECOM, "2")).groups().get("2").members()).isEmpty();
        assertThat(requests).containsExactly("GET /cgi-bin/gettoken ", "GET /cgi-bin/agent/get ",
                "GET /cgi-bin/department/get ", "GET /cgi-bin/user/simplelist ", "GET /cgi-bin/user/list ", "GET /cgi-bin/agent/get ");
        replies.addAll(List.of(TOKEN, AGENT, GROUP, "{\"errcode\":0,\"userlist\":[{\"userid\":\"u1\"}]}", EMPTY));
        assertThatThrownBy(() -> reader.read(profile(WECOM, "2"))).hasMessage("INCOMPLETE");
        replies.addAll(List.of(TOKEN, AGENT, GROUP, EMPTY, EMPTY, AGENT.replace("[2,3]", "[2]")));
        assertThatThrownBy(() -> reader.read(profile(WECOM, "2"))).hasMessage("SCOPE_CHANGED");
        replies.addAll(List.of(TOKEN, AGENT.replace("[2,3]", "[3]")));
        assertThatThrownBy(() -> reader.read(profile(WECOM, "2"))).hasMessage("SCOPE");
    }
}
