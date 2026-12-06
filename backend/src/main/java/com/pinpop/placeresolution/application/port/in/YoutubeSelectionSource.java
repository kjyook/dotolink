package com.pinpop.placeresolution.application.port.in;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Public identity and display metadata for one canonical YouTube video. */
public record YoutubeSelectionSource(String platform, String videoId, String canonicalUrl,
        String contentType, String title, String previewUrl) {
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final String CANONICAL_URL_PREFIX = "https://www.youtube.com/watch?v=";
    private static final String PREVIEW_URL_PREFIX = "https://i.ytimg.com/vi/";
    private static final Pattern PREVIEW_FILENAME = Pattern.compile("[A-Za-z0-9_]+\\.jpg");

    public YoutubeSelectionSource {
        if (!"YOUTUBE".equals(platform) || !"VIDEO".equals(contentType)
                || videoId == null || !VIDEO_ID.matcher(videoId).matches()
                || !(CANONICAL_URL_PREFIX + videoId).equals(canonicalUrl)
                || title != null && (title.isBlank() || title.getBytes(StandardCharsets.UTF_8).length > 512
                    || title.codePoints().anyMatch(point -> Character.getType(point) == Character.SURROGATE))
                || previewUrl != null && !matchesPreview(videoId, previewUrl)) {
            throw new IllegalArgumentException("Invalid YouTube selection source");
        }
    }

    private static boolean matchesPreview(String videoId, String url) {
        String prefix = PREVIEW_URL_PREFIX + videoId + "/";
        return url.length() <= 4096 && url.startsWith(prefix)
                && PREVIEW_FILENAME.matcher(url.substring(prefix.length())).matches();
    }

    @Override
    public String toString() {
        return "YoutubeSelectionSource[redacted]";
    }
}
