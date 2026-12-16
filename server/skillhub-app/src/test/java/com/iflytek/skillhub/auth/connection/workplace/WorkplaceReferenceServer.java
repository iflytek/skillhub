package com.iflytek.skillhub.auth.connection.workplace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Serves the real client over loopback. Only the transport changes, after checking the target host. */
final class WorkplaceReferenceServer implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpServer server;
    private final Map<String, String> overrides = new ConcurrentHashMap<>();
    private final Map<String, String> calls = new ConcurrentHashMap<>();
    private final WorkplaceProtocolClient client;

    WorkplaceReferenceServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::respond);
        server.start();
        client = new WorkplaceProtocolClient(endpoint -> {
            var path = endpoint.getRawPath();
            String expected = path.startsWith("/v1.0/") ? "api.dingtalk.com"
                    : path.startsWith("/topapi/") ? "oapi.dingtalk.com" : "qyapi.weixin.qq.com";
            if (!expected.equals(endpoint.getAuthority()) || !"https".equals(endpoint.getScheme())) {
                throw new IOException("Unexpected upstream");
            }
            return (HttpURLConnection) URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path
                    + (endpoint.getRawQuery() == null ? "" : "?" + endpoint.getRawQuery())).toURL().openConnection();
        });
    }

    WorkplaceProtocolClient client() { return client; }
    void override(String path, String response) { overrides.put(path, response); }
    void reset() { overrides.clear(); }
    String call(String path) { return calls.get(path); }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String query = exchange.getRequestURI().getRawQuery();
            calls.put(path, exchange.getRequestMethod() + " " + (body.isBlank() ? query : body));
            String response = switch (path) {
                case "/v1.0/oauth2/accessToken" -> JSON.readTree(body).hasNonNull("appSecret")
                        ? "{\"accessToken\":\"app\"}" : "{}";
                case "/v1.0/oauth2/userAccessToken" -> "{\"accessToken\":\"user\",\"corpId\":\"corp\"}";
                case "/v1.0/contact/users/me" -> "user".equals(exchange.getRequestHeaders().getFirst("x-acs-dingtalk-access-token"))
                        ? "{\"unionId\":\"unionEmployee\"}" : "{}";
                case "/topapi/user/getbyunionid" -> "access_token=app".equals(query)
                        ? "{\"errcode\":0,\"result\":{\"userid\":\"u\",\"contact_type\":0}}" : "{}";
                case "/topapi/v2/user/get" -> "{\"errcode\":0,\"result\":{\"userid\":\"u\",\"unionid\":\"unionEmployee\",\"active\":true}}";
                case "/cgi-bin/gettoken" -> "{\"errcode\":0,\"access_token\":\"app\"}";
                case "/cgi-bin/agent/get" -> "{\"errcode\":0,\"agentid\":123,\"close\":0}";
                case "/cgi-bin/auth/getuserinfo" -> "{\"errcode\":0,\"userid\":\"InternalUser\"}";
                case "/cgi-bin/user/get" -> "{\"errcode\":0,\"userid\":\"internaluser\",\"status\":1}";
                default -> "{}";
            };
            byte[] bytes = overrides.getOrDefault(path, response).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Override public void close() { server.stop(0); }
}
