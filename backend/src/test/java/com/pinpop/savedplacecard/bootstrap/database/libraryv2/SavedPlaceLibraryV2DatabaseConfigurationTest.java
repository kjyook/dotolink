package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

class SavedPlaceLibraryV2DatabaseConfigurationTest {

	@Test
	void exactTrueFailsStartupWhenTheExistingJdbcRuntimeIsUnavailable() {
		runner().withPropertyValues(
				"pinpop.saved-place-card-library-v2.enabled=true")
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void defaultAndExactFalseRegisterNeitherComponent() {
		runner().run(context -> assertAbsent(context));
		runner().withPropertyValues(
				"pinpop.saved-place-card-library-v2.enabled=false")
				.run(context -> assertAbsent(context));
	}

	@Test
	void malformedFlagFailsApiStartupButWorkerIgnoresIt() {
		runner().withPropertyValues(
				"pinpop.saved-place-card-library-v2.enabled=TRUE")
				.run(context -> assertThat(context).hasFailed());
		runner().withPropertyValues(
				"spring.profiles.active=worker",
				"pinpop.saved-place-card-library-v2.enabled=TRUE")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertAbsent(context);
				});
	}

	private static ApplicationContextRunner runner() {
		return new ApplicationContextRunner()
				.withUserConfiguration(Dependencies.class, ImportedConfiguration.class);
	}

	private static void assertAbsent(
			org.springframework.context.ApplicationContext context) {
		assertThat(context.getBeanNamesForType(
				SavedPlaceLibraryV2SchemaRequirement.class)).isEmpty();
		assertThat(context.getBeanNamesForType(
				SavedPlaceLibraryV2CatalogReadiness.class)).isEmpty();
	}

	@Configuration(proxyBeanMethods = false)
	@Import(SavedPlaceLibraryV2DatabaseConfiguration.class)
	static class ImportedConfiguration {
	}

	@Configuration(proxyBeanMethods = false)
	static class Dependencies {

		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource(
					"jdbc:postgresql://127.0.0.1:1/never-connected");
		}

		@Bean
		JdbcClient jdbcClient(DataSource dataSource) {
			return JdbcClient.create(dataSource);
		}

		@Bean
		JdbcTransactionManager transactionManager(DataSource dataSource) {
			return new JdbcTransactionManager(dataSource);
		}
	}

}
