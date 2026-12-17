package com.iflytek.skillhub.dto;

public record LoginConnectionManagementResponse(boolean enabled, boolean ldapEnabled, boolean casEnabled,
                                                boolean samlEnabled, boolean dingtalkEnabled, boolean wecomEnabled, boolean gatewayEnabled) {
}
