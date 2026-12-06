package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistencePort;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

class SavedPlaceCardPersistenceBootstrapConfigurationTest {

    @Test void onlyExplicitLegacyProfilesPermitLegacyProviderWrites() {
        var environment=new org.springframework.mock.env.MockEnvironment();assertThat(SavedPlaceCardPersistenceBootstrapConfiguration.legacyProviderWrites(environment)).isTrue();
        for(String profile:java.util.List.of("LEGACY_V1","QUALITY_V2")){environment.setProperty("PINPOP_PLACE_PROFILE",profile);assertThat(SavedPlaceCardPersistenceBootstrapConfiguration.legacyProviderWrites(environment)).isTrue();}
        for(String profile:java.util.List.of("NAVER_V1","","unknown"," NAVER_V1")){environment.setProperty("PINPOP_PLACE_PROFILE",profile);assertThat(SavedPlaceCardPersistenceBootstrapConfiguration.legacyProviderWrites(environment)).isFalse();}
    }

	@Test
	void composesAgainstTheExistingJdbcClientAndTransactionManagerOnlyWhenAllExist() {
		new ApplicationContextRunner()
				.withUserConfiguration(
						Dependencies.class, ImportedPersistence.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(JdbcTransactionManager.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(SavedPlaceCardPersistencePort.class))
							.hasSize(1);
					assertThat(context.getBeanNamesForType(
							SavedPlaceCardVerificationService.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(SavePlaceCardBatchUseCase.class))
							.hasSize(1);
				});
	}

	@Test
	void missingProofVerifierCreatesNoSavedPlaceApplicationOrPersistenceBean() {
		new ApplicationContextRunner()
				.withUserConfiguration(
						JdbcOnlyDependencies.class,
						ImportedPersistence.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(SavedPlaceCardPersistencePort.class))
							.isEmpty();
					assertThat(context.getBeanNamesForType(
							SavedPlaceCardVerificationService.class)).isEmpty();
					assertThat(context.getBeanNamesForType(SavePlaceCardBatchUseCase.class))
							.isEmpty();
				});
	}

	@Configuration(proxyBeanMethods = false)
	@Import(SavedPlaceCardPersistenceBootstrapConfiguration.class)
	static class ImportedPersistence {
	}

	@Configuration(proxyBeanMethods = false)
	static class JdbcOnlyDependencies {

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
	}

	@Configuration(proxyBeanMethods = false)
	static class Dependencies extends JdbcOnlyDependencies {

		@Bean
		VerifyPlaceSaveProofUseCase verifyPlaceSaveProofUseCase() {
			return command -> new VerifyPlaceSaveProofResult.Rejected(
					VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE);
		}
	}
}
