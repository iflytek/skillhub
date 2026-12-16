package com.iflytek.skillhub.auth.connection.dingtalk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DingTalkConnectionConfigurationTest {
    private static final String APP_KEY = "dingaaaaaaaa";

    @Test
    void resolvesOfficialDefaultEndpoints() {
        var configuration = new DingTalkConnectionConfiguration(APP_KEY, null, null, null, null, null);

        assertThat(configuration.resolvedAuthorizeUri()).isEqualTo("https://login.dingtalk.com/oauth2/auth");
        assertThat(configuration.resolvedTokenUri())
                .isEqualTo("https://api.dingtalk.com/v1.0/oauth2/userAccessToken");
        assertThat(configuration.resolvedUserInfoUri())
                .isEqualTo("https://api.dingtalk.com/v1.0/contact/users/me");
        assertThat(configuration.resolvedCorpTokenUri())
                .isEqualTo("https://api.dingtalk.com/v1.0/oauth2/accessToken");
        assertThat(configuration.resolvedCorpMemberUri())
                .isEqualTo("https://oapi.dingtalk.com/topapi/user/getbyunionid");
    }

    @Test
    void acceptsLoopbackHttpReferenceEndpointsOnly() {
        var configuration = new DingTalkConnectionConfiguration(APP_KEY,
                "http://127.0.0.1:18080/authorize", "http://127.0.0.1:18080/token",
                "http://localhost:18080/userinfo", "http://127.0.0.1:18080/corp-token",
                "http://127.0.0.1:18080/member");

        assertThat(configuration.authorizeUri()).startsWith("http://127.0.0.1:18080/");

        var ipv6 = new DingTalkConnectionConfiguration(APP_KEY, "http://[::1]:18080/authorize", null,
                "http://[::1]:18080/userinfo", null, null);
        assertThat(ipv6.authorizeUri()).isEqualTo("http://[::1]:18080/authorize");
        assertThat(ipv6.userInfoUri()).isEqualTo("http://[::1]:18080/userinfo");
    }

    @Test
    void rejectsInvalidAppKeyAndUnsafeEndpoints() {
        assertThatThrownBy(() -> new DingTalkConnectionConfiguration("bad key!", null, null, null, null, null))
                .hasMessage("error.loginConnection.config.invalid");
        assertThatThrownBy(() -> new DingTalkConnectionConfiguration(APP_KEY,
                "http://example.com/authorize", null, null, null, null))
                .hasMessage("error.loginConnection.config.invalid");
        assertThatThrownBy(() -> new DingTalkConnectionConfiguration(APP_KEY,
                null, "https://user@api.dingtalk.com/token", null, null, null))
                .hasMessage("error.loginConnection.config.invalid");
        assertThatThrownBy(() -> new DingTalkConnectionConfiguration(APP_KEY,
                null, null, "https://api.dingtalk.com/users/me?redirect=http://evil", null, null))
                .hasMessage("error.loginConnection.config.invalid");
        assertThatThrownBy(() -> new DingTalkConnectionConfiguration(APP_KEY,
                null, null, null, "https://api.dingtalk.com/token#fragment", null))
                .hasMessage("error.loginConnection.config.invalid");
    }
}
