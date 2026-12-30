package com.unifiedsupportinbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OutboundAddressPolicyTests {

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0", "0.1.2.3", "10.1.2.3", "100.64.0.1", "127.0.0.1", "169.254.169.254", "172.18.0.4",
            "192.0.0.8", "192.168.1.1", "198.18.0.1", "224.0.0.1", "255.255.255.255", "::", "::1", "fc00::1", "fe80::1",
            "ff02::1", "64:ff9b::a00:1", "::ffff:10.0.0.1", "2002:a00:1::"})
    void refusesAddressesOutsideThePublicInternet(String address) throws Exception {
        assertThat(OutboundAddressPolicy.isPublic(InetAddress.getByName(address))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "172.32.0.1", "100.128.0.1", "192.0.2.1", "2606:4700::1111"})
    void acceptsPublicAddresses(String address) throws Exception {
        assertThat(OutboundAddressPolicy.isPublic(InetAddress.getByName(address))).isTrue();
    }

    @Test
    void oneProtectedAddressAmongPublicOnesIsEnoughToRefuse() throws Exception {
        InetAddress[] mixed = {InetAddress.getByName("8.8.8.8"), InetAddress.getByName("10.0.0.1")};
        assertThatThrownBy(() -> OutboundAddressPolicy.requirePublic("mail.example.test", mixed)).isInstanceOf(UnknownHostException.class);
    }

    @Test
    void onlyAnExplicitSettingOpensThePrivateNetwork() {
        assertThatThrownBy(() -> new OutboundAddressPolicy(false).requireAllowed("localhost")).isInstanceOf(UnknownHostException.class);
        assertThatCode(() -> new OutboundAddressPolicy(true).requireAllowed("localhost")).doesNotThrowAnyException();
    }
}
