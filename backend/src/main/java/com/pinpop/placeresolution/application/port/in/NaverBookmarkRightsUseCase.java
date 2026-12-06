package com.pinpop.placeresolution.application.port.in;

/** Server-managed rights for the saved-list source. */
public interface NaverBookmarkRightsUseCase {
    enum State {
        ACTIVE, READ_ONLY, DENIED;

        public boolean readable() { return this == ACTIVE || this == READ_ONLY; }
    }

    boolean ready();

    State state(String revision);

    /** Holds a shared lock for the supplied revision until the caller's transaction ends. */
    State lockForSave(String revision);
}
