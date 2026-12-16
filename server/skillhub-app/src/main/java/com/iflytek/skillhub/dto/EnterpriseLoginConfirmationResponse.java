package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

public record EnterpriseLoginConfirmationResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String organizationName,
        @Schema(nullable = true) String accountName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean linking,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Protocol protocol,
        @JsonInclude(JsonInclude.Include.NON_NULL) String platformAccountName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String destination
) {
    public enum Protocol { OIDC, CAS, FEISHU, DINGTALK, WECOM, LDAP }
}
