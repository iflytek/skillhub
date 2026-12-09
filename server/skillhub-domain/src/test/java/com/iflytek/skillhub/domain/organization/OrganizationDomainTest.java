package com.iflytek.skillhub.domain.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class OrganizationDomainTest {
    private static final Instant ISSUED = Instant.parse("2026-07-16T09:00:00Z");
    private static final Instant EXPIRY = ISSUED.plus(Duration.ofHours(72));

    @ParameterizedTest
    @CsvSource({"ACME.Example.,acme.example", "bücher。example,xn--bcher-kva.example",
            "XN--BCHER-KVA.EXAMPLE.,xn--bcher-kva.example", "faß.example,xn--fa-hia.example",
            "dept.example.com,dept.example.com", "ab--cd.example,ab--cd.example"})
    void canonicalizesExactNames(String input, String expected) {
        assertThat(OrganizationDomain.normalize(input)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"localhost", "employee@example.com", "*.example.com", "127.0.0.1.", "127.1",
            "0x7f.0x1", "[2001:db8::1]", "abc..example", "example.com..", ".example.com", "_srv.example",
            "bad-.example", "-bad.example", "https://acme.example", "foo.example:443", "xn--.example"})
    void rejectsAddressesAndInvalidHostnames(String input) {
        assertThatThrownBy(() -> OrganizationDomain.normalize(input)).isInstanceOf(DomainBadRequestException.class)
                .hasMessage("error.organization.domain.invalid");
    }

    @Test
    void enforcesWireLimitsAfterIdnaConversionAndRootDotRemoval() {
        String label = "a".repeat(63);
        String longest = (label + ".").repeat(3) + "a".repeat(61);
        assertThat(OrganizationDomain.normalize(longest + ".")).isEqualTo(longest);
        assertThatThrownBy(() -> OrganizationDomain.normalize(longest + "a")).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> OrganizationDomain.normalize(label + "a.example")).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> OrganizationDomain.normalize("ü".repeat(60) + ".example"))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void issuanceMustLeaveRoomForTheTxtOwnerLabel() {
        String domain = ("a".repeat(63) + ".").repeat(3) + "b".repeat(38);
        var longest = OrganizationDomain.claim("org", domain, OrganizationDomainVerificationMethod.DNS_TXT,
                "digest", ISSUED);
        assertThat(longest.verificationRecordName()).isEqualTo("_skillhub-verification." + domain).hasSize(253);
        assertThatThrownBy(() -> OrganizationDomain.claim("org", domain + "c",
                OrganizationDomainVerificationMethod.DNS_TXT, "digest", ISSUED))
                .isInstanceOf(DomainBadRequestException.class).hasMessage("error.organization.domain.invalid");
    }

    @Test
    void expiresAtTheDeadlineAndNeedsExplicitRotation() {
        OrganizationDomain claim = claim();
        assertThat(claim.getChallengeExpiresAt()).isEqualTo(EXPIRY);
        assertThatThrownBy(() -> claim.verify(EXPIRY)).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.organization.domain.challenge.expired");
        assertThat(claim.getStatus()).isEqualTo(OrganizationDomainStatus.PENDING);
        assertThat(claim.getVerifiedAt()).isNull();
        claim.reissueChallenge(OrganizationDomainVerificationMethod.DNS_TXT, "replacement", EXPIRY);
        assertThat(claim.getChallengeExpiresAt()).isEqualTo(EXPIRY.plus(Duration.ofHours(72)));
        assertThat(claim.challengeDigest()).isEqualTo("replacement");
    }

    @Test
    void onlyVerifiedOwnershipCanBePublicAndReclaimStartsPrivate() {
        OrganizationDomain claim = claim();
        assertThatThrownBy(() -> claim.setDiscoveryEnabled(true, ISSUED)).isInstanceOf(DomainBadRequestException.class);
        Instant verified = EXPIRY.minusNanos(1);
        assertThat(claim.verify(verified)).isTrue();
        assertThat(claim.getVerifiedAt()).isEqualTo(verified);
        assertThat(claim.getChallengeExpiresAt()).isNull();
        assertThat(claim.challengeDigest()).isNull();
        assertThat(claim.isDiscoveryEnabled()).isFalse();
        assertThat(claim.setDiscoveryEnabled(true, EXPIRY)).isTrue();
        assertThat(claim.setDiscoveryEnabled(true, EXPIRY)).isFalse();
        assertThat(claim.verify(EXPIRY)).isFalse();
        assertThat(claim.isDiscoveryEnabled()).isTrue();
        assertThat(claim.disable(EXPIRY)).isTrue();
        assertThat(claim.isDiscoveryEnabled()).isFalse();
        assertThatThrownBy(() -> claim.verify(EXPIRY)).isInstanceOf(DomainBadRequestException.class);
        claim.reissueChallenge(OrganizationDomainVerificationMethod.DNS_TXT, "another", EXPIRY);
        assertThat(claim.getStatus()).isEqualTo(OrganizationDomainStatus.PENDING);
        assertThat(claim.getVerifiedAt()).isNull();
        assertThat(claim.isDiscoveryEnabled()).isFalse();
    }

    private static OrganizationDomain claim() {
        return OrganizationDomain.claim("org", "acme.example", OrganizationDomainVerificationMethod.DNS_TXT,
                "issued-digest", ISSUED);
    }
}
