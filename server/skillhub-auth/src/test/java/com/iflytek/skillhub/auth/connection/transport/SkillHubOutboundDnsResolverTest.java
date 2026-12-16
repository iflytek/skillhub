package com.iflytek.skillhub.auth.connection.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SkillHubOutboundDnsResolverTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "0.0.0.0", "169.254.169.254", "100.64.0.1",
            "192.0.2.1", "198.18.1.1", "224.0.0.1", "240.0.0.1",
            "fe80::1", "ff02::1", "2001:db8::1", "2002::1", "fd00:ec2::254"
    })
    void neverPermitsReservedAddresses(String value) throws Exception {
        var address = InetAddress.getByName(value);

        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), false).isAllowed(address, false)).isFalse();
        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), true).isAllowed(address, true)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.1.2.3", "172.31.1.5", "192.168.1.2", "fd01::1"})
    void requiresAnExplicitApprovedHostForPrivateAddresses(String value) throws Exception {
        var address = InetAddress.getByName(value);

        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), false).isAllowed(address, false)).isFalse();
        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), true).isAllowed(address, true)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.1.1.1", "2606:4700::1"})
    void permitsPublicAddressesWithoutAConfigOverride(String value) throws Exception {
        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), false)
                .isAllowed(InetAddress.getByName(value), false)).isTrue();
    }

    @Test
    void loopbackStaysOptInForConfiguredTransports() throws Exception {
        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), false)
                .isAllowed(InetAddress.getByName("127.0.0.1"), false)).isFalse();
        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), true)
                .isAllowed(InetAddress.getByName("127.0.0.1"), false)).isFalse();
        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of(), true)
                .isAllowed(InetAddress.getByName("127.0.0.1"), true)).isTrue();
    }

    @Test
    void resolveRequiresLoopbackHostToBeAllowlisted() throws Exception {
        assertThatThrownBy(() -> new SkillHubOutboundDnsResolver(java.util.Set.of(), true).resolve("localhost"))
                .isInstanceOf(SkillHubOutboundDnsResolver.BlockedAddressException.class);
        assertThat(new SkillHubOutboundDnsResolver(java.util.Set.of("localhost"), true)
                .resolve("localhost")).isNotEmpty();
    }
}
