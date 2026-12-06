package com.pinpop.petcompanion.domain;

/** Model output intent: {@code HELP} is never a model answer and {@code UNKNOWN} means NOT_UNDERSTOOD. */
public enum PetModelIntent {
    NEARBY_SAVED, PLAN_DAY, RECOMMEND_UNVISITED, SEARCH_LIBRARY, RECALL_VISITS, SHOW_JOBS, UNKNOWN;

    /** The R8 intent for an understood answer; {@code UNKNOWN} has none. */
    public PetIntent understood() {
        if (this == UNKNOWN) throw new IllegalStateException("UNKNOWN is not an understood intent");
        return PetIntent.valueOf(name());
    }
}
