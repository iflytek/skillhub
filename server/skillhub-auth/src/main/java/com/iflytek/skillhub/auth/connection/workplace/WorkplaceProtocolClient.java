package com.iflytek.skillhub.auth.connection.workplace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.stereotype.Component;

/** The caller supplies application coordinates, never a token destination or a member profile. */
@Component
public class WorkplaceProtocolClient {
    private static final int MAX_BODY = 64 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DING = "https://api.dingtalk.com/v1.0/";
    private static final String TOP = "https://oapi.dingtalk.com/topapi/";
    private static final String WECOM = "https://qyapi.weixin.qq.com/cgi-bin/";
    private final Transport transport;

    public WorkplaceProtocolClient() {
        this(endpoint -> (HttpURLConnection) endpoint.toURL().openConnection());
    }

    WorkplaceProtocolClient(Transport transport) {
        this.transport = transport;
    }

    @FunctionalInterface
    interface Transport {
        HttpURLConnection open(URI endpoint) throws IOException;
    }

    public URI authorize(WorkplaceConfiguration settings, String state) {
        String url = switch (settings.provider()) {
            case DINGTALK -> "https://login.dingtalk.com/oauth2/auth?response_type=code&scope=openid%20corpid"
                    + "&prompt=consent&client_id=" + settings.appId() + "&corpId=" + settings.corpId();
            case WECOM -> "https://login.work.weixin.qq.com/wwlogin/sso/login?login_type=CorpApp&appid="
                    + settings.corpId() + "&agentid=" + settings.appId();
        };
        return URI.create(url + "&redirect_uri=" + encode(settings.callbackUri()) + "&state=" + encode(state));
    }

    public void probe(WorkplaceConfiguration settings, String secret) {
        appToken(settings, secret);
    }

    public String authenticate(WorkplaceConfiguration settings, String secret, String code) {
        require(code != null && !code.isBlank() && code.length() <= 2048, Reason.AUTHORIZATION_FAILED);
        String token = appToken(settings, secret);
        String subject = switch (settings.provider()) {
            case DINGTALK -> dingMember(settings, secret, code, token);
            case WECOM -> wecomMember(settings, code, token);
        };
        try {
            return settings.validateSubject(subject);
        } catch (IllegalArgumentException invalid) {
            throw new Failure(Reason.INVALID_MEMBER);
        }
    }

    private String appToken(WorkplaceConfiguration settings, String secret) {
        if (settings.provider() == Workplace.DINGTALK) {
            var token = request(DING + "oauth2/accessToken", Map.of("appKey", settings.appId(), "appSecret", secret),
                    null, Reason.APP_CREDENTIALS);
            verifyCorp(settings, token);
            return text(token, "accessToken", Reason.APP_CREDENTIALS);
        }
        var credentials = request(WECOM + "gettoken?corpid=" + settings.corpId() + "&corpsecret=" + encode(secret),
                null, null, Reason.APP_CREDENTIALS);
        verifyCorp(settings, credentials);
        String token = text(credentials, "access_token", Reason.APP_CREDENTIALS);
        var agent = request(WECOM + "agent/get?access_token=" + encode(token) + "&agentid=" + settings.appId(),
                null, null, Reason.APP_CREDENTIALS);
        verifyCorp(settings, agent);
        require(settings.appId().equals(agent.path("agentid").asText()) && integer(agent, "close", 0),
                Reason.APP_CREDENTIALS);
        return token;
    }

    private String dingMember(WorkplaceConfiguration settings, String secret, String code, String appToken) {
        var authorized = request(DING + "oauth2/userAccessToken", Map.of("clientId", settings.appId(),
                "clientSecret", secret, "code", code, "grantType", "authorization_code"), null, Reason.AUTHORIZATION_FAILED);
        require(settings.corpId().equals(authorized.path("corpId").textValue()), Reason.CORP_MISMATCH);
        String userToken = text(authorized, "accessToken", Reason.AUTHORIZATION_FAILED);
        var profile = request(DING + "contact/users/me", null, userToken, Reason.PROFILE_UNAVAILABLE);
        verifyCorp(settings, profile);
        String union = text(profile, "unionId", Reason.INVALID_MEMBER);
        String query = "?access_token=" + encode(appToken);
        var lookup = request(TOP + "user/getbyunionid" + query, Map.of("unionid", union), null,
                Reason.MEMBER_UNAVAILABLE).path("result");
        verifyCorp(settings, lookup);
        require("0".equals(lookup.path("contact_type").asText()), Reason.INVALID_MEMBER);
        String user = text(lookup, "userid", Reason.INVALID_MEMBER);
        var member = request(TOP + "v2/user/get" + query, Map.of("userid", user), null,
                Reason.MEMBER_UNAVAILABLE).path("result");
        verifyCorp(settings, member);
        require(user.equals(member.path("userid").textValue()) && union.equals(member.path("unionid").textValue()),
                Reason.INVALID_MEMBER);
        require(member.path("active").booleanValue(), Reason.INACTIVE_MEMBER);
        return union;
    }

