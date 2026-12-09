package com.iflytek.skillhub.dto;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrganizationDomainChallengeResponse(
        @Schema(requiredMode = REQUIRED) OrganizationDomainResponse claim,
        String recordName,
        String recordValue
) {
    @Override
    public String toString() {
        return "OrganizationDomainChallengeResponse[claim=" + claim + "]";
    }
}
