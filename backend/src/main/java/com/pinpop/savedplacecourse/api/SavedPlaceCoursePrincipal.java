package com.pinpop.savedplacecourse.api;

import java.util.UUID;

/** Only the Auth filter constructs this trusted owner/channel projection. */
public record SavedPlaceCoursePrincipal(UUID ownerId, boolean cookieChannel) {
    @Override public String toString() { return "SavedPlaceCoursePrincipal[REDACTED]"; }
}
