package com.pinpop.placeimage.application.port.out;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** Delivery-local information shared by the v2 worker and codec. */
public final class ScopedImageFetch {
    public static final int MAX_HOSTS = 64;
    public static final long BLOCKED = Long.MAX_VALUE;

    private ScopedImageFetch() {}

    public enum RetryKind { NONE, MISSING, INVALID, SECONDS, OVER_LIMIT }

    public record RetryAfter(RetryKind kind, int seconds) {
        public static final RetryAfter NONE = new RetryAfter(RetryKind.NONE, 0);

        public RetryAfter {
            if (kind == null || seconds < 0 || seconds > 60 || kind != RetryKind.SECONDS && seconds != 0)
                throw new IllegalArgumentException("invalid retry-after classification");
        }

        public int waitSeconds() {
            return switch (kind) {
                case NONE, MISSING, INVALID -> 2;
                case SECONDS -> Math.max(1, seconds);
                case OVER_LIMIT -> 61;
            };
        }
    }

    public record Outcome(Integer status, RetryAfter retryAfter, String hostToken, int requests, boolean deferred) {
        public Outcome {
            if (retryAfter == null || !validToken(hostToken) || requests < 0 || requests > 4
                || deferred != (status == null) || deferred && requests == 4
                || status != null && (status < 100 || status > 999 || status == 200 || requests == 0)
                || (status != null && status == 429) != (retryAfter.kind() != RetryKind.NONE))
                throw new IllegalArgumentException("invalid image download outcome");
        }

        @Override public String toString() { return "ScopedImageFetchOutcome[redacted]"; }
    }

    public static String hostToken(URI uri) {
        if (uri == null || uri.getHost() == null) return null;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        host = canonicalLiteral(host);
        if (host == null) return null;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(host.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static String canonicalLiteral(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            if (host.contains("%")) return null;
            try { return InetAddress.getByName(host).getHostAddress(); }
            catch (UnknownHostException invalid) { return null; }
        }
        if (!host.matches("[0-9.]+")) return host;
        String[] parts = host.split("\\.", -1);
        if (parts.length > 4) return null;
        long address = 0;
        try {
            for (int i = 0; i < parts.length - 1; i++) {
                int octet = Integer.parseInt(parts[i]);
                if (octet > 255) return null;
                address = address << 8 | octet;
            }
            int remainingBits = 8 * (5 - parts.length);
            long last = Long.parseLong(parts[parts.length - 1]);
            if (last >= (1L << remainingBits)) return null;
            address = address << remainingBits | last;
        } catch (NumberFormatException invalid) {
            return null;
        }
        return (address >>> 24) + "." + (address >>> 16 & 255) + "." + (address >>> 8 & 255) + "." + (address & 255);
    }

    public static boolean validToken(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }
}
