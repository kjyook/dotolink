package com.pinpop.extraction.infrastructure.publicdocument;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Shared field validation for the two TikTok acquisition channels. */
public final class TikTokCaptionFields {
    private static final int CAPTION_LIMIT = 16_384;
    private static final Pattern CDN = Pattern.compile("p16-common-sign\\.tiktokcdn\\.com|p19-common-sign\\.tiktokcdn\\.com|"
            + "[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.tiktokcdn-(?:eu|us)\\.com");
    private static final String INVALID_URL_CHARACTERS = "\"<>^`{|}[]\\";

    private TikTokCaptionFields() { }

    public static String caption(JsonNode node) {
        if (node == null || !node.isString()) return null;
        return caption(node.stringValue());
    }

    public static String caption(String value) {
        if (value == null || value.length() > CAPTION_LIMIT
                || value.codePoints().anyMatch(c -> c == 0 || Character.getType(c) == Character.SURROGATE)
                || value.getBytes(StandardCharsets.UTF_8).length > CAPTION_LIMIT) return null;
        return value;
    }

    public static String preview(JsonNode node) {
        return node != null && node.isString() ? cdnUrl(node.stringValue()) : null;
    }

    static String cdnUrl(String value) {
        if (value.isEmpty() || value.length() > 4096 || value.getBytes(StandardCharsets.UTF_8).length > 4096
                || value.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isSpaceChar(c)
                        || Character.getType(c) == Character.SURROGATE || INVALID_URL_CHARACTERS.indexOf(c) >= 0)) return null;
        final URI uri;
        try { uri = URI.create(value); }
        catch (IllegalArgumentException invalid) { return null; }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null || uri.getPort() != -1 && uri.getPort() != 443) return null;
        return CDN.matcher(uri.getHost()).matches() ? value : null;
    }
}
