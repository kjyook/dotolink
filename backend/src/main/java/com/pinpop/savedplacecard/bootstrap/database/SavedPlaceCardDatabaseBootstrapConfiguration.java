package com.pinpop.savedplacecard.bootstrap.database;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/** Adds no runtime resource; it only tightens the existing API database readiness when enabled. */
@ApiRuntime
class SavedPlaceCardDatabaseBootstrapConfiguration {

    @Bean("manualSourceContextReady")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnBean(org.springframework.jdbc.core.simple.JdbcClient.class)
    java.util.function.BooleanSupplier manualSourceContextReady(org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        return () -> com.pinpop.savedplacecard.infrastructure.persistence.ManualSourceContextCatalog.ready(jdbc);
    }
	@Bean
	@ConditionalOnProperty(prefix = "pinpop.saved-place-card", name = "enabled", havingValue = "true")
	AuthSchemaRequirement savedPlaceCardSchemaRequirement() {
		return new SavedPlaceCardSchemaRequirement();
	}

	@Bean
	@ConditionalOnProperty(prefix = "pinpop.saved-place-card-query", name = "enabled",
			havingValue = "true")
	AuthSchemaRequirement savedPlaceCardQuerySchemaRequirement() {
		return new SavedPlaceCardQuerySchemaRequirement();
	}

}
