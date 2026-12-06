package com.pinpop.savedplacecard.application.port.in;

/** Closed terminal observation, independent of the HTTP payload and business result. */
public interface HttpOutcome {
    enum Result { GOOD, BAD, EXCLUDED }
    Result httpOutcome();
}
