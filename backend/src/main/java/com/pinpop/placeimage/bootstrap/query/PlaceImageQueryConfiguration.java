package com.pinpop.placeimage.bootstrap.query;

import com.pinpop.placeimage.application.port.in.*;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.pinpop.placeimage.application.service.PlaceImageQueryService;
import com.pinpop.placeimage.bootstrap.database.ImageDatabaseReadiness;
import com.pinpop.placeimage.infrastructure.persistence.JdbcImageRepository;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The API reader never creates S3 credentials, collection resources or codec processes. */
@ApiRuntime
@ConditionalOnProperty(name="pinpop.place-images.query-enabled",havingValue="true")
public class PlaceImageQueryConfiguration {
    @Bean
    PlaceImageReadiness placeImageQueryReadiness(ObjectProvider<JdbcClient> jdbc) {
        return () -> {
            JdbcClient database=jdbc.getIfAvailable();
            return database!=null && new ImageDatabaseReadiness(database).isReady();
        };
    }
    @Bean
    PlaceImageQueryUseCase placeImageQueryUseCase(ObjectProvider<JdbcClient> jdbc) {
        return ids -> {
            JdbcClient database=jdbc.getIfAvailable();
            if (database==null) throw new ImageFailure(ImageFailure.Reason.PERSISTENCE);
            // The owner query composes this same-thread reader into its one short read-only transaction.
            return new PlaceImageQueryService(new JdbcImageRepository(database)).current(ids);
        };
    }
}
