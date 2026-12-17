package com.iflytek.skillhub.auth.connection.workplace;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkplaceProtocolClientTest {
    private static final String CALLBACK = "https://registry.example.test/api/v1/auth/enterprise/handle/callback";
    private static final WorkplaceConfiguration DING = new WorkplaceConfiguration(Workplace.DINGTALK, "corp", "appKey", CALLBACK);
    private static final WorkplaceConfiguration WECHAT = new WorkplaceConfiguration(Workplace.WECOM, "corp", "123", CALLBACK);

    @Test
    void exchangesAuthorizationAndChecksTheInternalMemberUsingIndependentAppCredentials() throws IOException {
        try (var vendor = new WorkplaceReferenceServer()) {
            var client = vendor.client();
            assertThat(client.authorize(DING, "state").toString()).startsWith("https://login.dingtalk.com/oauth2/auth?")
                    .contains("scope=openid%20corpid", "client_id=appKey", "corpId=corp", "prompt=consent", "state=state");
            assertThat(client.authenticate(DING, "fixture", "auth-code")).isEqualTo("unionEmployee");
            assertThat(vendor.call("/v1.0/oauth2/userAccessToken")).contains("POST", "authorization_code", "auth-code");
            assertThat(vendor.call("/topapi/user/getbyunionid")).isEqualTo("POST {\"unionid\":\"unionEmployee\"}");
            assertThat(vendor.call("/topapi/v2/user/get")).isEqualTo("POST {\"userid\":\"u\"}");
            assertThat(client.authorize(WECHAT, "state").toString()).startsWith("https://login.work.weixin.qq.com/wwlogin/sso/login?")
                    .contains("login_type=CorpApp", "appid=corp", "agentid=123", "state=state");
            assertThat(client.authenticate(WECHAT, "s+&", "code+&")).isEqualTo("internaluser");
            assertThat(vendor.call("/cgi-bin/gettoken")).isEqualTo("GET corpid=corp&corpsecret=s%2B%26");
            assertThat(vendor.call("/cgi-bin/auth/getuserinfo")).isEqualTo("GET access_token=" + "app&code=" + "code%2B%26");
            assertThat(vendor.call("/cgi-bin/user/get")).isEqualTo("GET access_token=app&userid=InternalUser");
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            /v1.0/oauth2/accessToken       | {"code":"denied","accessToken":"unexpected"}
            /v1.0/oauth2/userAccessToken   | {"accessToken":"user","corpId":"other"}
            /v1.0/oauth2/userAccessToken   | {"accessToken":"user"}
            /v1.0/contact/users/me         | {"openId":"guest"}
            /topapi/user/getbyunionid      | {"errcode":60121,"errmsg":"non-member"}
            /topapi/user/getbyunionid      | {"errcode":0,"result":{"userid":"u","contact_type":1}}
            /topapi/v2/user/get            | {"errcode":0,"result":{"userid":"u","unionid":"wrong","active":true}}
            /topapi/v2/user/get            | {"errcode":0,"result":{"userid":"u","unionid":"unionEmployee","active":false}}
            /cgi-bin/gettoken              | {"errcode":0,"access_token":"app","corpid":"other"}
            /cgi-bin/agent/get             | {"errcode":0,"agentid":999,"close":0}
            /cgi-bin/auth/getuserinfo      | {"errcode":0,"openid":"guest"}
            /cgi-bin/auth/getuserinfo      | {"errcode":0,"userid":""}
            /cgi-bin/auth/getuserinfo      | {"errcode":40029,"userid":"InternalUser"}
            /cgi-bin/user/get              | {"errcode":0,"userid":"wrong","status":1}
            /cgi-bin/user/get              | {"errcode":0,"userid":"InternalUser","status":2}
            /cgi-bin/user/get              | {"errcode":0,"userid":"InternalUser"}
            /cgi-bin/user/get              | invalid-json
            """)
    void rejectsUnverifiedMembersAndBusinessFailuresWithoutLeakingResponse(String path, String response) throws IOException {
        try (var vendor = new WorkplaceReferenceServer()) {
            var configuration = path.startsWith("/cgi-bin") ? WECHAT : DING;
            vendor.override(path, response);
            assertThatThrownBy(() -> vendor.client().authenticate(configuration, "private-key", "private-code"))
                    .isInstanceOf(WorkplaceProtocolClient.Failure.class).hasNoCause()
                    .hasMessageNotContaining("private-key").hasMessageNotContaining("private-code").hasMessageNotContaining(response);
        }
    }
}
