package com.iflytek.skillhub.auth.oauth;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.stereotype.Component;

/**
 * Routes the authorization-code token exchange to a {@link ProviderTokenResponseClient} when one
 * claims the registration, and to the standard Spring client otherwise.
 *
 * <p>Spring's {@code tokenEndpoint} accepts a single client, so per-provider exchange needs one
 * dispatcher rather than a branch inside the security configuration.
 */
@Component
public class DispatchingTokenResponseClient
        implements OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> {

    private final Map<String, ProviderTokenResponseClient> overrides;
    private final OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> delegate;

    @Autowired
    public DispatchingTokenResponseClient(List<ProviderTokenResponseClient> providerClients) {
        this(providerClients, OAuth2TokenResponseClients.standard());
    }

    DispatchingTokenResponseClient(
            List<ProviderTokenResponseClient> providerClients,
            OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> delegate
    ) {
        this.overrides = providerClients.stream()
                .collect(Collectors.toMap(ProviderTokenResponseClient::getProvider, Function.identity()));
        this.delegate = delegate;
    }

    @Override
    public OAuth2AccessTokenResponse getTokenResponse(OAuth2AuthorizationCodeGrantRequest request) {
        String registrationId = request.getClientRegistration().getRegistrationId();
        // Spring resolves the client from saved state, while its callback matcher accepts
        // every registration. Check the actual route before sending the code upstream.
        URI callback = URI.create(request.getAuthorizationExchange().getAuthorizationResponse().getRedirectUri());
        if (!callback.getRawPath().endsWith("/" + registrationId)) {
            throw new OAuth2AuthorizationException(new OAuth2Error("invalid_redirect_uri"));
        }
        ProviderTokenResponseClient override = overrides.get(registrationId);
        return (override != null ? override : delegate).getTokenResponse(request);
    }
}
