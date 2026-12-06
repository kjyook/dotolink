package com.pinpop.savedplacecard.bootstrap.database.libraryux;

import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

@ApiRuntime
@ConditionalOnProperty(prefix = "pinpop.saved-place-library-ux", name = "enabled",
		havingValue = "true")
public class SavedPlaceLibraryUxDatabaseConfiguration {

	@Bean
	SavedPlaceLibraryUxSchemaRequirement savedPlaceLibraryUxSchemaRequirement() {
		return new SavedPlaceLibraryUxSchemaRequirement();
	}

	@Bean
	SavedPlaceLibraryV9CatalogReadiness savedPlaceLibraryV9CatalogReadiness(JdbcClient jdbc) {
		return new SavedPlaceLibraryV9CatalogReadiness(jdbc);
	}
}
