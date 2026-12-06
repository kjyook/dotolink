package com.pinpop.placeidentity.application.port.in;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/** Deterministic identity of a verified Naver place tuple. */
public final class NaverPublicPlaceIdentity {
    public static final String SCHEME = "NAVER_LOCAL_PUBLIC_V1";
    public static final String KEY_VERSION = "naver-local-place.v1";
    public static final UUID NAMESPACE = UUID.fromString("a9c53fc7-cf96-5c1e-acfb-09c59f213909");
    public enum AddressKind { ROAD, LOT }
    public record PublicPlaceId(UUID value) {
        public PublicPlaceId {
            if (value == null || value.version() != 5 || value.variant() != 2) throw invalid();
        }
        @Override public String toString() { return "PublicPlaceId[redacted]"; }
    }
    public record OwnerBindingId(UUID value) {
        public OwnerBindingId { NeutralPlaceContracts.uuidV4(value); }
        @Override public String toString() { return "OwnerBindingId[redacted]"; }
    }
    public record Tuple(String title, AddressKind addressKind, String fullAddress) {
        public Tuple {
            title = normalize(title);
            Objects.requireNonNull(addressKind);
            fullAddress = normalize(fullAddress);
        }
        public String canonicalName() {
            return "[" + quote(KEY_VERSION) + "," + quote(title) + "," + quote(addressKind.name()) + "," + quote(fullAddress) + "]";
        }
        public PublicPlaceId publicId() { return new PublicPlaceId(uuid5(NAMESPACE, canonicalName())); }
        public String digest() { return HexFormat.of().formatHex(hash("SHA-256", canonicalName().getBytes(StandardCharsets.UTF_8))); }
        @Override public String toString() { return "NaverLocalIdentityTuple[redacted]"; }
    }
    private NaverPublicPlaceIdentity() { }

    /** Inputs have already had provider markup removed and entities decoded exactly once. */
    public static Tuple fromProjection(String title, String roadAddress, String lotAddress) {
        String road = optional(roadAddress);
        return road != null ? new Tuple(title, AddressKind.ROAD, road)
                : new Tuple(title, AddressKind.LOT, normalize(lotAddress));
    }
    public static String normalize(String input) {
        String value = optional(input);
        if (value == null) throw invalid();
        return value;
    }
    /** Only two provider POIs can contradict the same Local tuple; missing/geocoded pairs do not prove a conflict. */
    public static boolean poiConflict(BigDecimal oldLongitude, BigDecimal oldLatitude, String oldKind,
            BigDecimal newLongitude, BigDecimal newLatitude, String newKind) {
        if (!"NAVER_POI".equals(oldKind) || !"NAVER_POI".equals(newKind)
                || oldLongitude == null || oldLatitude == null || newLongitude == null || newLatitude == null) return false;
        double first = Math.toRadians(oldLatitude.doubleValue()), second = Math.toRadians(newLatitude.doubleValue());
        double dlat = second - first, dlng = Math.toRadians(newLongitude.subtract(oldLongitude).doubleValue());
        double hav = Math.pow(Math.sin(dlat / 2), 2) + Math.cos(first) * Math.cos(second) * Math.pow(Math.sin(dlng / 2), 2);
        return 6371008.8 * 2 * Math.asin(Math.min(1, Math.sqrt(hav))) > 30;
    }
    private static String optional(String input) {
        if (input == null) return null;
        String value = Normalizer.normalize(input, Normalizer.Form.NFC);
        var result = new StringBuilder();
        boolean space = false;
        for (int offset = 0; offset < value.length();) {
            char first = value.charAt(offset);
            if (Character.isLowSurrogate(first) || Character.isHighSurrogate(first)
                    && (offset + 1 == value.length() || !Character.isLowSurrogate(value.charAt(offset + 1)))) throw invalid();
            int cp = value.codePointAt(offset);
            offset += Character.charCount(cp);
            if (whitespace(cp)) { space = !result.isEmpty(); continue; }
            if (cp < 32 || cp >= 127 && cp <= 159 || cp == 0xfeff) throw invalid();
            if (space) result.append(' ');
            result.appendCodePoint(cp);
            space = false;
        }
        String normalized = result.toString();
        if (normalized.getBytes(StandardCharsets.UTF_8).length > 1024) throw invalid();
        return normalized.isEmpty() ? null : normalized;
    }
    private static boolean whitespace(int cp) {
        return cp == 0x20 || cp == 0xa0 || cp == 0x1680 || cp >= 0x2000 && cp <= 0x200a
                || cp == 0x2028 || cp == 0x2029 || cp == 0x202f || cp == 0x205f || cp == 0x3000;
    }
    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    static UUID uuid5(UUID namespace, String name) {
        byte[] text = name.getBytes(StandardCharsets.UTF_8);
        var input = ByteBuffer.allocate(16 + text.length).putLong(namespace.getMostSignificantBits())
                .putLong(namespace.getLeastSignificantBits()).put(text);
        byte[] digest = hash("SHA-1", input.array());
        digest[6] = (byte) ((digest[6] & 0x0f) | 0x50);
        digest[8] = (byte) ((digest[8] & 0x3f) | 0x80);
        var bytes = ByteBuffer.wrap(digest);
        return new UUID(bytes.getLong(), bytes.getLong());
    }
    private static byte[] hash(String algorithm, byte[] value) {
        try { return MessageDigest.getInstance(algorithm).digest(value); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("required digest unavailable", impossible); }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid Naver Local identity tuple"); }
}
