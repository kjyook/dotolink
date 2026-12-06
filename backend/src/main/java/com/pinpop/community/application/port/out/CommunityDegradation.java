package com.pinpop.community.application.port.out;

/**
 * R11: records that a read answered with a degraded projection instead of failing. Only the closed {@link Reason} leaves the
 * application; never content, pseudonyms, identifiers or place names.
 */
public interface CommunityDegradation {
    CommunityDegradation NONE = reason -> { };

    enum Reason {
        AUTHOR_LOOKUP("author_lookup"), PLACE_PROJECTION("place_projection"), PLACE_SAVED("place_saved"), PLACE_PHOTO("place_photo");

        private final String tag;
        Reason(String tag) { this.tag = tag; }
        public String tag() { return tag; }
    }

    void record(Reason reason);
}
