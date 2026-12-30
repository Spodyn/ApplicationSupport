package com.unifiedsupportinbox;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Keeps connections to a server name typed by an administrator, or returned by a provider, out of the private
 * network. On a server shared by many companies that network holds the databases and other companies' environments.
 */
@Component
public class OutboundAddressPolicy {

    private final boolean allowPrivate;

    public OutboundAddressPolicy(@Value("${usi.outbound.allow-private-addresses:false}") boolean allowPrivate) {
        this.allowPrivate = allowPrivate;
    }

    /**
     * Call directly before connecting. The JVM keeps a successful answer for 30 seconds, so the connection that
     * follows uses the addresses checked here. A refused name is reported like an unknown one: the caller learns
     * nothing about the private network.
     */
    public void requireAllowed(String host) throws UnknownHostException {
        if (!allowPrivate) requirePublic(host, InetAddress.getAllByName(host));
    }

    public static void requirePublic(String host, InetAddress[] addresses) throws UnknownHostException {
        if (addresses.length == 0 || !Arrays.stream(addresses).allMatch(OutboundAddressPolicy::isPublic)) {
            throw new UnknownHostException(host + " has a non-public address");
        }
    }

    public static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        if (bytes.length == 4) {
            return first != 0 && first < 240
                    && !(first == 100 && (second & 0xc0) == 64)
                    && !(first == 192 && second == 0 && bytes[2] == 0)
                    && !(first == 198 && (second & 0xfe) == 18);
        }
        // Global unicast only: this leaves out unique local addresses and the NAT64 prefix that embeds IPv4.
        return (first & 0xe0) == 0x20 && !(first == 0x20 && second == 0x02);
    }
}
