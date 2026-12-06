package com.pinpop.placeenrichment.bootstrap.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import javax.sql.DataSource;

import com.pinpop.placeenrichment.application.port.in.scheduling.RunPlaceEnrichmentOutboxRelayUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagingReadinessPort;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentOutboxWorker;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayPrerequisites;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness.Reason;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;

class PlaceEnrichmentOutboxBootstrapGateTest {

	@Test
	void defaultOffApiCreatesNeitherSchedulingNorRelayGraph() {
		new ApplicationContextRunner()
				.withUserConfiguration(JdbcDependencies.class, ImportedGraphs.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeansOfType(SchedulePlaceEnrichmentUseCase.class))
							.isEmpty();
					assertThat(context.getBeansOfType(
							RunPlaceEnrichmentOutboxRelayUseCase.class)).isEmpty();
					assertThat(context.getBeansOfType(PlaceEnrichmentOutboxWorker.class))
							.isEmpty();
				});
	}

	@Test
	void enabledApiSchedulingFailsClosedWhenV6IsUnavailable() {
		new ApplicationContextRunner()
				.withPropertyValues("pinpop.place-enrichment.scheduling-enabled=true")
				.withUserConfiguration(JdbcDependencies.class, ImportedGraphs.class)
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void enabledWorkerRelayFailsClosedWithoutItsRabbitDependency() {
		new ApplicationContextRunner()
				.withPropertyValues(
						"spring.profiles.active=worker",
						"pinpop.place-enrichment.relay-enabled=true")
				.withUserConfiguration(JdbcDependencies.class, ImportedGraphs.class)
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void apiFailsClosedForEveryWorkerOnlyFlag() {
		for (String property : new String[] {
				"pinpop.place-enrichment.relay-enabled=true",
				"pinpop.place-enrichment.consumer-enabled=true",
				"pinpop.place-enrichment.tavily.enabled=true" }) {
			new ApplicationContextRunner()
					.withPropertyValues(property)
					.withUserConfiguration(ImportedGraphs.class)
					.run(context -> assertThat(context).hasFailed());
		}
	}

	@Test
	void workerFailsClosedForSchedulingAndPartialConsumerFlags() {
		for (String property : new String[] {
				"pinpop.place-enrichment.scheduling-enabled=true",
				"pinpop.place-enrichment.consumer-enabled=true",
				"pinpop.place-enrichment.tavily.enabled=true" }) {
			new ApplicationContextRunner()
					.withPropertyValues("spring.profiles.active=worker", property)
					.withUserConfiguration(ImportedGraphs.class)
					.run(context -> assertThat(context).hasFailed());
		}
	}

	@Test
	void malformedExplicitFlagFailsInsteadOfFallingBackToOff() {
		new ApplicationContextRunner()
				.withPropertyValues("pinpop.place-enrichment.relay-enabled=enabled")
				.withUserConfiguration(ImportedGraphs.class)
				.run(context -> assertThat(context).hasFailed());
		for (String value : new String[] { " true ", "false " }) {
			MockEnvironment environment = new MockEnvironment().withProperty(
					"pinpop.place-enrichment.relay-enabled", value);
			assertThatThrownBy(() -> PlaceEnrichmentFeatureFlags.from(environment))
					.isInstanceOf(IllegalStateException.class);
		}
	}

	@Test
	void relayCyclesUseTheLiveDatabasePrerequisiteAndRecover() {
		PlaceEnrichmentRuntimeReadiness runtime = mock(PlaceEnrichmentRuntimeReadiness.class);
		PlaceEnrichmentMessagingReadinessPort messaging = mock(
				PlaceEnrichmentMessagingReadinessPort.class);
		when(messaging.check()).thenReturn(PlaceEnrichmentMessagingReadinessPort.Readiness.up());
		PlaceEnrichmentRelayPrerequisites prerequisites =
				new PlaceEnrichmentRelayBootstrapConfiguration()
						.placeEnrichmentRelayPrerequisites(
								runtime,
								messaging,
								mock(RabbitAdmin.class),
								RabbitPlaceEnrichmentTopology.declarables());

		when(runtime.isReady()).thenReturn(false);
		assertThat(prerequisites.check().reason()).isEqualTo(Reason.DATABASE_NOT_READY);
		when(runtime.isReady()).thenReturn(true);
		assertThat(prerequisites.check()).isEqualTo(PlaceEnrichmentRelayPrerequisites.Check.up());
		when(runtime.isReady()).thenReturn(false);
		assertThat(prerequisites.check().reason()).isEqualTo(Reason.DATABASE_NOT_READY);
	}

	@Configuration(proxyBeanMethods = false)
	@Import({ PlaceEnrichmentSchedulingBootstrapConfiguration.class,
			PlaceEnrichmentRelayBootstrapConfiguration.class,
			PlaceEnrichmentApiFlagGuardConfiguration.class,
			PlaceEnrichmentWorkerFlagGuardConfiguration.class })
	static class ImportedGraphs {
	}

	@Configuration(proxyBeanMethods = false)
	static class JdbcDependencies {

		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource(
					"jdbc:postgresql://127.0.0.1:1/unreachable");
		}

		@Bean
		JdbcClient jdbcClient(DataSource dataSource) {
			return JdbcClient.create(dataSource);
		}

		@Bean
		JdbcTransactionManager jdbcTransactionManager(DataSource dataSource) {
			return new JdbcTransactionManager(dataSource);
		}
	}
}
