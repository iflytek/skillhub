package com.iflytek.skillhub.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.auth.connection.gateway.GatewayAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.session.autoconfigure.SessionAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.session.MapSessionRepository;

class SamlSessionConfigurationTest {

    @Test
    void enabledSamlRejectsDefaultSessionCookieConfiguration() {
        context(Map.of("SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED", "true"))
                .run(result -> assertThat(result.getStartupFailure()).hasRootCauseMessage(
                        "Organization SAML requires server.servlet.session.cookie.secure=true (SESSION_COOKIE_SECURE=true)"));
    }

    @Test
    void enabledSamlRejectsAnInsecureEffectiveCookieEvenWhenTheEnvironmentAliasIsSecure() {
        context(Map.of("SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED", "true", "SESSION_COOKIE_SECURE", "true"))
                .withPropertyValues("server.servlet.session.cookie.secure=false")
                .run(result -> assertThat(result.getStartupFailure()).hasRootCauseMessage(
                        "Organization SAML requires server.servlet.session.cookie.secure=true (SESSION_COOKIE_SECURE=true)"));
    }

    @Test
    void enabledSamlAcceptsTheEnvironmentSettingAndSpringSessionWritesASecureCookie() {
        context(Map.of("SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED", "true", "SESSION_COOKIE_SECURE", "true"))
                // A mock servlet context is classified as a WAR deployment, where the container owns
                // cookie flags. Assert the properties the embedded server applies instead.
                .run(result -> {
                    var cookie = result.getBean(
                            org.springframework.boot.web.server.autoconfigure.ServerProperties.class)
                            .getServlet().getSession().getCookie();
                    assertThat(cookie.getSecure()).isTrue();
                    assertThat(cookie.getSameSite())
                            .isEqualTo(org.springframework.boot.web.server.Cookie.SameSite.LAX);
                });
    }

    @Test
    void disabledSamlPreservesTheDefaultSessionCookieConfiguration() {
        context(Map.of())
                .run(result -> {
                    var cookie = result.getBean(
                            org.springframework.boot.web.server.autoconfigure.ServerProperties.class)
                            .getServlet().getSession().getCookie();
                    assertThat(cookie.getSecure()).isFalse();
                    assertThat(cookie.getSameSite())
                            .isEqualTo(org.springframework.boot.web.server.Cookie.SameSite.LAX);
                });
    }

    @Test
    void gatewayAlsoRequiresSecureSessionCookiesWhenSamlIsDisabled() {
        context(Map.of("SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ENABLED", "true"))
                .run(result -> assertThat(result.getStartupFailure()).hasRootCauseMessage(
                        "Organization gateway requires SESSION_COOKIE_SECURE=true"));
    }

    private WebApplicationContextRunner context(Map<String, Object> variables) {
        return new WebApplicationContextRunner()
                .withInitializer(context -> {
                    var sources = context.getEnvironment().getPropertySources();
                    sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                    sources.addFirst(new SystemEnvironmentPropertySource("test-systemEnvironment", variables));
                    new ConfigDataApplicationContextInitializer().initialize(context);
                })
                .withUserConfiguration(SamlSessionConfiguration.class, SamlAccessProperties.class, GatewayAccessProperties.class)
                .withConfiguration(AutoConfigurations.of(SessionAutoConfiguration.class))
                .withBean(MapSessionRepository.class, () -> new MapSessionRepository(new ConcurrentHashMap<>()));
    }
}
