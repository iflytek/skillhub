package com.iflytek.skillhub.auth.federation.association;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class IdentityAssociationModelTest {

    private static final Instant NOW = Instant.parse("2026-09-08T09:00:00Z");

    @Test
    void persistenceModelsPreserveTheOpaqueCaseSensitiveSubjectExactly() {
        ExternalIdentityCoordinate coordinate = new ExternalIdentityCoordinate(
                Optional.of("organization-1"),
                "connection-1",
                URI.create("https://identity.example.com"),
                new SubjectRef(new SubjectType("oidc-sub"), " Employee-42 ")
        );

        ExternalIdentity identity = ExternalIdentity.bind(coordinate, "user-1", NOW);
        PreProvisionedLoginSubject claim = PreProvisionedLoginSubject.claim(
                "organization-1",
                "membership-1",
                coordinate,
                NOW
        );

        assertThat(identity.coordinate()).isEqualTo(coordinate);
        assertThat(claim.coordinate()).isEqualTo(coordinate);
    }

    @Test
    void recordsTheFirstAuthenticationForAnImportedBindingAndKeepsTheLatestTime() {
        var coordinate = new ExternalIdentityCoordinate(Optional.of("org"), "connection",
                URI.create("https://idp.example"), new SubjectRef(SubjectType.OIDC, "employee-42"));
        var identity = ExternalIdentity.bind(coordinate, "user-1", NOW);
        ReflectionTestUtils.setField(identity, "lastAuthenticatedAt", null);

        var firstLogin = NOW.plusSeconds(10);
        identity.recordAuthentication(firstLogin);
        assertThat(identity.getLastAuthenticatedAt()).isEqualTo(firstLogin);
        assertThat(identity.getUpdatedAt()).isEqualTo(firstLogin);

        identity.recordAuthentication(NOW);
        assertThat(identity.getLastAuthenticatedAt()).isEqualTo(firstLogin);
        assertThat(identity.getUpdatedAt()).isEqualTo(firstLogin);

        var nextLogin = firstLogin.plusSeconds(1);
        identity.recordAuthentication(nextLogin);
        assertThat(identity.getLastAuthenticatedAt()).isEqualTo(nextLogin);
        assertThat(identity.getUpdatedAt()).isEqualTo(nextLogin);
    }

    @Test
    void revocationIsTerminalAndIdempotent() {
        ExternalIdentityCoordinate coordinate = new ExternalIdentityCoordinate(
                Optional.of("organization-1"),
                "connection-1",
                URI.create("https://identity.example.com"),
                new SubjectRef(new SubjectType("oidc-sub"), "employee-42")
        );
        PreProvisionedLoginSubject claim = PreProvisionedLoginSubject.claim(
                "organization-1",
                "membership-1",
                coordinate,
                NOW
        );

        claim.revoke(NOW.plusSeconds(1));
        claim.revoke(NOW.plusSeconds(2));

        assertThat(claim.isActive()).isFalse();
        assertThat(claim.getRevokedAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(claim.getUpdatedAt()).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    void consumingADirectoryClaimPreventsLaterRevocationOrReuse() {
        var coordinate = new ExternalIdentityCoordinate(Optional.of("org"), "connection", URI.create("https://idp.example"),
                new SubjectRef(SubjectType.OIDC, " Member "));
        var claim = PreProvisionedLoginSubject.directoryFirstLogin("org", "member", coordinate, NOW);
        claim.consume(NOW.plusSeconds(1));

        assertThat(claim.isActive()).isFalse();
        assertThat(claim.isConsumed()).isTrue();
        org.assertj.core.api.Assertions.assertThatIllegalStateException().isThrownBy(() -> claim.revoke(NOW.plusSeconds(2)));
        assertThat(claim.getRevokedAt()).isNull();
    }
}
