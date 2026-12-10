package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Provide exactly one selector: the organization short name or the domain from a work email address.")
public record EnterpriseLoginDiscoveryRequest(
        String identifier,
        String emailDomain,
        String returnTo
) {
}
