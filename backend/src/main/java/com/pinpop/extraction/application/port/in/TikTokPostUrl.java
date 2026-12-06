package com.pinpop.extraction.application.port.in;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** Parses the submitted identity without resolving short links or changing their codes. */
public sealed interface TikTokPostUrl permits TikTokPostUrl.Post, TikTokPostUrl.ShortLink {

    String normalizedUrl();

    record Post(String handle, Route route, String postId) implements TikTokPostUrl {
        @Override
        public String normalizedUrl() {
            return "https://www.tiktok.com/@" + handle + "/" + route.segment + "/" + postId;
        }

        public String sourceEventKey() {
            return "TIKTOK:" + postId;
        }
    }

    record ShortLink(String host, String code) implements TikTokPostUrl {
        @Override
        public String normalizedUrl() {
            return "https://" + host + (host.equals("vt.tiktok.com") || host.equals("vm.tiktok.com") ? "/" : "/t/") + code;
        }
    }

    enum Route {
        VIDEO("video"),
        PHOTO("photo");

        private final String segment;

        Route(String segment) {
            this.segment = segment;
        }
    }

    static Optional<TikTokPostUrl> parse(String raw) {
        if (raw == null || raw.length() > 2048 || raw.getBytes(StandardCharsets.UTF_8).length > 2048
                || raw.codePoints().anyMatch(character -> Character.isISOControl(character)
                        || Character.isWhitespace(character) || Character.isSpaceChar(character)
                        || character == '\\' || Character.getType(character) == Character.SURROGATE)) {
            return Optional.empty();
        }
        var submitted = Grammar.SUBMITTED.matcher(raw);
        if (!submitted.matches()) return Optional.empty();

        String host = submitted.group(1).toLowerCase(Locale.ROOT);
        String path = submitted.group(2);
        boolean shortHost = host.equals("vm.tiktok.com") || host.equals("vt.tiktok.com");
        if (!shortHost) {
            var post = Grammar.POST.matcher(path);
            if (post.matches()) {
                Route route = post.group(2).equals("photo") ? Route.PHOTO : Route.VIDEO;
                return Optional.of(new Post(post.group(1), route, post.group(3)));
            }
        }

        if (shortHost == path.startsWith("/t/")) return Optional.empty();
        var shortLink = Grammar.SHORT.matcher(path);
        return shortLink.matches() ? Optional.of(new ShortLink(host, shortLink.group(1))) : Optional.empty();
    }

    static Optional<Post> parseCanonical(String raw) {
        return parse(raw).filter(Post.class::isInstance).map(Post.class::cast)
                .filter(post -> post.normalizedUrl().equals(raw));
    }
    final class Grammar {
        private static final Pattern SUBMITTED = Pattern.compile(
                "(?i:https://(www\\.tiktok\\.com|m\\.tiktok\\.com|tiktok\\.com|vm\\.tiktok\\.com|vt\\.tiktok\\.com))"
                + "(?::443)?(/[^?#]*)(?:\\?[^#]*)?(?:#.*)?");
        private static final Pattern POST = Pattern.compile("/@([A-Za-z0-9_.]{0,23}[A-Za-z0-9_])/(video|photo)/([1-9][0-9]{0,19})/?");
        private static final Pattern SHORT = Pattern.compile("/(?:t/)?([A-Za-z0-9-]{1,64})/?");

        private Grammar() {}
    }
}
