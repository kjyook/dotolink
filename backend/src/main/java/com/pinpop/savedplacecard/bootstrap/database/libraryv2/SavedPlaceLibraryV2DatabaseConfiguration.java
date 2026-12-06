package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import java.util.Arrays;

import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Capability-only database contribution; it reuses the single Auth JDBC runtime. */
@ApiRuntime
@Conditional(SavedPlaceLibraryV2DatabaseConfiguration.EnabledCondition.class)
public class SavedPlaceLibraryV2DatabaseConfiguration {

	static final String ENABLED = "pinpop.saved-place-card-library-v2.enabled";

	@Bean
	SavedPlaceLibraryV2SchemaRequirement savedPlaceLibraryV2SchemaRequirement() {
		return new SavedPlaceLibraryV2SchemaRequirement();
	}

	@Bean
	SavedPlaceLibraryV2CatalogReadiness savedPlaceLibraryV2CatalogReadiness(
			JdbcClient jdbc) {
		return new SavedPlaceLibraryV2CatalogReadiness(jdbc);
	}

	static final class EnabledCondition implements Condition {

		@Override
		public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
			Environment environment = context.getEnvironment();
			if (Arrays.asList(environment.getActiveProfiles()).contains("worker")) {
				return false;
			}
			String enabled = environment.getProperty(ENABLED, "false");
			if (!"true".equals(enabled) && !"false".equals(enabled)) {
				throw new IllegalArgumentException(ENABLED
						+ " must be exact lowercase true or false");
			}
			return "true".equals(enabled);
		}
	}

}
