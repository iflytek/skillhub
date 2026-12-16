package com.iflytek.skillhub.config;

import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Record authenticated push outcomes after processing, outside the SCIM transaction and approval path. */
@Configuration
public class DirectoryReceiptConfig implements WebMvcConfigurer, HandlerInterceptor {
    private static final Logger LOG = LoggerFactory.getLogger(DirectoryReceiptConfig.class);
    private static final String RECEIVED = DirectoryReceiptConfig.class.getName();
    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");
    private final ObjectProvider<DirectoryReconciliationRepository> repository;

    public DirectoryReceiptConfig(ObjectProvider<DirectoryReconciliationRepository> repository) {
        this.repository = repository;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/organizations/*/directory-connections/*/scim/v2/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (WRITES.contains(request.getMethod()) && request.isUserInRole("SCIM_DIRECTORY")) {
            request.setAttribute(RECEIVED, Instant.now());
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (request.getAttribute(RECEIVED) instanceof Instant received
                && request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables
                && variables.get("organizationId") instanceof String organization
                && variables.get("connectionId") instanceof String connection) {
            try {
                repository.getObject().receive(new Scope(organization, connection), received,
                        ex == null ? response.getStatus() : 500);
            } catch (DataAccessException unavailable) {
                LOG.warn("SCIM receipt could not be recorded ({})", unavailable.getClass().getSimpleName());
            }
        }
    }
}
