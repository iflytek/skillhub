package com.iflytek.skillhub.config;

import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ServerProperties.class)
class SamlSessionConfiguration {

    SamlSessionConfiguration(SamlAccessProperties saml, ServerProperties server) {
        if (saml.isEnabled() && !Boolean.TRUE.equals(server.getServlet().getSession().getCookie().getSecure())) {
            throw new IllegalStateException("Organization SAML requires server.servlet.session.cookie.secure=true (SESSION_COOKIE_SECURE=true)");
        }
    }
}
