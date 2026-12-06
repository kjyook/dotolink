package com.pinpop.petcompanion.api;

import java.util.UUID;

/** Maps the authenticated Native Bearer principal to the owner id; bootstrap supplies the auth-owned mapping. */
@FunctionalInterface
public interface PetIdentity {
    /** @return the owner, or null when the principal is not an authenticated user */
    UUID owner(Object principal);
}
