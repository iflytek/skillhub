package com.iflytek.skillhub.dto;

public record LoginConnectionManagementResponse(boolean enabled, boolean ldapEnabled, boolean casEnabled, boolean samlEnabled) {
}
