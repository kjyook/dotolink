package com.pinpop.savedplacecourse.bootstrap;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecourse.api.SavedPlaceCourseAvailability;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

final class SavedPlaceCourseRuntimeState implements SavedPlaceCourseAvailability {
    private final SavedPlaceCourseSettings settings;
    private final AuthRuntimeSettings auth;
    private volatile HealthIndicator database;
    private boolean daySchemaReady;
    SavedPlaceCourseRuntimeState(SavedPlaceCourseSettings settings,AuthRuntimeSettings auth) { this.settings=settings; this.auth=auth; }
    void activate(HealthIndicator database) { activate(database,false); }
    void activate(HealthIndicator database,boolean daySchemaReady) { this.daySchemaReady=daySchemaReady;this.database=database; }
    @Override public boolean enabled() { return settings.enabled(); }
    @Override public boolean dayCreationEnabled() { return settings.dayCreationEnabled() && daySchemaReady; }
    @Override public boolean available() {
        if (!settings.enabled() || !auth.enabled() || database==null) return false;
        try { return Status.UP.equals(database.health().getStatus()); }
        catch (RuntimeException unavailable) { return false; }
    }
}
