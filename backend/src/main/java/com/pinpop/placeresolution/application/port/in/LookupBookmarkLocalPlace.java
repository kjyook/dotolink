package com.pinpop.placeresolution.application.port.in;

import java.util.function.BooleanSupplier;

/** Worker-only Local query. The caller owns the durable authorization and dispatch fence. */
public interface LookupBookmarkLocalPlace {
    Result lookup(Query query, BooleanSupplier beforeDispatch);

    record Query(String name, String roadAddress, String lotAddress, String bookmarkSid) {
        @Override public String toString() { return "BookmarkLocalQuery[redacted]"; }
    }

    enum Outcome { MATCH, NO_MATCH, AMBIGUOUS, DEFER, RETRY, QUOTA, FAILED, NOT_SENT, UNKNOWN }
    record Result(Outcome outcome, NaverPlaceObservation observation) {
        public Result(Outcome outcome) { this(outcome, null); }
    }
}
