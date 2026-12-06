package com.pinpop.savedplacecourse.api;

public interface SavedPlaceCourseAvailability {
    boolean enabled();
    boolean available();
    default boolean dayCreationEnabled() { return false; }
}
