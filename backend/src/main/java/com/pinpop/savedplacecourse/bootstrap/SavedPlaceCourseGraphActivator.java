package com.pinpop.savedplacecourse.bootstrap;

import java.time.Clock;
import java.util.UUID;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecourse.application.service.SavedPlaceCourseService;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseCatalogReadiness;
import com.pinpop.savedplacecourse.infrastructure.JdbcCourseStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Flag-off does no feature lookup or DB work. Missing readiness leaves the authenticated 503 shell. */
final class SavedPlaceCourseGraphActivator implements SmartInitializingSingleton {
    private final SavedPlaceCourseSettings settings;
    private final AuthRuntimeSettings auth;
    private final ObjectProvider<ResolveSessionUseCase> sessions;
    private final ObjectProvider<JdbcClient> clients;
    private final ObjectProvider<JdbcTransactionManager> managers;
    private final ObjectProvider<HealthIndicator> health;
    private final ObjectProvider<CoursePlaceProjectionUseCase> projections;
    private final ObjectProvider<Clock> clocks;
    private final SavedPlaceCourseRuntimeState state;
    private final ConfigurableListableBeanFactory beans;
    SavedPlaceCourseGraphActivator(SavedPlaceCourseSettings settings,AuthRuntimeSettings auth,ObjectProvider<ResolveSessionUseCase> sessions,
            ObjectProvider<JdbcClient> clients,ObjectProvider<JdbcTransactionManager> managers,ObjectProvider<HealthIndicator> health,
            ObjectProvider<CoursePlaceProjectionUseCase> projections,ObjectProvider<Clock> clocks,SavedPlaceCourseRuntimeState state,
            ConfigurableListableBeanFactory beans) {
        this.settings=settings;this.auth=auth;this.sessions=sessions;this.clients=clients;this.managers=managers;this.health=health;
        this.projections=projections;this.clocks=clocks;this.state=state;this.beans=beans;
    }
    @Override public void afterSingletonsInstantiated() {
        if (!settings.enabled() || !auth.enabled()) return;
        try {
            JdbcClient jdbc=clients.getIfUnique();JdbcTransactionManager manager=managers.getIfUnique();HealthIndicator readiness=health.getIfUnique();
            var catalog=jdbc==null?null:new SavedPlaceCourseCatalogReadiness(jdbc);
            if (sessions.getIfUnique()==null || jdbc==null || manager==null || readiness==null
                    || !Status.UP.equals(readiness.health().getStatus()) || !catalog.isReady()) return;
            CoursePlaceProjectionUseCase projection=projections.getIfUnique();
            if (projection==null || beans.containsBean("savedPlaceCourseUseCase")) return;
            Clock clock=clocks.getIfUnique();
            var service=new SavedPlaceCourseService(new JdbcCourseStore(jdbc),new TransactionTemplateCourseTransactions(manager,jdbc),
                    projection,UUID::randomUUID,clock==null ? Clock.systemUTC() : clock);
            beans.registerSingleton("savedPlaceCourseUseCase",service);
            state.activate(readiness,catalog.supportsDayItineraries());
        } catch (RuntimeException unavailable) { /* Keep the route shell fail-closed; do not enable or retry a mutation. */ }
    }
}
