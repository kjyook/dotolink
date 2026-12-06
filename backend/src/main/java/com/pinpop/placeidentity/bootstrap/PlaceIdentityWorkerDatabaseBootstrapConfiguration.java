package com.pinpop.placeidentity.bootstrap;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.context.annotation.Bean;

/** Pure Worker contribution with the same migration-aware requirement, independent of producer flags. */
@WorkerRuntime
@org.springframework.context.annotation.Import(NeutralEnrichmentInputConfiguration.Deferred.class)
class PlaceIdentityWorkerDatabaseBootstrapConfiguration {
    @Bean PlaceIdentitySchemaRequirement placeIdentitySchemaRequirement() { return new PlaceIdentitySchemaRequirement(); }
}
