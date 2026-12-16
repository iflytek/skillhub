package com.iflytek.skillhub.auth.connection.dingtalk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * DingTalk OAuth2 authorization-code and enterprise-membership protocol used by organization
 * login connections.
 *
 * <p>DingTalk user info requires {@code x-acs-dingtalk-access-token}; enterprise membership is
 * checked with a short-lived enterprise access token and {@code topapi/user/getbyunionid}. Tokens,
 * secrets, authorization codes and raw responses never appear in logs or exception messages.
 */
@Component
public class DingTalkProtocolClient {
    private static final Logger log = LoggerFactory.getLogger(DingTalkProtocolClient.class);
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int ENTERPRISE_MEMBER_NOT_IN_CORP = 60121;

    private final RestClient restClient;
    private final Clock clock;
    private final ConcurrentHashMap<String, CachedToken> enterpriseTokens = new ConcurrentHashMap<>();

    @Autowired
    public DingTalkProtocolClient() {
        this(RestClient.builder().requestFactory(requestFactory()), Clock.systemUTC());
    }

    DingTalkProtocolClient(RestClient.Builder builder) {
        this(builder, Clock.systemUTC());
    }

    DingTalkProtocolClient(RestClient.Builder builder, Clock clock) {
        this.restClient = builder.build();
        this.clock = clock;
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout((int) CONNECT_TIMEOUT.toMillis());
        factory.setReadTimeout((int) READ_TIMEOUT.toMillis());
        return factory;
    }

    /** Builds the browser authorization URI for one connection revision. */
    public URI authorizationUri(DingTalkConnectionConfiguration configuration, String redirectUri, String state) {
        requireText(redirectUri, "redirectUri");
        requireText(state, "state");
        String query = "redirect_uri=" + encode(redirectUri)
                + "&response_type=code"
                + "&client_id=" + encode(configuration.appKey())
                + "&scope=openid"
                + "&state=" + encode(state)
                + "&prompt=consent";
        return URI.create(configuration.resolvedAuthorizeUri() + "?" + query);
    }

    /** Exchanges the callback authorization code for a user access token. */
    public String exchangeCode(DingTalkConnectionConfiguration configuration, String appSecret, String code) {
        requireText(appSecret, "appSecret");
        requireText(code, "code");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientId", configuration.appKey());
        body.put("clientSecret", appSecret);
        body.put("code", code);
        body.put("grantType", "authorization_code");
        String endpoint = configuration.resolvedTokenUri();
        log.info("DingTalk connection token exchange started: endpointHost={}", host(endpoint));
        JsonNode response = postJson(endpoint, body, "token");
        String accessToken = text(response, "accessToken");
        if (accessToken == null) {
            throw new DingTalkProtocolException("dingtalk_token_rejected");
        }
        log.info("DingTalk connection token exchange succeeded: endpointHost={}", host(endpoint));
        return accessToken;
    }

    /** Validates the connection's app credentials without a user session. */
    public void verifyAppCredentials(DingTalkConnectionConfiguration configuration, String appSecret) {
        requireText(appSecret, "appSecret");
        String endpoint = configuration.resolvedCorpTokenUri();
        log.info("DingTalk connection credential probe started: endpointHost={}", host(endpoint));
        String token = fetchEnterpriseToken(configuration, appSecret, "app_credentials");
        if (token == null) {
            throw new DingTalkProtocolException("dingtalk_app_credentials_rejected");
        }
        log.info("DingTalk connection credential probe succeeded: endpointHost={}", host(endpoint));
    }

    /** Loads and validates the identity facts consumed by the unified identity core. */
    public DingTalkUser userInfo(DingTalkConnectionConfiguration configuration, String accessToken) {
        requireText(accessToken, "accessToken");
        String endpoint = configuration.resolvedUserInfoUri();
        JsonNode response;
        try {
            response = restClient.get()
                    .uri(endpoint)
                    .header("x-acs-dingtalk-access-token", accessToken)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .exchange((request, clientResponse) -> {
                        if (!clientResponse.getStatusCode().is2xxSuccessful()) {
                            throw new DingTalkProtocolException("dingtalk_userinfo_http");
                        }
                        return readBounded(clientResponse.getBody());
                    });
        } catch (RestClientException failure) {
            throw new DingTalkProtocolException("dingtalk_userinfo_unavailable");
        } catch (IllegalStateException failure) {
            throw new DingTalkProtocolException("dingtalk_userinfo_unavailable");
        }
        if (!response.isObject()) {
            throw new DingTalkProtocolException("dingtalk_response_invalid");
        }
        String unionId = text(response, "unionId");
        if (unionId == null) {
            throw new DingTalkProtocolException("dingtalk_subject_missing");
        }
        String displayName = text(response, "nick");
        String avatarUrl = text(response, "avatarUrl");
        log.info("DingTalk connection userinfo parsed: endpointHost={}, unionIdPresent=true, displayNamePresent={}",
                host(endpoint), displayName != null);
        return new DingTalkUser(unionId, displayName, avatarUrl);
    }

