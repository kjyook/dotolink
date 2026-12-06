package com.pinpop.placeresolution.application.port.in;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.regex.Pattern;

/** Public result identity and preview bound to a single verified source observation. */
public record TikTokSelectionSource(
        String platform, String postId, String canonicalUrl, ContentType contentType,
        String previewUrl, Instant observedAt) {
    private static final Pattern PREVIEW = Pattern.compile(
            "https://(p16-common-sign\\.tiktokcdn\\.com|p19-common-sign\\.tiktokcdn\\.com|"
            + "[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.tiktokcdn-(?:eu|us)\\.com)(?::443)?(?:[/?][^#]*)?");

    private static final Pattern INVALID_PREVIEW = Pattern.compile(
            "[\"<>^`{|}\\[\\]]|%(?![0-9A-Fa-f]{2})");
    public enum ContentType { VIDEO, PHOTO }

    public TikTokSelectionSource {
        if (!"TIKTOK".equals(platform) || postId == null || canonicalUrl == null || contentType == null
                || observedAt == null || observedAt.isBefore(Instant.EPOCH) || observedAt.getNano() != 0
                || (previewUrl != null && !validPreview(previewUrl))) {
            throw new IllegalArgumentException("invalid TikTok selection source");
        }
    }

    public static boolean validPreview(String url) {
        return url.length() <= 4096 && url.getBytes(StandardCharsets.UTF_8).length <= 4096
                && !url.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isSpaceChar(c)
                        || Character.getType(c) == Character.SURROGATE || c == '\\')
                && !INVALID_PREVIEW.matcher(url).find()
                && PREVIEW.matcher(url).matches();
    }

    @Override
    public String toString() {
        return "TikTokSelectionSource[redacted]";
    }
}
