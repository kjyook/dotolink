package com.pinpop.placeresolution.infrastructure.bookmarkimport;

import java.net.URI;
import java.util.Set;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkAcquisition;
import com.pinpop.placeresolution.domain.bookmarkimport.*;

public final class NaverBookmarkAcquisition implements BookmarkAcquisition {
    @FunctionalInterface interface Exchange {
        BookmarkHttpTransport.Reply get(URI uri,int limit,long deadline,Runnable check);
    }
    private final Exchange transport;
    private final BookmarkPageDecoder decoder = new BookmarkPageDecoder();
    public NaverBookmarkAcquisition(BookmarkHttpTransport transport) { this(transport::get); }
    /** Package-local exchange seam lets tests route the fixed production URI to a loopback server. */
    NaverBookmarkAcquisition(Exchange transport) { this.transport = transport; }
    public String shareId(BookmarkTarget target, long deadline, Runnable check) {
        for (int hop = 0; hop <= 3; hop++) {
            check.run();
            if (target.shareId() != null) return target.shareId();
            var reply = transport.get(target.uri(), 1_048_576, deadline, check);
            if (reply.status() == 401 || reply.status() == 403) throw new Failed(FailureKind.ACCESS_DENIED);
            if (hop == 3 || !Set.of(301, 302, 303, 307, 308).contains(reply.status()) || reply.location() == null)
                throw new Failed(FailureKind.INVALID_SOURCE);
            try { target = BookmarkTarget.parseRedirect(target, reply.location()); }
            catch (IllegalArgumentException invalid) { throw new Failed(FailureKind.INVALID_SOURCE); }
        }
        throw new Failed(FailureKind.INVALID_SOURCE);
    }
    public BookmarkSource.Page page(String share, int start, int responseLimit, long deadline, Runnable check) {
        if (share == null || !share.matches("[0-9a-f]{32}") || start < 0 || start > 980 || start % 20 != 0)
            throw new Failed(FailureKind.INVALID_SOURCE);
        var uri = URI.create("https://pages.map.naver.com/save-pages/api/maps-bookmark/v3/shares/" + share
                + "/bookmarks?start=" + start + "&limit=20&sort=lastUseTime&createIdNo=false");
        var reply = transport.get(uri, responseLimit, deadline, check);
        if (reply.status() == 401 || reply.status() == 403 || reply.status() >= 300 && reply.status() < 400)
            throw new Failed(FailureKind.ACCESS_DENIED);
        if (reply.status() == 429) throw new Failed(FailureKind.RATE_LIMITED, reply.retryAfter());
        if (reply.status() >= 500) throw new Failed(FailureKind.RETRYABLE);
        if (reply.status() != 200) throw new Failed(FailureKind.INVALID_SOURCE);
        return decoder.decode(reply.body());
    }
}
