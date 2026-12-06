package com.pinpop.savedplacecard.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SavedPlaceCardDatabaseBootstrapConfigurationTest {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
		.withUserConfiguration(SavedPlaceCardDatabaseBootstrapConfiguration.class);

	@Test
	void defaultOffContributesNoReadinessRequirement() {
		this.contextRunner.run(context ->
			assertThat(context).doesNotHaveBean(AuthSchemaRequirement.class));
	}

	@Test
	void enabledApiContributesTheV3RequirementWithoutDatabaseResources() {
		this.contextRunner
			.withPropertyValues("pinpop.saved-place-card.enabled=true")
			.run(context -> {
				assertThat(context).hasSingleBean(AuthSchemaRequirement.class);
				assertThat(context.getBean(AuthSchemaRequirement.class))
					.isInstanceOf(SavedPlaceCardSchemaRequirement.class);
				assertThat(context).doesNotHaveBean(javax.sql.DataSource.class);
			});
	}

	@Test
	void queryEnabledApiContributesOnlyTheV3V4IndexRequirement() {
		this.contextRunner
			.withPropertyValues("pinpop.saved-place-card-query.enabled=true")
			.run(context -> {
				assertThat(context).hasSingleBean(AuthSchemaRequirement.class);
				assertThat(context.getBean(AuthSchemaRequirement.class))
					.isInstanceOf(SavedPlaceCardQuerySchemaRequirement.class);
				assertThat(context).doesNotHaveBean(javax.sql.DataSource.class);
			});
	}

	@Test
	void writeAndQueryEnabledContributeIndependentRequirements() {
		this.contextRunner
			.withPropertyValues(
					"pinpop.saved-place-card.enabled=true",
					"pinpop.saved-place-card-query.enabled=true")
			.run(context -> assertThat(context.getBeansOfType(AuthSchemaRequirement.class)
				.values()).hasExactlyElementsOfTypes(
						SavedPlaceCardSchemaRequirement.class,
						SavedPlaceCardQuerySchemaRequirement.class));
	}

	@Test
	void workerNeverContributesSavedPlaceReadiness() {
		this.contextRunner
			.withPropertyValues(
					"spring.profiles.active=worker",
					"pinpop.saved-place-card.enabled=true",
					"pinpop.saved-place-card-query.enabled=true")
			.run(context ->
				assertThat(context).doesNotHaveBean(AuthSchemaRequirement.class));
	}

}
