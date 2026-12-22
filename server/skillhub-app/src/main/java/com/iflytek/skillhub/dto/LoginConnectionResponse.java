package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.auth.connection.gateway.GatewayConnectionConfiguration;
import java.time.Instant;

public record LoginConnectionResponse(
        String id,
        String displayName,
        String status,
        String activeRevisionId,
        String lastTestedRevisionId,
        LoginConnectionRevisionResponse activeRevision,
        LoginConnectionRevisionResponse latestRevision,
        LoginConnectionHealthResponse health,
        Instant createdAt,
        Instant updatedAt,
        String protocol,
        String casCallbackUrl,
        String dingtalkCallbackUrl,
        String samlSpEntityId,
        String samlAcsUrl,
        String wecomCallbackUrl,
        String gatewayCallbackUrl,
        String oidcCallbackUrl
) {
    public record LoginConnectionRevisionResponse(
            String id,
            long revision,
            String issuer,
            String clientId,
            boolean secretConfigured,
            Instant createdAt,
            LdapLoginConnectionRequest.Settings ldapConfiguration,
            CasLoginConnectionRequest.Settings casConfiguration,
            SamlLoginConnection.Settings samlConfiguration,
            FeishuLoginConnectionRequest.Settings feishuConfiguration,
            DingTalkLoginConnectionRequest.Settings dingtalkConfiguration,
            WorkplaceLoginConnectionRequest.Settings wecomConfiguration,
            GatewayConnectionConfiguration gatewayConfiguration,
            LoginConnectionTestResponse ldapConnectionCheck,
            LoginConnectionTestResponse ldapEmployeeCheck,
            Instant lastSuccessfulLoginAt
    ) {
    }

    public record LoginConnectionHealthResponse(String status, String failureReason, Instant checkedAt,
                                                 String maskedSubject, String requestId) {
    }
}
