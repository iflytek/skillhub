package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.SkillDiscoveryRequest;
import com.iflytek.skillhub.dto.SkillDiscoveryResponse;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.SkillDiscoveryAppService;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "skillhub.discovery.enabled", havingValue = "true")
public class SkillDiscoveryController extends BaseApiController {
    private final SkillDiscoveryAppService discovery;

    public SkillDiscoveryController(SkillDiscoveryAppService discovery, ApiResponseFactory responses) {
        super(responses);
        this.discovery = discovery;
    }

    @PostMapping("/api/v1/skills/discover")
    @RateLimit(category = "search", authenticated = 60, anonymous = 0)
    public ApiResponse<SkillDiscoveryResponse> discover(@RequestBody SkillDiscoveryRequest request,
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            Locale requestLocale) {
        return ok("response.success.read", discovery.discover(request, userId, roles, requestLocale));
    }
}
