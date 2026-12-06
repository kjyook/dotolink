package com.pinpop.placeresolution.domain.bookmarkimport;

import java.net.URI;
import java.util.Locale;


public record BookmarkTarget(URI uri, String shareId) {
    private static final String V5_FOLDER = "/v5/favorite/myPlace/folder/";

    public static final class Invalid extends IllegalArgumentException {
        private final boolean unsupported;
        public Invalid(boolean unsupported) { super("invalid bookmark target"); this.unsupported = unsupported; }
        public boolean unsupported() { return unsupported; }
    }
    public static BookmarkTarget parse(String raw) {
        return parse(raw, false);
    }

    public static BookmarkTarget parseRedirect(BookmarkTarget from, String location) {
        if (from.shareId() != null || !"naver.me".equals(from.uri().getHost())) throw new Invalid(true);
        if (location == null || location.length() > 2048 || !location.equals(location.strip())) throw new Invalid(false);
        URI redirect = URI.create(location);
        return parse(from.uri().resolve(redirect).toString(), redirect.isAbsolute());
    }

    private static BookmarkTarget parse(String raw, boolean shortLinkRedirect) {
        try {
            if (raw == null || raw.length() > 2048 || !raw.equals(raw.strip())) throw new IllegalArgumentException();
            URI uri = URI.create(raw);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() != -1 && uri.getPort() != 443) throw new IllegalArgumentException();
            String host = uri.getHost().toLowerCase(Locale.ROOT), path = uri.getRawPath();
            String prefix = switch (host) {
                case "naver.me" -> "";
                case "map.naver.com" -> shortLinkRedirect && path.startsWith(V5_FOLDER)
                        ? V5_FOLDER : "/p/favorite/myPlace/folder/";
                case "pages.map.naver.com" -> "/save-pages/pc/detail-list/";
                default -> throw new Invalid(true);
            };
            if (V5_FOLDER.equals(prefix) && !uri.getRawAuthority().equalsIgnoreCase(host)
                    && !uri.getRawAuthority().equalsIgnoreCase(host + ":443")) throw new Invalid(false);
            if (host.equals("naver.me")) {
                if (!path.matches("/[A-Za-z0-9]{8}")) throw new Invalid(true);
                return new BookmarkTarget(URI.create("https://" + host + path), null);
            }
            if (!path.matches(prefix + "[0-9a-f]{32}")) throw new Invalid(true);
            return new BookmarkTarget(URI.create("https://" + host + path), path.substring(prefix.length()));
        } catch (Invalid rejected) { throw rejected; }
        catch (IllegalArgumentException invalid) { throw new Invalid(false); }
    }
    @Override public String toString() { return "BookmarkTarget[redacted]"; }
}