    private String wecomMember(WorkplaceConfiguration settings, String code, String appToken) {
        String query = "?access_token=" + encode(appToken);
        var identity = request(WECOM + "auth/getuserinfo" + query + "&code=" + encode(code), null, null,
                Reason.AUTHORIZATION_FAILED);
        verifyCorp(settings, identity);
        require(!identity.hasNonNull("openid") && !identity.hasNonNull("OpenId")
                && !identity.hasNonNull("external_userid"), Reason.INVALID_MEMBER);
        String user = text(identity, "userid", Reason.INVALID_MEMBER);
        var member = request(WECOM + "user/get" + query + "&userid=" + encode(user), null, null,
                Reason.MEMBER_UNAVAILABLE);
        verifyCorp(settings, member);
        require(user.equalsIgnoreCase(member.path("userid").textValue()), Reason.INVALID_MEMBER);
        require(integer(member, "status", 1), Reason.INACTIVE_MEMBER);
        return user;
    }

    private JsonNode request(String url, Map<String, String> body, String token, Reason rejected) {
        try {
            var connection = transport.open(URI.create(url));
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(10000);
                connection.setUseCaches(false);
                if (token != null) {
                    connection.setRequestProperty("x-acs-dingtalk-access-token", token);
                }
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
                    byte[] bytes = JSON.writeValueAsBytes(body);
                    connection.setFixedLengthStreamingMode(bytes.length);
                    try (var out = connection.getOutputStream()) {
                        out.write(bytes);
                    }
                }
                require(connection.getResponseCode() == 200, rejected);
                try (var input = connection.getInputStream()) {
                    byte[] bytes = input.readNBytes(MAX_BODY + 1);
                    require(bytes.length <= MAX_BODY, rejected);
                    var response = JSON.readTree(bytes);
                    require(response != null && response.isObject() && !response.has("code") && !response.has("error"), rejected);
                    if (!url.startsWith(DING) || response.has("errcode")) {
                        require(integer(response, "errcode", 0), rejected);
                    }
                    return response;
                }
            } finally {
                connection.disconnect();
            }
        } catch (IOException | IllegalArgumentException invalid) {
            // Transport exceptions may contain a full query string or a raw vendor payload.
            throw new Failure(Reason.UNAVAILABLE);
        }
    }

    private static boolean integer(JsonNode response, String field, int expected) {
        JsonNode value = response.path(field);
        return value.isIntegralNumber() && value.canConvertToInt() && value.intValue() == expected;
    }

    private static void verifyCorp(WorkplaceConfiguration settings, JsonNode response) {
        for (String field : new String[]{"corpId", "corpid", "corp_id"}) {
            require(!response.has(field) || settings.corpId().equals(response.path(field).textValue()), Reason.CORP_MISMATCH);
        }
    }

    private static String text(JsonNode response, String key, Reason reason) {
        String value = response.path(key).textValue();
        require(value != null && !value.isBlank(), reason);
        return value;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static void require(boolean valid, Reason reason) {
        if (!valid) throw new Failure(reason);
    }

    public enum Reason {
        APP_CREDENTIALS, AUTHORIZATION_FAILED, CORP_MISMATCH, PROFILE_UNAVAILABLE, MEMBER_UNAVAILABLE,
        INVALID_MEMBER, INACTIVE_MEMBER, UNAVAILABLE
    }

    public static final class Failure extends RuntimeException {
        private final Reason reason;
        Failure(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }
        public Reason reason() { return reason; }
    }
}
