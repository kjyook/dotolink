package com.pinpop.placeresolution.application.port.in;

import java.util.Enumeration;

/** Source negotiation and URL classification available to place-resolution HTTP adapters. */
public interface PlaceResolutionSourcePolicy {
    String contractHeader();

    Contract negotiate(Enumeration<String> headers);

    YoutubeLink classifyYoutubeLink(String rawUrl);

    record Contract(String wire, boolean malformed, boolean includesTikTok, boolean includesYoutube) { }

    enum YoutubeLink {
        NONE, ALIAS, CANONICAL
    }
}
