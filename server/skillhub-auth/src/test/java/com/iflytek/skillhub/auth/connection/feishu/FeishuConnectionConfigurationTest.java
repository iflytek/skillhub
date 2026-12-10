package com.iflytek.skillhub.auth.connection.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.util.List;
import org.junit.jupiter.api.Test;

class FeishuConnectionConfigurationTest {

    @Test
    void defaultsResolveToTheFeishuCloudEndpoints() {
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(), null, null, null);

        assertThat(configuration.resolvedAuthorizeUri()).isEqualTo(FeishuConnectionConfiguration.DEFAULT_AUTHORIZE_URI);
        assertThat(configuration.resolvedTokenUri()).isEqualTo(FeishuConnectionConfiguration.DEFAULT_TOKEN_URI);
        assertThat(configuration.resolvedUserInfoUri()).isEqualTo(FeishuConnectionConfiguration.DEFAULT_USER_INFO_URI);
        assertThat(configuration.allowsTenant("any-tenant")).isTrue();
    }

    @Test
    void tenantAllowlistIsCaseInsensitiveAndRejectsUnknownTenants() {
        var configuration = new FeishuConnectionConfiguration(
                "cli_ab832b52a9389c17", List.of("tk_prod"), null, null, null);

        assertThat(configuration.allowsTenant("TK_PROD")).isTrue();
        assertThat(configuration.allowsTenant("tk_other")).isFalse();
        assertThat(configuration.allowsTenant(null)).isFalse();
    }

    @Test
    void loopbackEndpointsMayUseHttpForTheLocalReferenceService() {
        var configuration = new FeishuConnectionConfiguration(
                "cli_ab832b52a9389c17", List.of(),
                "http://127.0.0.1:19000/authorize",
                "http://127.0.0.1:19000/token",
                "http://127.0.0.1:19000/userinfo");

        assertThat(configuration.resolvedTokenUri()).startsWith("http://127.0.0.1");
    }

    @Test
    void externalEndpointsMustUseHttps() {
        assertThatThrownBy(() -> new FeishuConnectionConfiguration(
                "cli_ab832b52a9389c17", List.of(), "http://open.feishu.cn/authorize", null, null))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.loginConnection.config.invalid");
    }

    @Test
    void rejectsUnsafeEndpointShapes() {
        assertThatThrownBy(() -> new FeishuConnectionConfiguration(
                "cli_ab832b52a9389c17", List.of(), "https://user:pass@open.feishu.cn/authorize", null, null))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> new FeishuConnectionConfiguration(
                "cli_ab832b52a9389c17", List.of(), "https://open.feishu.cn/authorize#fragment", null, null))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void rejectsMalformedAppIdAndTenantKeys() {
        assertThatThrownBy(() -> new FeishuConnectionConfiguration("app", List.of(), null, null, null))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> new FeishuConnectionConfiguration(
                "cli_ab832b52a9389c17", List.of("bad tenant"), null, null, null))
                .isInstanceOf(DomainBadRequestException.class);
    }
}
