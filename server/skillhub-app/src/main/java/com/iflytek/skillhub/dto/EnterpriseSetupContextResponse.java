package com.iflytek.skillhub.dto;

import java.time.Instant;
import java.util.List;

public record EnterpriseSetupContextResponse(
        String organizationId,
        String organizationSlug,
        String organizationName,
        List<String> scopes,
        Instant expiresAt,
        OrganizationOnboardingOverviewResponse overview
) {
}
