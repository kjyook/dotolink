package com.pinpop.savedplacecard.bootstrap.database.mappreviewv2;

import com.pinpop.runtime.bootstrap.ApiRuntime;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;

/** Flagless API/no-profile contribution to the single existing Auth JDBC readiness graph. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SavedPlaceMapPreviewDatabaseConfiguration {

	@Bean
	SavedPlaceMapPreviewSchemaRequirement savedPlaceMapPreviewSchemaRequirement() {
		return new SavedPlaceMapPreviewSchemaRequirement();
	}

	@Bean
	SavedPlaceMapPreviewReadiness savedPlaceMapPreviewReadiness(
			@Qualifier("postgresqlAuthHealthIndicator")
			ObjectProvider<HealthIndicator> readiness,
			ObjectProvider<DataSource> dataSources,
			SavedPlaceMapPreviewSchemaRequirement requirement) {
		return new SavedPlaceMapPreviewReadiness(readiness, dataSources, requirement);
	}
}
