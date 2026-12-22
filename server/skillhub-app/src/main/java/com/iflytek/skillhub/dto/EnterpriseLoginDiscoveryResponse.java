package com.iflytek.skillhub.dto;

import java.util.List;

public record EnterpriseLoginDiscoveryResponse(
        List<AuthMethodResponse> publicMethods,
        List<OrganizationLoginOptions> organizations
) {
    public EnterpriseLoginDiscoveryResponse {
        publicMethods = List.copyOf(publicMethods);
        organizations = List.copyOf(organizations);
    }

    public record OrganizationLoginOptions(
            String slug,
            String displayName,
            List<LoginOption> loginOptions,
            String loginPolicyState
    ) {
        public OrganizationLoginOptions {
            loginOptions = List.copyOf(loginOptions);
        }

        public OrganizationLoginOptions(String slug, String displayName, List<LoginOption> loginOptions) {
            this(slug, displayName, loginOptions, "OPTIONAL");
        }
    }

    public record LoginOption(String displayName, String actionUrl, Protocol protocol) {
        public enum Protocol { OIDC, LDAP, CAS, SAML, FEISHU, DINGTALK, WECOM, GATEWAY }
    }
}