    /**
     * Confirms that the verified unionId belongs to the enterprise owning the configured app.
     * The enterprise access token is cached per connection revision and credential digest only.
     */
    public void verifyEnterpriseMember(DingTalkConnectionConfiguration configuration, String appSecret,
                                       String unionId, String cacheScope) {
        requireText(appSecret, "appSecret");
        requireText(unionId, "unionId");
        String accessToken = enterpriseAccessToken(configuration, appSecret, cacheScope);
        String endpoint = configuration.resolvedCorpMemberUri() + "?access_token=" + encode(accessToken);
        JsonNode response = postJson(endpoint, Map.of("unionid", unionId), "member");
        int errcode = response.path("errcode").asInt(Integer.MIN_VALUE);
        if (errcode == ENTERPRISE_MEMBER_NOT_IN_CORP) {
            throw new DingTalkProtocolException("dingtalk_not_enterprise_member");
        }
        if (errcode != 0) {
            throw new DingTalkProtocolException("dingtalk_member_lookup_rejected");
        }
        JsonNode result = response.path("result");
        // Official getbyunionid semantics: contact_type 0 is an internal employee,
        // 1 is an external contact. Only employees of this enterprise may sign in.
        if (result.path("contact_type").asInt(Integer.MIN_VALUE) != 0) {
            throw new DingTalkProtocolException("dingtalk_not_enterprise_member");
        }
        String userId = text(result, "userid");
        if (userId == null) {
            throw new DingTalkProtocolException("dingtalk_member_missing");
        }
    }

    private String enterpriseAccessToken(DingTalkConnectionConfiguration configuration, String appSecret,
                                         String cacheScope) {
        String key = cacheScope == null ? null : cacheScope + ":" + digest(appSecret);
        if (key != null) {
            CachedToken cached = enterpriseTokens.get(key);
            Instant now = clock.instant();
            if (cached != null && now.isBefore(cached.expiresAt())) {
                return cached.token();
            }
            if (cached != null) {
                enterpriseTokens.remove(key, cached);
            }
        }
        String endpoint = configuration.resolvedCorpTokenUri();
        JsonNode response = postJson(endpoint, enterpriseTokenBody(configuration, appSecret), "enterprise_token");
        String accessToken = text(response, "accessToken");
        if (accessToken == null) {
            throw new DingTalkProtocolException("dingtalk_app_credentials_rejected");
        }
        if (key != null) {
            long expireIn = response.path("expireIn").asLong(0);
            if (expireIn > 0) {
                long safety = Math.min(60, Math.max(1, expireIn / 4));
                long ttl = Math.min(300, Math.max(1, expireIn - safety));
                enterpriseTokens.put(key, new CachedToken(accessToken, clock.instant().plusSeconds(ttl)));
            }
        }
        return accessToken;
    }

    private String fetchEnterpriseToken(DingTalkConnectionConfiguration configuration, String appSecret,
                                        String operation) {
        String endpoint = configuration.resolvedCorpTokenUri();
        JsonNode response = postJson(endpoint, enterpriseTokenBody(configuration, appSecret), operation);
        String accessToken = text(response, "accessToken");
        if (accessToken == null) {
            throw new DingTalkProtocolException("dingtalk_app_credentials_rejected");
        }
        return accessToken;
    }

    private static Map<String, Object> enterpriseTokenBody(DingTalkConnectionConfiguration configuration,
                                                           String appSecret) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appKey", configuration.appKey());
        body.put("appSecret", appSecret);
        return body;
    }

    private JsonNode postJson(String endpoint, Map<String, Object> body, String operation) {
        try {
            return restClient.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                    .body(body)
                    .exchange((request, response) -> {
                        if (!response.getStatusCode().is2xxSuccessful()) {
                            throw new DingTalkProtocolException("dingtalk_" + operation + "_http");
                        }
                        return readBounded(response.getBody());
                    });
        } catch (RestClientException failure) {
            throw new DingTalkProtocolException("dingtalk_" + operation + "_unavailable");
        } catch (IllegalStateException failure) {
            throw new DingTalkProtocolException("dingtalk_" + operation + "_unavailable");
        }
    }

    private static JsonNode readBounded(InputStream body) {
        try {
            byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
            if (bytes.length > MAX_RESPONSE_BYTES) {
                throw new DingTalkProtocolException("dingtalk_response_too_large");
            }
            return MAPPER.readTree(bytes);
        } catch (IOException failure) {
            throw new DingTalkProtocolException("dingtalk_response_invalid");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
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

    private static String digest(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    /** Identity facts that may enter the unified identity core; the raw envelope is discarded. */
    public record DingTalkUser(String unionId, String displayName, String avatarUrl) {
        @Override
        public String toString() {
            return "DingTalkUser[redacted]";
        }
    }

    private record CachedToken(String token, Instant expiresAt) {
        @Override
        public String toString() {
            return "CachedToken[redacted]";
        }
    }
}
