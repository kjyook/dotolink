package com.pinpop.savedplacecard.bootstrap.query;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.savedplacecard.application.port.in.query.ReadRetentionSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.service.query.RetentionSavedPlaceService;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRetentionSavedPlaces;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRetentionSavedPlaces.LibraryProfile;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

@ApiRuntime
@ConditionalOnProperty(name = "pinpop.retention-notifications.api-enabled", havingValue = "true")
public class RetentionSavedPlaceConfiguration {
    @Bean
    ReadRetentionSavedPlaceUseCase retentionSavedPlaces(ObjectProvider<JdbcClient> provider, Environment environment) {
        return reader(provider, environment);
    }

    @WorkerRuntime
    @ConditionalOnProperty(name = "pinpop.retention-notifications.dispatch-enabled", havingValue = "true")
    public static class Dispatch {
        @Bean
        ReadRetentionSavedPlaceUseCase retentionDispatchSavedPlaces(ObjectProvider<JdbcClient> provider, Environment environment) {
            return reader(provider, environment);
        }
    }

    private static ReadRetentionSavedPlaceUseCase reader(ObjectProvider<JdbcClient> provider, Environment environment) {
        JdbcClient jdbc = provider.getIfAvailable();
        if (jdbc == null) return null;
        boolean neutral = environment.getProperty("pinpop.placeresolution.naver.enabled", Boolean.class, false);
        // The current Native neutral Archive includes map saves and negotiates the TikTok read contract.
        var profile = neutral ? LibraryProfile.neutral(true) : LibraryProfile.legacy(
            environment.getProperty("PINPOP_MAP_PLACE_SEARCH_ENABLED", Boolean.class, false),
            environment.getProperty("pinpop.placeresolution.quality-enabled", Boolean.class, false));
        return new RetentionSavedPlaceService(new JdbcRetentionSavedPlaces(jdbc, profile));
    }
}
