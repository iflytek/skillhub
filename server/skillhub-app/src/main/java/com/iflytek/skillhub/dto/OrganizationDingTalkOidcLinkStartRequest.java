package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotBlank;

/** Starts proving ownership of the current account through its existing OIDC identity for DingTalk linking. */
public record OrganizationDingTalkOidcLinkStartRequest(@NotBlank String publicHandle) {}
