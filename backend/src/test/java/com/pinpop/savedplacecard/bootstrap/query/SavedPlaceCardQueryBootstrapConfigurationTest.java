package com.pinpop.savedplacecard.bootstrap.query;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailUseCase;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2UseCase;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsUseCase;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

class SavedPlaceCardQueryBootstrapConfigurationTest {

	private static final String KEY =
			"AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";

	@Test
	void validFlagOnApiCompositionReusesTheOnlyJdbcRuntime() {
		runner(Dependencies.class)
				.withPropertyValues(enabledProperties())
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(JdbcTransactionManager.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(SavedPlaceCardQueryRepository.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(SavedPlaceCardCursorPort.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(GetSavedPlaceCardDetailUseCase.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(ListSavedPlaceCardsUseCase.class))
							.hasSize(1);
					assertThat(context.getBean(GetSavedPlaceCardDetailUseCase.class))
							.isSameAs(context.getBean(ListSavedPlaceCardsUseCase.class));
				});
	}

	@Test
	void validDetailV2FlagAddsExactlyOneV2GraphWithoutChangingTheV1Graph() {
		runner(Dependencies.class)
				.withPropertyValues(concat(enabledProperties(),
						"pinpop.saved-place-card-detail-v2.enabled=true"))
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(
							SavedPlaceCardDetailV2QueryRepository.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(
							GetSavedPlaceCardDetailV2UseCase.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(
							SavedPlaceCardQueryRepository.class)).hasSize(1);
				});
	}

	@Test
	void detailV2InvalidCombinationMalformedFlagAndReadinessFailureAbortStartup() {
		runner(Dependencies.class)
				.withPropertyValues("pinpop.saved-place-card-detail-v2.enabled=true")
				.run(context -> assertThat(context).hasFailed());
		runner(Dependencies.class)
				.withPropertyValues(concat(enabledProperties(),
						"pinpop.saved-place-card-detail-v2.enabled=TRUE"))
				.run(context -> assertThat(context).hasFailed());
		runner(Dependencies.class)
				.withPropertyValues(concat(concat(enabledProperties(),
						"pinpop.saved-place-card-detail-v2.enabled=true"),
						"test.query-schema-readiness=down"))
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void defaultOffAndMalformedOrMissingKeyringCreateNoQueryGraphWithoutParsingFailure() {
		runner(Dependencies.class).run(context -> assertNoQueryGraph(context));
		runner(Dependencies.class)
				.withPropertyValues(
						"pinpop.saved-place-card-query.enabled=true",
						"pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=true",
						"pinpop.saved-place-card-query.cursor.keys=malformed",
						"pinpop.saved-place-card-query.cursor.active-kid=k1")
				.run(context -> assertNoQueryGraph(context));
	}

	@Test
	void missingJdbcOrAuthDependencyAndWorkerProfileCreateNoQueryGraph() {
		runner(NoDependencies.class)
				.withPropertyValues(enabledProperties())
				.run(context -> assertNoQueryGraph(context));
		runner(Dependencies.class)
				.withPropertyValues(concat(enabledProperties(), "spring.profiles.active=worker"))
				.run(context -> assertNoQueryGraph(context));
		runner(DependenciesWithoutRequirement.class)
				.withPropertyValues(enabledProperties())
				.run(context -> assertNoQueryGraph(context));
	}

	@Test
	void physicalQuerySchemaReadinessDownOrUnreadableCreatesNoQueryGraph() {
		runner(Dependencies.class)
				.withPropertyValues(concat(enabledProperties(),
						"test.query-schema-readiness=down"))
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertNoQueryGraph(context);
				});
		runner(Dependencies.class)
				.withPropertyValues(concat(enabledProperties(),
						"test.query-schema-readiness=throws"))
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertNoQueryGraph(context);
				});
	}

	private static WebApplicationContextRunner runner(Class<?> dependencies) {
		return new WebApplicationContextRunner()
				.withUserConfiguration(dependencies, ImportedQuery.class);
	}

	private static void assertNoQueryGraph(
			org.springframework.context.ApplicationContext context) {
		assertThat(context.getBeanNamesForType(SavedPlaceCardQueryRepository.class)).isEmpty();
		assertThat(context.getBeanNamesForType(SavedPlaceCardCursorPort.class)).isEmpty();
		assertThat(context.getBeanNamesForType(GetSavedPlaceCardDetailUseCase.class)).isEmpty();
		assertThat(context.getBeanNamesForType(ListSavedPlaceCardsUseCase.class)).isEmpty();
		assertThat(context.getBeanNamesForType(
				SavedPlaceCardDetailV2QueryRepository.class)).isEmpty();
		assertThat(context.getBeanNamesForType(GetSavedPlaceCardDetailV2UseCase.class)).isEmpty();
	}

	private static String[] enabledProperties() {
		return new String[] {
			"pinpop.saved-place-card-query.enabled=true",
			"pinpop.auth.enabled=true",
			"pinpop.auth.serving-enabled=true",
			"pinpop.saved-place-card-query.cursor.keys=k1=" + KEY,
			"pinpop.saved-place-card-query.cursor.active-kid=k1"
		};
	}

	private static String[] concat(String[] first, String last) {
		String[] values = java.util.Arrays.copyOf(first, first.length + 1);
		values[first.length] = last;
		return values;
	}

	@Configuration(proxyBeanMethods = false)
	@Import(SavedPlaceCardQueryBootstrapConfiguration.class)
	static class ImportedQuery {
	}

	@Configuration(proxyBeanMethods = false)
	static class NoDependencies {
	}

	@Configuration(proxyBeanMethods = false)
	static class DependenciesWithoutRequirement {

		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/unreachable");
		}

		@Bean
		JdbcClient jdbcClient(DataSource dataSource) {
			return JdbcClient.create(dataSource);
		}

		@Bean
		JdbcTransactionManager transactionManager(DataSource dataSource) {
			return new JdbcTransactionManager(dataSource);
		}

		@Bean
		ResolveSessionUseCase resolveSessionUseCase() {
			return command -> null;
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class Dependencies extends DependenciesWithoutRequirement {

		@Bean(name = "savedPlaceCardQuerySchemaRequirement")
		Object savedPlaceCardQuerySchemaRequirement() {
			return new Object();
		}

		@Bean(name = "postgresqlAuthHealthIndicator")
		HealthIndicator postgresqlAuthHealthIndicator(Environment environment) {
			String readiness = environment.getProperty(
					"test.query-schema-readiness", "up");
			return () -> switch (readiness) {
				case "up" -> Health.up().build();
				case "down" -> Health.down().build();
				case "throws" -> throw new IllegalStateException("readiness unavailable");
				default -> throw new IllegalArgumentException("unsupported test readiness");
			};
		}
	}
}
