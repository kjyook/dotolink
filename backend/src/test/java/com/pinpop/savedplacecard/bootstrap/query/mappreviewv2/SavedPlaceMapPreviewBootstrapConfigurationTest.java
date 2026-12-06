package com.pinpop.savedplacecard.bootstrap.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewAvailability;
import com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewController;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsUseCase;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository;
import com.pinpop.savedplacecard.bootstrap.api.query.mappreviewv2.SavedPlaceMapPreviewApiBootstrapConfiguration;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewDatabaseConfiguration;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class SavedPlaceMapPreviewBootstrapConfigurationTest {

	private static final String CURSOR_KEY =
			"AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";

	@Test
	void apiAndNoProfileComposeTheFlaglessRouteAndExistingJdbcQueryGraph() {
		for (String profile : new String[] { "", "spring.profiles.active=api" }) {
			WebApplicationContextRunner runner = runner(Dependencies.class)
					.withPropertyValues(cursorProperties());
			if (!profile.isEmpty()) {
				runner = runner.withPropertyValues(profile);
			}
			runner.run(context -> {
				assertThat(context).hasNotFailed();
				assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
				assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
				assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewController.class))
						.hasSize(1);
				assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewReadiness.class))
						.hasSize(1);
				assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewAvailability.class))
						.hasSize(1);
				assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewQueryRepository.class))
						.hasSize(1);
				assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewCursorPort.class))
						.hasSize(1);
				assertThat(context.getBeanNamesForType(ListSavedPlaceMapPreviewsUseCase.class))
						.hasSize(1);
			});
		}
	}

	@Test
	void missingExistingPrerequisitesLeavesOnlyAClosedRouteShell() {
		runner(NoDependencies.class).withPropertyValues(cursorProperties())
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewController.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewReadiness.class))
							.hasSize(1);
					assertNoQueryGraph(context);
				});
	}

	@Test
	void workerProfileCreatesNoRouteReadinessOrQueryGraph() {
		runner(Dependencies.class)
				.withPropertyValues(cursorProperties())
				.withPropertyValues("spring.profiles.active=worker")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewController.class))
							.isEmpty();
					assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewReadiness.class))
							.isEmpty();
					assertNoQueryGraph(context);
				});
	}

	private static WebApplicationContextRunner runner(Class<?> dependencies) {
		return new WebApplicationContextRunner()
				.withUserConfiguration(dependencies, ImportedMapPreview.class);
	}

	private static void assertNoQueryGraph(ApplicationContext context) {
		assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewQueryRepository.class))
				.isEmpty();
		assertThat(context.getBeanNamesForType(SavedPlaceMapPreviewCursorPort.class))
				.isEmpty();
		assertThat(context.getBeanNamesForType(ListSavedPlaceMapPreviewsUseCase.class))
				.isEmpty();
	}

	private static String[] cursorProperties() {
		return new String[] {
			"pinpop.saved-place-card-query.cursor.keys=map=" + CURSOR_KEY,
			"pinpop.saved-place-card-query.cursor.active-kid=map"
		};
	}

	@Configuration(proxyBeanMethods = false)
	@Import({
		SavedPlaceMapPreviewApiBootstrapConfiguration.class,
		SavedPlaceMapPreviewDatabaseConfiguration.class,
		SavedPlaceMapPreviewBootstrapConfiguration.class
	})
	static class ImportedMapPreview {
	}

	@Configuration(proxyBeanMethods = false)
	static class NoDependencies {
	}

	@Configuration(proxyBeanMethods = false)
	static class Dependencies {

		@Bean
		ResolveSessionUseCase resolveSessionUseCase() {
			return command -> null;
		}

		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource(
					"jdbc:postgresql://127.0.0.1:1/unreachable");
		}

		@Bean
		JdbcClient jdbcClient(DataSource dataSource) {
			return JdbcClient.create(dataSource);
		}

		@Bean(name = "postgresqlAuthHealthIndicator")
		HealthIndicator postgresqlAuthHealthIndicator() {
			return () -> Health.up().build();
		}
	}
}
