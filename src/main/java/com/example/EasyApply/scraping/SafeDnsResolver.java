package com.example.EasyApply.scraping;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * SSRF guard for the website crawler: user-supplied URLs (and every redirect) may only reach public internet
 * addresses. Loopback, private, link-local (cloud metadata), carrier-grade NAT, multicast, documentation and
 * other reserved ranges are refused, including IPv4 addresses embedded in IPv6 forms.
 *
 * <p>The connection is made to exactly the addresses checked here, so DNS rebinding can't slip through.
 */
public class SafeDnsResolver implements DnsResolver {

    private final DnsResolver delegate = SystemDefaultDnsResolver.INSTANCE;
    private final boolean allowPrivateNetworks;

    public SafeDnsResolver(boolean allowPrivateNetworks) {
        this.allowPrivateNetworks = allowPrivateNetworks;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] all = delegate.resolve(host);
        if (allowPrivateNetworks) {
            return all;
        }
        List<InetAddress> allowed = new ArrayList<>(all.length);
        for (InetAddress address : all) {
            if (!isBlocked(address)) {
                allowed.add(address);
            }
        }
        if (allowed.isEmpty()) {
            throw new UnknownHostException(host + " resolves to a non-public address");
        }
        return allowed.toArray(new InetAddress[0]);
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        return delegate.resolveCanonicalHostname(host);
    }

    public static boolean isBlocked(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
            return isBlockedV4(b, 0);
        }
        if (address instanceof Inet6Address) {
            int b0 = b[0] & 0xff;
            int b1 = b[1] & 0xff;
            if ((b0 & 0xfe) == 0xfc) {
                return true; // fc00::/7 unique local
            }
            if (b0 == 0xfe && (b1 & 0xc0) == 0x80) {
                return true; // fe80::/10 link local
            }
            if (b0 == 0xfe && (b1 & 0xc0) == 0xc0) {
                return true; // fec0::/10 deprecated site local
            }
            if (b0 == 0x20 && b1 == 0x01 && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8) {
                return true; // 2001:db8::/32 documentation
            }
            if (b0 == 0x20 && b1 == 0x01 && b[2] == 0 && b[3] == 0) {
                return true; // 2001::/32 Teredo
            }
            if (b0 == 0x20 && b1 == 0x02) {
                return isBlockedV4(b, 2); // 2002::/16 6to4 embeds an IPv4 address
            }
            boolean firstTenZero = true;
            for (int i = 0; i < 10; i++) {
                if (b[i] != 0) {
                    firstTenZero = false;
                    break;
                }
            }
            if (firstTenZero && (((b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) || (b[10] == 0 && b[11] == 0))) {
                return isBlockedV4(b, 12); // ::ffff:a.b.c.d mapped, ::a.b.c.d compatible
            }
            if (b0 == 0x00 && b1 == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b) {
                return isBlockedV4(b, 12); // 64:ff9b::/96 NAT64
            }
            return false;
        }
        return true;
    }

    private static boolean isBlockedV4(byte[] b, int offset) {
        int a0 = b[offset] & 0xff;
        int a1 = b[offset + 1] & 0xff;
        int a2 = b[offset + 2] & 0xff;
        return a0 == 0                                   // 0.0.0.0/8 "this network"
                || a0 == 10                              // 10/8 private
                || a0 == 127                             // loopback
                || (a0 == 100 && a1 >= 64 && a1 <= 127)  // 100.64/10 carrier-grade NAT
                || (a0 == 169 && a1 == 254)              // link local, cloud metadata
                || (a0 == 172 && a1 >= 16 && a1 <= 31)   // 172.16/12 private
                || (a0 == 192 && a1 == 168)              // 192.168/16 private
                || (a0 == 192 && a1 == 0 && a2 == 0)     // 192.0.0.0/24 IETF
                || (a0 == 192 && a1 == 0 && a2 == 2)     // TEST-NET-1
                || (a0 == 198 && (a1 == 18 || a1 == 19)) // benchmarking
                || (a0 == 198 && a1 == 51 && a2 == 100)  // TEST-NET-2
                || (a0 == 203 && a1 == 0 && a2 == 113)   // TEST-NET-3
                || a0 >= 224;                            // multicast, reserved, broadcast
    }
}
