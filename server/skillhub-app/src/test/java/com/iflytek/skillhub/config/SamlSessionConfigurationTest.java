package com.iflytek.skillhub.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.session.SessionAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.MapSessionRepository;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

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
                .run(result -> assertThat(writeSessionCookie(result.getBean(DefaultCookieSerializer.class)))
                        .contains("; Secure", "; SameSite=Lax"));
    }

    @Test
    void disabledSamlPreservesTheDefaultSessionCookieConfiguration() {
        context(Map.of())
                .run(result -> assertThat(writeSessionCookie(result.getBean(DefaultCookieSerializer.class)))
                        .contains("; SameSite=Lax")
                        .doesNotContain("; Secure"));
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
                .withUserConfiguration(SamlSessionConfiguration.class, SamlAccessProperties.class)
                .withConfiguration(AutoConfigurations.of(SessionAutoConfiguration.class))
                .withBean(MapSessionRepository.class, () -> new MapSessionRepository(new ConcurrentHashMap<>()));
    }

    private String writeSessionCookie(DefaultCookieSerializer serializer) {
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        serializer.writeCookieValue(new CookieSerializer.CookieValue(request, response, "session-id"));
        return response.getHeader(HttpHeaders.SET_COOKIE);
    }
}
