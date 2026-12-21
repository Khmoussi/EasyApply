package com.example.EasyApply.scraping;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SafeDnsResolverTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.169.254",
            "100.64.0.1", "0.0.0.0", "224.0.0.1", "255.255.255.255", "192.0.2.1", "198.18.0.1",
            "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "::ffff:127.0.0.1", "::ffff:10.0.0.1",
            "2002:a9fe:a9fe::1", "64:ff9b::a9fe:a9fe", "2001:db8::1"
    })
    void blocksInternalAndReservedAddresses(String ip) throws Exception {
        assertThat(SafeDnsResolver.isBlocked(InetAddress.getByName(ip))).as(ip).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "1.1.1.1", "172.32.0.1", "100.128.0.1", "2606:4700:4700::1111"})
    void allowsPublicAddresses(String ip) throws Exception {
        assertThat(SafeDnsResolver.isBlocked(InetAddress.getByName(ip))).as(ip).isFalse();
    }

    @Test
    void refusesHostsThatOnlyResolveToInternalAddresses() throws Exception {
        assertThatThrownBy(() -> new SafeDnsResolver(false).resolve("localhost"))
                .isInstanceOf(UnknownHostException.class);
        assertThat(new SafeDnsResolver(true).resolve("localhost")).isNotEmpty();
    }
}
