package com.iflytek.skillhub.auth.connection.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Feishu OAuth2 authorization-code protocol used by organization login connections.
 *
 * <p>Feishu returns business errors inside HTTP 200 envelopes, so every response is parsed and
 * the business code checked before trusting any identity field. The app secret and the user
 * access token never appear in logs; only the endpoint host and presence flags are recorded.
 */
@Component
public class FeishuProtocolClient {
    private static final Logger log = LoggerFactory.getLogger(FeishuProtocolClient.class);
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RestClient restClient;

    public FeishuProtocolClient() {
        this(RestClient.builder().requestFactory(requestFactory()));
    }

    FeishuProtocolClient(RestClient.Builder builder) {
        this.restClient = builder.build();
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        return factory;
    }

    /** Builds the browser authorization URI for one connection revision. */
    public URI authorizationUri(FeishuConnectionConfiguration configuration, String redirectUri, String state) {
        requireText(redirectUri, "redirectUri");
        requireText(state, "state");
        String query = "response_type=code"
                + "&client_id=" + encode(configuration.appId())
                + "&redirect_uri=" + encode(redirectUri)
                + "&state=" + encode(state);
        return URI.create(configuration.resolvedAuthorizeUri()
                + (configuration.resolvedAuthorizeUri().contains("?") ? "&" : "?")
                + query);
    }

    /** Exchanges the callback code for a user access token. */
    public String exchangeCode(FeishuConnectionConfiguration configuration, String appSecret,
                               String code, String redirectUri) {
        requireText(appSecret, "appSecret");
        requireText(code, "code");
        requireText(redirectUri, "redirectUri");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("grant_type", "authorization_code");
        body.put("client_id", configuration.appId());
        body.put("client_secret", appSecret);
        body.put("code", code);
        body.put("redirect_uri", redirectUri);
        String endpoint = configuration.resolvedTokenUri();
        log.info("Feishu connection token exchange started: endpointHost={}", host(endpoint));
        JsonNode response = postJson(endpoint, body, "token");
        if (response.path("code").asInt(-1) != 0) {
            throw new FeishuProtocolException("feishu_token_rejected");
        }
        String accessToken = text(response, "access_token");
        String tokenType = text(response, "token_type");
        if (accessToken == null || (tokenType != null && !"Bearer".equalsIgnoreCase(tokenType))) {
            throw new FeishuProtocolException("feishu_token_invalid");
        }
        log.info("Feishu connection token exchange succeeded: endpointHost={}", host(endpoint));
        return accessToken;
    }

    /**
     * Validates the connection's app credentials without a user session. Feishu returns a tenant
     * access token for a valid app id/secret pair; the token itself is discarded.
     */
    public void verifyAppCredentials(FeishuConnectionConfiguration configuration, String appSecret) {
        requireText(appSecret, "appSecret");
        String endpoint = tenantTokenUri(configuration);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app_id", configuration.appId());
        body.put("app_secret", appSecret);
        log.info("Feishu connection credential probe started: endpointHost={}", host(endpoint));
        JsonNode response = postJson(endpoint, body, "app_credentials");
        if (response.path("code").asInt(-1) != 0 || text(response, "tenant_access_token") == null) {
            throw new FeishuProtocolException("feishu_app_credentials_rejected");
        }
        log.info("Feishu connection credential probe succeeded: endpointHost={}", host(endpoint));
    }

    private static String tenantTokenUri(FeishuConnectionConfiguration configuration) {
        URI userInfo = URI.create(configuration.resolvedUserInfoUri());
        String authority = userInfo.getScheme() + "://" + userInfo.getRawAuthority();
        return authority + "/open-apis/auth/v3/tenant_access_token/internal";
    }

    /** Loads and validates the identity facts consumed by the unified identity core. */
    public FeishuUser userInfo(FeishuConnectionConfiguration configuration, String accessToken) {
        requireText(accessToken, "accessToken");
        String endpoint = configuration.resolvedUserInfoUri();
        JsonNode response = restClient.get()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .exchange((request, clientResponse) -> {
                    if (!clientResponse.getStatusCode().is2xxSuccessful()) {
                        throw new FeishuProtocolException("feishu_userinfo_http");
                    }
                    return readBounded(clientResponse.getBody());
                });
        if (response.path("code").asInt(-1) != 0 || !response.hasNonNull("data")) {
            throw new FeishuProtocolException("feishu_userinfo_rejected");
        }
        JsonNode data = response.get("data");
        String openId = text(data, "open_id");
        String tenantKey = text(data, "tenant_key");
        if (openId == null) {
            throw new FeishuProtocolException("feishu_subject_missing");
        }
        if (!configuration.allowsTenant(tenantKey)) {
            throw new FeishuProtocolException("feishu_tenant_rejected");
        }
        String email = text(data, "enterprise_email");
        if (email == null) {
            email = text(data, "email");
        }
        String displayName = text(data, "name");
        if (displayName == null) {
            displayName = text(data, "en_name");
        }
        log.info("Feishu connection userinfo parsed: endpointHost={}, openIdPresent=true, tenantKeyPresent={}, emailPresent={}",
                host(endpoint), tenantKey != null, email != null);
        return new FeishuUser(openId, tenantKey, email, displayName, text(data, "avatar_url"));
    }

    private JsonNode postJson(String endpoint, Map<String, Object> body, String operation) {
        return restClient.post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .body(body)
                .exchange((request, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new FeishuProtocolException("feishu_" + operation + "_http");
                    }
                    return readBounded(response.getBody());
                });
    }

    private static JsonNode readBounded(InputStream body) {
        try {
            byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
            if (bytes.length > MAX_RESPONSE_BYTES) {
                throw new FeishuProtocolException("feishu_response_too_large");
            }
            return MAPPER.readTree(bytes);
        } catch (IOException failure) {
            throw new FeishuProtocolException("feishu_response_invalid");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText().trim();
        return text.isEmpty() ? null : text;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String host(String uri) {
        try {
            String host = URI.create(uri).getHost();
            return host == null ? "invalid" : host;
        } catch (IllegalArgumentException invalid) {
            return "invalid";
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    /** Identity facts that may enter the unified identity core; the raw envelope is discarded. */
    public record FeishuUser(String openId, String tenantKey, String email, String displayName, String avatarUrl) {
    }
}
