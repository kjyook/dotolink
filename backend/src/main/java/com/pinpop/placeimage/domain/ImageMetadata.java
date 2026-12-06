package com.pinpop.placeimage.domain;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class ImageMetadata {
    private ImageMetadata() { }
    public record Source(String origin, String digest) { }
    public static Source source(URI page) {
        if (page == null || !"https".equalsIgnoreCase(page.getScheme()) || page.getHost() == null || page.getRawUserInfo() != null)
            throw new IllegalArgumentException("SOURCE");
        String host = page.getHost().toLowerCase(java.util.Locale.ROOT);
        String origin = "https://" + host + (page.getPort() < 0 || page.getPort() == 443 ? "" : ":" + page.getPort());
        return new Source(origin, hash(page.toString().getBytes(StandardCharsets.UTF_8)));
    }
    public static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA256"); }
    }
}
