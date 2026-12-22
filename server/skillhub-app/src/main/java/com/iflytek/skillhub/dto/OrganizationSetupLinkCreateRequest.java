package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.Size;
import java.util.List;

public record OrganizationSetupLinkCreateRequest(
        List<String> scopes,
        @Size(max = 200) String recipientLabel,
        Integer expiresInDays
) {
}
