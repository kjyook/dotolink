package com.pinpop.placeresolution.application.port.out.context;

/** Private call lifecycle evidence. Product outcomes and call counters are not receipts. */
@FunctionalInterface
public interface SourceContextInvocationObserver {
    enum Evidence { CONFIRMED_NOT_STARTED, CONFIRMED_ENDED }
    SourceContextInvocationObserver NONE = evidence -> { };
    void observed(Evidence evidence);
}
