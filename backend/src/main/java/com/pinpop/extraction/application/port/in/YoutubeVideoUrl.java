package com.pinpop.extraction.application.port.in;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public record YoutubeVideoUrl(String videoId) {
    private static final Set<String> HOSTS = Set.of("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern PREVIEW = Pattern.compile(
            "https://i\\.ytimg\\.com/vi/([A-Za-z0-9_-]{11})/[A-Za-z0-9_]+\\.jpg");
    private static final String CANONICAL_PREFIX = "https://www.youtube.com/watch?v=";

    public YoutubeVideoUrl {
        if (videoId == null || !ID.matcher(videoId).matches()) {
            throw new IllegalArgumentException("Invalid YouTube video ID");
        }
    }

    public String canonicalUrl() {
        return CANONICAL_PREFIX + videoId;
    }

    public String sourceEventKey() {
        return "YOUTUBE:" + videoId;
    }

    public boolean matchesPreview(String url) {
        if (url == null || url.length() > 4096) return false;
        var match = PREVIEW.matcher(url);
        return match.matches() && videoId.equals(match.group(1));
    }

    @Override
    public String toString() {
        return "YoutubeVideoUrl[redacted]";
    }

    public static Optional<YoutubeVideoUrl> parse(String raw) {
        if (raw == null || raw.length() > 2048 || raw.getBytes(StandardCharsets.UTF_8).length > 2048
                || raw.codePoints().anyMatch(value -> Character.isISOControl(value)
                        || Character.isSpaceChar(value) || Character.getType(value) == Character.SURROGATE)) {
            return Optional.empty();
        }

        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException failure) {
            return Optional.empty();
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return Optional.empty();
        String authority = uri.getRawAuthority().toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!HOSTS.contains(host) || !(authority.equals(host) || authority.equals(host + ":443"))) {
            return Optional.empty();
        }

        boolean shortHost = host.equals("youtu.be");
        String path = uri.getRawPath();
        boolean watch = !shortHost && path.equals("/watch");
        String videoId = null;
        String query = uri.getRawQuery();
        if (query != null) {
            for (String part : query.split("&")) {
                int separator = part.indexOf('=');
                String key = separator < 0 ? part : part.substring(0, separator);
                if ("%76".equals(key)) return Optional.empty();
                if (!"v".equals(key)) continue;
                if (!watch || videoId != null || separator < 0) return Optional.empty();
                videoId = part.substring(separator + 1);
            }
        }

        if (shortHost && path.startsWith("/")) {
            videoId = path.substring(1);
        } else if (!shortHost && path.startsWith("/shorts/")) {
            videoId = path.substring("/shorts/".length());
        }
        return videoId != null && ID.matcher(videoId).matches()
                ? Optional.of(new YoutubeVideoUrl(videoId)) : Optional.empty();
    }

    public static Optional<YoutubeVideoUrl> parseCanonical(String raw) {
        return parse(raw).filter(video -> video.canonicalUrl().equals(raw));
    }
}
