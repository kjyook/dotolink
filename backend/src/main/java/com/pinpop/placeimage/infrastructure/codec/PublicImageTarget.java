package com.pinpop.placeimage.infrastructure.codec;

import java.net.*;
import java.io.IOException;

/** Fail closed for special-use address space. The approved addresses are used by the connection itself. */
public final class PublicImageTarget {
    private PublicImageTarget() { }
    public static void validate(URI uri) throws IOException {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
                || uri.getHost() == null || uri.getHost().contains("%") || uri.getPort() == 0 || uri.getPort() > 65535
                || uri.toString().length() > 16384) throw new IOException("INVALID_TARGET");
        String host = uri.getHost();
        // Apache can bypass its DNS resolver for numeric literals, so validate those before dispatch too.
        if (host.contains(":")) check(InetAddress.getByName(host));
        else if (host.matches("[0-9.]+")) check(InetAddress.getByName(host));
    }
    public static InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        if (addresses.length == 0) throw new UnknownHostException("DNS");
        for (InetAddress address : addresses) {
            try { check(address); } catch (IOException rejected) { throw new UnknownHostException("INVALID_TARGET"); }
        }
        return addresses;
    }
    public static void check(InetAddress address) throws IOException {
        byte[] b = address.getAddress();
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) throw new IOException("INVALID_TARGET");
        int a = b[0] & 255, c = b[1] & 255;
        if (b.length == 4) {
            if (a == 0 || a == 10 || a == 127 || a >= 224 || a == 100 && c >= 64 && c <= 127
                    || a == 169 && c == 254 || a == 172 && c >= 16 && c <= 31
                    || a == 192 && (c == 168 || c == 0 || c == 2) || a == 198 && (c == 18 || c == 19 || c == 51 && (b[2] & 255) == 100)
                    || a == 203 && c == 0 && (b[2] & 255) == 113) throw new IOException("INVALID_TARGET");
        } else if (b.length != 16 || (a & 224) != 32
                || a == 32 && c == 1 && ((b[2] & 255) < 2 || (b[2] & 255) == 13 && (b[3] & 255) == 184)
                || a == 32 && c == 2) throw new IOException("INVALID_TARGET");
    }
}
