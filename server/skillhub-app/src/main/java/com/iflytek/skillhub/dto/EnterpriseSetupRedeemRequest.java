package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotBlank;

public record EnterpriseSetupRedeemRequest(@NotBlank String token) {
}
