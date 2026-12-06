package com.pinpop.petcompanion.application.port.out;

import com.pinpop.petcompanion.domain.PetCategory;
import com.pinpop.petcompanion.domain.PetModelIntent;
import com.pinpop.petcompanion.domain.PetPeriod;
import com.pinpop.petcompanion.domain.PetTime;
import com.pinpop.petcompanion.domain.PetVisit;

/** Strict reader of the schema-validated model JSON; any deviation is {@link Malformed}. */
@FunctionalInterface
public interface PetModelOutputReader {
    Answer read(String modelJson);

    /** {@code regionText} is at most 20 characters or null; it is never logged or stored. */
    record Answer(PetModelIntent intent, PetTime time, PetCategory category, boolean nearby, String regionText,
            PetPeriod period, PetVisit visit) {
        public Answer {
            if (intent == null) throw new IllegalArgumentException("intent");
            if (regionText != null && regionText.codePointCount(0, regionText.length()) > 20)
                throw new IllegalArgumentException("regionText");
        }
        @Override public String toString() { return "Answer[intent=" + intent + ", regionText=<redacted>]"; }
    }

    final class Malformed extends RuntimeException {
        public Malformed() { super("malformed pet model output", null, false, false); }
    }
}
