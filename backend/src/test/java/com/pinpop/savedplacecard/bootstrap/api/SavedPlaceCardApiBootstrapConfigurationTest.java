package com.pinpop.savedplacecard.bootstrap.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.Channel;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.State;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.savedplacecard.api.SavedPlaceCardBatchController;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistencePort;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

class SavedPlaceCardApiBootstrapConfigurationTest {

	private final WebApplicationContextRunner runner = new WebApplicationContextRunner();

	@Test
	void defaultOffKeepsOnlyTheAuthenticatedRouteAdapter() {
		this.runner.withUserConfiguration(SavedPlaceCardApiBootstrapConfiguration.class)
				.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBeanNamesForType(SavedPlaceCardBatchController.class))
					.hasSize(1);
			assertSavedGraphAbsent(context);
		});
	}

	@Test
	void capabilityOnStillRequiresAuthServingAndEveryPersistenceDependency() {
		this.runner.withPropertyValues("pinpop.saved-place-card.enabled=true")
				.withUserConfiguration(PersistenceDependencies.class,
						SavedPlaceCardApiBootstrapConfiguration.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertSavedGraphAbsent(context);
				});

		this.runner.withPropertyValues(
				"pinpop.saved-place-card.enabled=true",
				"pinpop.auth.enabled=true",
				"pinpop.auth.serving-enabled=true")
				.withUserConfiguration(PersistenceDependencies.class,
						SavedPlaceCardApiBootstrapConfiguration.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertSavedGraphAbsent(context);
				});
	}

	@Test
	void capabilityOnComposesExactlyOneUseCaseAgainstExistingDependencies() {
		this.runner.withPropertyValues(
				"pinpop.saved-place-card.enabled=true",
				"pinpop.auth.enabled=true",
				"pinpop.auth.serving-enabled=true")
				.withUserConfiguration(AllDependencies.class,
						SavedPlaceCardApiBootstrapConfiguration.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(SavedPlaceCardBatchController.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(SavedPlaceCardPersistencePort.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(
							SavedPlaceCardVerificationService.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(SavePlaceCardBatchUseCase.class))
							.hasSize(1);
				});
	}

	private static void assertSavedGraphAbsent(
			org.springframework.context.ApplicationContext context) {
		assertThat(context.getBeanNamesForType(SavedPlaceCardPersistencePort.class)).isEmpty();
		assertThat(context.getBeanNamesForType(SavedPlaceCardVerificationService.class))
				.isEmpty();
		assertThat(context.getBeanNamesForType(SavePlaceCardBatchUseCase.class)).isEmpty();
	}

	@Configuration(proxyBeanMethods = false)
	static class PersistenceDependencies {

		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/unreachable");
		}

		@Bean
		JdbcClient jdbcClient(DataSource dataSource) {
			return JdbcClient.create(dataSource);
		}

		@Bean
		JdbcTransactionManager jdbcTransactionManager(DataSource dataSource) {
			return new JdbcTransactionManager(dataSource);
		}

		@Bean
		VerifyPlaceSaveProofUseCase verifyPlaceSaveProofUseCase() {
			return command -> new VerifyPlaceSaveProofResult.Rejected(
					VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE);
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class AllDependencies extends PersistenceDependencies {

		@Bean
		ResolveSessionUseCase resolveSessionUseCase() {
			return command -> new AccessSession(
					RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()),
					Channel.WEB, State.ACTIVE, false);
		}
	}
}
