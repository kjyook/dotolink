package com.pinpop.extraction.application.port.out;

import java.time.Duration;

/** Request-local provider boundary. No result is durable and no method retries. */
public interface YoutubeAskExchange {
    Reply checkPublicVideo(String videoId, Duration remaining);

    Reply bootstrap(String videoId, Duration remaining);

    Reply ask(String videoId, String continuation, Duration remaining);

    enum Outcome { OK, UNSUPPORTED, SESSION_EXPIRED, RATE_LIMITED, UNAVAILABLE, OUTCOME_UNKNOWN, INCOMPLETE }

    /** OK carries a continuation for bootstrap, or a single complete reply body for ask. */
    record Reply(Outcome outcome, String value) {
        @Override public String toString() { return "YouTube exchange " + outcome; }
    }

    /** Optional separately authorized, single-use text formatting call. Returns one JSON document. */
    @FunctionalInterface
    interface NormalizeText {
        String normalize(String answer, Duration remaining);
    }

    /** Decodes an answer or validates text formatting against the original answer. */
    interface ReadPlaces {
        Parsed read(String answer);

        Parsed readNormalized(String original, String json);
    }

    record Parsed(Kind kind, java.util.List<Row> rows) {
        public Parsed {
            rows = java.util.List.copyOf(rows);
        }
    }

    enum Kind { PLACES, PARTIAL, NO_PLACES, NEEDS_NORMALIZATION, INCOMPLETE }

    record Row(String name, String branchHint, String region, String addressHint,
               java.util.List<String> keywords, String summary, String visitType) {
        public Row {
            keywords = java.util.List.copyOf(keywords);
        }

        @Override public String toString() { return "YouTube source row"; }
    }
}
