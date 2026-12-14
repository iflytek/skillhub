package com.iflytek.skillhub.compat;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Serves well-known compatibility metadata used by external clients to discover the API base.
 */
@RestController
public class WellKnownController {

    private final boolean discoveryEnabled;

    public WellKnownController(@Value("${skillhub.discovery.enabled:false}") boolean discoveryEnabled) {
        this.discoveryEnabled = discoveryEnabled;
    }

    @GetMapping("/.well-known/clawhub.json")
    public Map<String, Object> clawhubConfig(HttpServletRequest request) {
        // Honor the deployment sub-path so CLI clients discover /<prefix>/api/v1 instead of
        // the domain-root /api/v1. With forward-headers-strategy=framework, an upstream
        // X-Forwarded-Prefix is reflected into the request context path.
        String contextPath = request.getContextPath();
        String prefix = (contextPath == null) ? "" : contextPath;
        List<String> capabilities = new ArrayList<>(List.of("skill-suite-v1", "skill-exact-addressing-v1"));
        if (discoveryEnabled) {
            capabilities.add("skill-discovery-v1");
        }
        return Map.of(
                "apiBase", prefix + "/api/v1",
                "capabilities", capabilities
        );
    }
}
