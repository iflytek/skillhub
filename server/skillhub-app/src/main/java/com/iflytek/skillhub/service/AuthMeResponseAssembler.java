package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.local.LocalCredentialRepository;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.settings.LocalAuthSettingsService;
import com.iflytek.skillhub.dto.AuthMeResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Builds the current-user API response with account capabilities derived from
 * authoritative backend state.
 */
@Service
public class AuthMeResponseAssembler {

    private final LocalCredentialRepository localCredentialRepository;
    private final LocalAuthSettingsService authSettings;
    private final boolean skillHandoverEnabled;

    public AuthMeResponseAssembler(LocalCredentialRepository localCredentialRepository,
                                   LocalAuthSettingsService authSettings,
                                   @Value("${skillhub.handover.enabled:false}") boolean skillHandoverEnabled) {
        this.localCredentialRepository = localCredentialRepository;
        this.authSettings = authSettings;
        this.skillHandoverEnabled = skillHandoverEnabled;
    }

    public AuthMeResponse from(PlatformPrincipal principal) {
        return AuthMeResponse.from(
                principal,
                authSettings.current().passwordLoginEnabled()
                        && localCredentialRepository.existsByUserId(principal.userId()),
                skillHandoverEnabled
        );
    }
}
