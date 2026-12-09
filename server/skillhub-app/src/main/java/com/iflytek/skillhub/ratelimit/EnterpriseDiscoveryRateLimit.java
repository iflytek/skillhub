package com.iflytek.skillhub.ratelimit;

import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.config.RateLimitProperties;
import com.iflytek.skillhub.metrics.SkillHubMetrics;
import io.netty.util.NetUtil;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

@Component
public class EnterpriseDiscoveryRateLimit {
    private static final String CATEGORY = "enterprise-discovery";
    private final RateLimiter limiter;
    private final RateLimitProperties properties;
    private final SkillHubMetrics metrics;
    private final List<IpAddressMatcher> trustedProxies;

    public EnterpriseDiscoveryRateLimit(RateLimiter limiter, RateLimitProperties properties, SkillHubMetrics metrics) {
        this.limiter = limiter;
        this.properties = properties;
        this.metrics = metrics;
        this.trustedProxies = properties.getTrustedProxies().stream().map(IpAddressMatcher::new).toList();
    }

    public void check(HttpServletRequest request, HttpServletResponse response) {
        if (!properties.isEnabled()) return;
        int window = properties.windowSecondsFor(CATEGORY, 60);
        int limit = properties.anonymousFor(CATEGORY, 20);
        if (!limiter.tryAcquire("ratelimit:" + CATEGORY + ":ip:" + clientAddress(request), limit, window)) {
            metrics.incrementRateLimitExceeded(CATEGORY);
            response.setIntHeader(HttpHeaders.RETRY_AFTER, window);
            throw new AuthFlowException(HttpStatus.TOO_MANY_REQUESTS, "error.rateLimit.exceeded");
        }
    }

    private String clientAddress(HttpServletRequest request) {
        // Spring's ForwardedHeaderFilter can override getRemoteAddr(). Check the transport peer first.
        ServletRequest transport = request;
        while (transport instanceof ServletRequestWrapper wrapper) transport = wrapper.getRequest();
        String peer = transport.getRemoteAddr();
        if (trustedProxies.stream().noneMatch(proxy -> proxy.matches(peer))) return peer;

        // Configured ingress must overwrite X-Real-IP. Ignore chains, hostnames and zone identifiers.
        String address = request.getHeader("X-Real-IP");
        if (address == null || address.length() > 45 || address.contains("%")) return peer;
        byte[] ip = NetUtil.createByteArrayFromIpAddressString(address);
        return ip == null ? peer : NetUtil.bytesToIpAddress(ip);
    }
}
