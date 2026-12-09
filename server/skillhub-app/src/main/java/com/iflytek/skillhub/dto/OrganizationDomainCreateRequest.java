package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record OrganizationDomainCreateRequest(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String domain) {}
