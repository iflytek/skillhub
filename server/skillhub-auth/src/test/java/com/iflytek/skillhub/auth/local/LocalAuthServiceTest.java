package com.iflytek.skillhub.auth.local;

import com.iflytek.skillhub.auth.settings.LocalAuthSettings;
import com.iflytek.skillhub.auth.settings.LocalAuthSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;

import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.entity.Role;
import com.iflytek.skillhub.auth.entity.UserRoleBinding;
import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.domain.event.NamespaceEnrollmentIdentityEvent;
import com.iflytek.skillhub.domain.event.UserActivatedEvent;
import com.iflytek.skillhub.domain.namespace.GlobalNamespaceMembershipService;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.domain.user.UserStatus;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class LocalAuthServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-18T06:00:00Z"), ZoneOffset.UTC);

    @Mock
    private LocalCredentialRepository credentialRepository;

    @Mock
    private UserAccountRepository userAccountRepository;

    @Mock
    private UserRoleBindingRepository userRoleBindingRepository;

    @Mock
    private GlobalNamespaceMembershipService globalNamespaceMembershipService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private LocalAuthSettingsService authSettings;

    private LocalAuthService service;

    @BeforeEach
    void setUp() {
        service = new LocalAuthService(
            credentialRepository,
            userAccountRepository,
            userRoleBindingRepository,
            globalNamespaceMembershipService,
            new PasswordPolicyValidator(),
            passwordEncoder,
            CLOCK,
            eventPublisher,
            authSettings
        );
    }

    @Test
    void disabledPasswordLoginStopsAuthenticationBeforeCredentialLookup() {
        doThrow(new AuthFlowException(HttpStatus.FORBIDDEN, "error.auth.local.login.disabled"))
            .when(authSettings).requirePasswordLogin();

        assertThatThrownBy(() -> service.login("alice", "Abcd123!"))
            .isInstanceOf(AuthFlowException.class)
            .extracting("status").isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(credentialRepository);
    }

    @Test
    void disabledRegistrationStopsAccountCreation() {
        doThrow(new AuthFlowException(HttpStatus.FORBIDDEN, "error.auth.local.registration.disabled"))
            .when(authSettings).requireSelfRegistration();

        assertThatThrownBy(() -> service.register("alice", "Abcd123!", "alice@example.com"))
            .isInstanceOf(AuthFlowException.class)
            .extracting("status").isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(userAccountRepository, credentialRepository);
    }

    @Test
    void reauthenticationOptionsRequireAnEnabledLocalCredentialAndAUsableAccount() {
        given(authSettings.current()).willReturn(new LocalAuthSettings(1, true, false, 1, CLOCK.instant()));
        given(credentialRepository.existsByUserId("usr_1")).willReturn(true);
        given(userAccountRepository.findById("usr_1"))
                .willReturn(Optional.of(new UserAccount("usr_1", "Alice", null, null)));

        assertThat(service.canReauthenticate("usr_1")).isTrue();
        assertThat(service.canReauthenticate("oauth_only")).isFalse();

        given(authSettings.current()).willReturn(new LocalAuthSettings(1, false, false, 2, CLOCK.instant()));
        assertThat(service.canReauthenticate("usr_1")).isFalse();
    }

    @Test
    void reauthenticationLocksAccountThenCredentialAndClearsAttemptsWithoutBuildingAPrincipal() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "password-hash");
        credential.setFailedAttempts(3);
        given(userAccountRepository.findLockedFreshById("usr_1"))
                .willReturn(Optional.of(new UserAccount("usr_1", "Alice", null, null)));
        given(credentialRepository.findByUserIdForUpdate("usr_1")).willReturn(Optional.of(credential));
        given(passwordEncoder.matches("valid-input", "password-hash")).willReturn(true);

        service.reauthenticate("usr_1", "valid-input");

        var order = inOrder(userAccountRepository, credentialRepository);
        order.verify(userAccountRepository).findLockedFreshById("usr_1");
        order.verify(credentialRepository).findByUserIdForUpdate("usr_1");
        order.verify(credentialRepository).save(credential);
        assertThat(credential.getFailedAttempts()).isZero();
        assertThat(credential.getLockedUntil()).isNull();
        verifyNoInteractions(userRoleBindingRepository, eventPublisher, globalNamespaceMembershipService);
    }

    @Test
    void rejectedReauthenticationUsesTheLocalCredentialLockout() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "password-hash");
        credential.setFailedAttempts(4);
        given(userAccountRepository.findLockedFreshById("usr_1"))
                .willReturn(Optional.of(new UserAccount("usr_1", "Alice", null, null)));
        given(credentialRepository.findByUserIdForUpdate("usr_1")).willReturn(Optional.of(credential));

        assertThatThrownBy(() -> service.reauthenticate("usr_1", "incorrect"))
                .isInstanceOf(AuthFlowException.class)
                .extracting("status").isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(credential.getFailedAttempts()).isEqualTo(5);
        assertThat(credential.getLockedUntil()).isAfter(CLOCK.instant());
        verify(credentialRepository).save(credential);

        assertThatThrownBy(() -> service.reauthenticate("usr_1", "another-attempt"))
                .isInstanceOf(AuthFlowException.class)
                .extracting("status").isEqualTo(HttpStatus.LOCKED);
        verify(passwordEncoder, never()).matches(eq("another-attempt"), any());
    }

    @Test
    void reauthenticationAcceptsAnExistingValidMultibytePasswordOver72Bytes() {
        String password = "Ab1!" + "密".repeat(24);
        var passwordPolicy = new PasswordPolicyValidator();
        assertThat(password.getBytes(StandardCharsets.UTF_8).length)
                .isGreaterThan(PasswordPolicyValidator.MAX_BYTES);
        // New passwords are limited to the encoder's 72-byte window; legacy hashes still verify.
        assertThat(passwordPolicy.validate(password))
                .containsExactly("error.auth.local.password.tooLong");
        var bcrypt = new BCryptPasswordEncoder(4);
        var localAuth = new LocalAuthService(
                credentialRepository, userAccountRepository, userRoleBindingRepository, globalNamespaceMembershipService,
                passwordPolicy, bcrypt, CLOCK, eventPublisher, authSettings);
        // Generated by the previous release's Spring Security 6.2.2 BCrypt implementation.
        var credential = new LocalCredential("usr_1", "alice",
                "$2a$04$DCq7YPn5Rq63x1Lad4cll.j3EBGP9ouUlM5gZidzMIqANQgPMpdfu");
        credential.setFailedAttempts(2);
        given(userAccountRepository.findLockedFreshById("usr_1"))
                .willReturn(Optional.of(new UserAccount("usr_1", "Alice", null, null)));
        given(credentialRepository.findByUserIdForUpdate("usr_1")).willReturn(Optional.of(credential));

        localAuth.reauthenticate("usr_1", password);

        assertThat(credential.getFailedAttempts()).isZero();
        verify(credentialRepository).save(credential);
    }

    @Test
    void reauthenticationRejectsSystemAccountsBeforeCredentialRead() {
        given(userAccountRepository.findLockedFreshById("svc_1"))
                .willReturn(Optional.of(UserAccount.systemAccount("svc_1", "System", null, null)));

        assertThatThrownBy(() -> service.reauthenticate("svc_1", "password"))
                .isInstanceOf(AuthFlowException.class)
                .extracting("status").isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(credentialRepository, passwordEncoder);
    }

    @Test
    void disabledPasswordLoginStopsChangePasswordBeforeCredentialLookup() {
        doThrow(new AuthFlowException(HttpStatus.FORBIDDEN, "error.auth.local.login.disabled"))
            .when(authSettings).requirePasswordLogin();

        assertThatThrownBy(() -> service.changePassword("usr_1", "old", "Newpass123!"))
            .isInstanceOf(AuthFlowException.class)
            .extracting("status").isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(credentialRepository, passwordEncoder);
    }

    @Test
    void register_createsUserAndCredential() {
        given(credentialRepository.existsByUsernameIgnoreCase("alice")).willReturn(false);
        given(userAccountRepository.findByEmailIgnoreCase("alice@example.com")).willReturn(Optional.empty());
        given(passwordEncoder.encode("Abcd123!")).willReturn("encoded");
        given(userAccountRepository.save(any(UserAccount.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(userRoleBindingRepository.findByUserId(any())).willReturn(List.of());

        var principal = service.register("Alice", "Abcd123!", "alice@example.com");

        ArgumentCaptor<UserAccount> userCaptor = ArgumentCaptor.forClass(UserAccount.class);
        verify(userAccountRepository).save(userCaptor.capture());
        assertThat(userCaptor.getValue().getDisplayName()).isEqualTo("alice");
        assertThat(principal.displayName()).isEqualTo("alice");
        assertThat(principal.email()).isEqualTo("alice@example.com");
        assertThat(principal.platformRoles()).containsExactly("USER");
        verify(credentialRepository).save(any(LocalCredential.class));
        verify(globalNamespaceMembershipService).ensureMember(userCaptor.getValue().getId());
    }

    @Test
    void register_publishesActivationWithTheNormalizedUsername() {
        given(credentialRepository.existsByUsernameIgnoreCase("alice")).willReturn(false);
        given(userAccountRepository.findByEmailIgnoreCase("alice@example.com")).willReturn(Optional.empty());
        given(passwordEncoder.encode("Abcd123!")).willReturn("encoded");
        given(userAccountRepository.save(any(UserAccount.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(userRoleBindingRepository.findByUserId(any())).willReturn(List.of());

        var principal = service.register("Alice", "Abcd123!", "alice@example.com");

        ArgumentCaptor<UserActivatedEvent> eventCaptor = ArgumentCaptor.forClass(UserActivatedEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue().username()).isEqualTo("alice");
        assertThat(eventCaptor.getValue().email()).isEqualTo("alice@example.com");
        verify(eventPublisher).publishEvent(new NamespaceEnrollmentIdentityEvent.Activated(principal.userId()));
    }

    @Test
    void login_withValidPassword_resetsCounters() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        credential.setFailedAttempts(3);
        credential.setLockedUntil(Instant.now(CLOCK).minusSeconds(60));
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);
        Role role = mock(Role.class);
        given(role.getCode()).willReturn("USER_ADMIN");
        UserRoleBinding binding = new UserRoleBinding("usr_1", role);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));
        given(passwordEncoder.matches("Abcd123!", "encoded")).willReturn(true);
        given(userRoleBindingRepository.findByUserId("usr_1")).willReturn(List.of(binding));

        var principal = service.login("alice", "Abcd123!");

        assertThat(credential.getFailedAttempts()).isZero();
        assertThat(credential.getLockedUntil()).isNull();
        assertThat(principal.platformRoles()).containsExactly("USER_ADMIN");
    }

    @Test
    void login_withInvalidPassword_incrementsCounter() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));
        given(passwordEncoder.matches("bad", "encoded")).willReturn(false);

        assertThatThrownBy(() -> service.login("alice", "bad"))
            .isInstanceOf(AuthFlowException.class)
            .extracting("status")
            .isEqualTo(HttpStatus.UNAUTHORIZED);

        assertThat(credential.getFailedAttempts()).isEqualTo(1);
        verify(credentialRepository).save(credential);
    }

    @Test
    void login_afterMaxFailures_setsLockUsingInjectedClock() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        credential.setFailedAttempts(4);
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));
        given(passwordEncoder.matches("bad", "encoded")).willReturn(false);

        assertThatThrownBy(() -> service.login("alice", "bad"))
            .isInstanceOf(AuthFlowException.class)
            .extracting("status")
            .isEqualTo(HttpStatus.UNAUTHORIZED);

        assertThat(credential.getLockedUntil()).isEqualTo(Instant.now(CLOCK).plusSeconds(15 * 60));
    }

    @Test
    void login_whileLocked_reportsRemainingMinutesFromInjectedClock() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        credential.setLockedUntil(Instant.now(CLOCK).plusSeconds(5 * 60));
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service.login("alice", "Abcd123!"))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.local.locked");
    }

    @Test
    void login_withUnknownUsername_stillPerformsDummyPasswordCheck() {
        given(credentialRepository.findByUsernameIgnoreCase("ghost")).willReturn(Optional.empty());
        given(passwordEncoder.matches(eq("bad"), eq("$2a$12$8Q/2o2A0V.b18G2DutV4c.s5zZxH6MECM7tP8mYv6b6Q6x6o9v3vu")))
            .willReturn(false);

        assertThatThrownBy(() -> service.login("ghost", "bad"))
            .isInstanceOf(AuthFlowException.class)
            .extracting("status")
            .isEqualTo(HttpStatus.UNAUTHORIZED);

        verify(passwordEncoder).matches("bad", "$2a$12$8Q/2o2A0V.b18G2DutV4c.s5zZxH6MECM7tP8mYv6b6Q6x6o9v3vu");
        verify(userAccountRepository, never()).findById(any());
    }

    @Test
    void login_withDisabledAccount_fails() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);
        user.setStatus(UserStatus.DISABLED);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service.login("alice", "Abcd123!"))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.local.accountDisabled");
    }

    @Test
    void login_withPendingAccount_fails() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);
        user.setStatus(UserStatus.PENDING);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service.login("alice", "Abcd123!"))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.local.accountPending");
    }

    @Test
    void login_withMergedAccount_fails() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);
        user.setStatus(UserStatus.MERGED);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service.login("alice", "Abcd123!"))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.local.accountMerged");
    }

    @Test
    void login_withoutExplicitRoles_defaultsToUser() {
        LocalCredential credential = new LocalCredential("usr_1", "alice", "encoded");
        UserAccount user = new UserAccount("usr_1", "alice", "alice@example.com", null);

        given(credentialRepository.findByUsernameIgnoreCase("alice")).willReturn(Optional.of(credential));
        given(userAccountRepository.findById("usr_1")).willReturn(Optional.of(user));
        given(passwordEncoder.matches("Abcd123!", "encoded")).willReturn(true);
        given(userRoleBindingRepository.findByUserId("usr_1")).willReturn(List.of());

        var principal = service.login("alice", "Abcd123!");

        assertThat(principal.platformRoles()).containsExactly("USER");
    }

    @Test
    void changePassword_withoutLocalCredential_rejectsRequest() {
        given(credentialRepository.findByUserId("oauth-only")).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.changePassword("oauth-only", "old", "Newpass123!"))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("error.auth.local.notEnabled")
            .extracting("status")
            .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(passwordEncoder, never()).matches(any(), any());
        verify(credentialRepository, never()).save(any(LocalCredential.class));
    }

    @Test
    void register_rejectsInvalidEmailFormat() {
        given(credentialRepository.existsByUsernameIgnoreCase("alice")).willReturn(false);

        assertThatThrownBy(() -> service.register("Alice", "Abcd123!", "not-an-email"))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("validation.auth.local.email.invalid");
    }

    @Test
    void register_rejectsBlankEmail() {
        given(credentialRepository.existsByUsernameIgnoreCase("alice")).willReturn(false);

        assertThatThrownBy(() -> service.register("Alice", "Abcd123!", "   "))
            .isInstanceOf(AuthFlowException.class)
            .hasMessageContaining("validation.auth.local.email.notBlank");
    }
}
