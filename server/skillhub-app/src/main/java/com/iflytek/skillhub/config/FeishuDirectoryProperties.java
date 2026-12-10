package com.iflytek.skillhub.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Single-organization pilot configuration. The application secret stays in runtime configuration. */
@ConfigurationProperties(prefix = "skillhub.identity.feishu-directory")
public class FeishuDirectoryProperties {
    private boolean enabled;
    private String organizationId = "";
    private String appId = "";
    private String appSecret = "";

    public boolean allows(String organization) {
        return enabled && organization.equals(organizationId) && !appId.isBlank() && !appSecret.isBlank();
    }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public void setOrganizationId(String organizationId) { this.organizationId = organizationId.strip(); }
    public String getAppId() { return appId; }
    public void setAppId(String appId) { this.appId = appId.strip(); }
    public String getAppSecret() { return appSecret; }
    public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
}
