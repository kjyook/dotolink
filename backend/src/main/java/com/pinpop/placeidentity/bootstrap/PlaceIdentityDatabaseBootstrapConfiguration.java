package com.pinpop.placeidentity.bootstrap;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.context.annotation.Bean;

/** Pure API contribution; auth owns the only JDBC runtime. Independent of producer flags. */
@ApiRuntime
@org.springframework.context.annotation.Import(NeutralEnrichmentInputConfiguration.Deferred.class)
class PlaceIdentityDatabaseBootstrapConfiguration {
    @Bean PlaceIdentitySchemaRequirement placeIdentitySchemaRequirement() { return new PlaceIdentitySchemaRequirement(); }
}
