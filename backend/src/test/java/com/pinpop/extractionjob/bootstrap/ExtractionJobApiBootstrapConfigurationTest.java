package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobResultService;
import com.pinpop.placeresolution.application.port.in.IssueAsyncPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.in.ProjectAsyncPlaceResultUseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Service;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionBootstrapConfiguration;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.ObjectMapper;

class ExtractionJobApiBootstrapConfigurationTest {

	private final JdbcClient jdbc = mock(JdbcClient.class);
	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withBean(JdbcClient.class, () -> this.jdbc)
			.withBean(JdbcTransactionManager.class, () -> mock(JdbcTransactionManager.class))
			.withBean(ObjectMapper.class, ObjectMapper::new)
			.withPropertyValues(
					"spring.profiles.active=api",
					"pinpop.extraction-jobs.enabled=true",
					"pinpop.extraction-jobs.retention-authorized=true",
					"pinpop.extraction-jobs.retention-profile=private-extraction-result-24h-v1",
					"EXTRACTION_JOBS_DATA_KEYRING=v1=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
					"EXTRACTION_JOBS_DIGEST_KEYRING=v1=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void resultReaderDoesNotDependOnProofConfigurationRegistrationOrder(boolean proofFirst) {
		Class<?>[] configurations = proofFirst
				? new Class<?>[] {ProofConfiguration.class, ExtractionJobApiBootstrapConfiguration.class}
				: new Class<?>[] {ExtractionJobApiBootstrapConfiguration.class, ProofConfiguration.class};
		this.runner.withUserConfiguration(configurations).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(IssueAsyncPlaceSaveProofUseCase.class);
			assertThat(context).hasSingleBean(ExtractionJobResultUseCase.class);
			assertThat(context.getBean(ExtractionJobResultUseCase.class).read(null, null))
					.isEqualTo(new ExtractionJobResultUseCase.Rejected(
							ExtractionJobResultUseCase.Reason.NOT_FOUND));
			verifyNoInteractions(this.jdbc, context.getBean(IssueAsyncPlaceSaveProofUseCase.class));
		});
	}

	@Test
	void productionProofConfigurationRegisteredLaterWiresTheReadOnlyResultGraph() {
		DataSource dataSource = mock(DataSource.class);
		PlaceLookup lookup = mock(PlaceLookup.class);
		this.runner.withUserConfiguration(ExtractionJobApiBootstrapConfiguration.class,
						PlaceResolutionBootstrapConfiguration.class)
				.withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
				.withBean(DataSource.class, () -> dataSource)
				.withBean("postgresqlAuthHealthIndicator", HealthIndicator.class, () -> mock(HealthIndicator.class))
				.withBean(PlaceLookup.class, () -> lookup)
				.withBean(CollectionContextExtraction.class, () -> mock(CollectionContextExtraction.class))
				.withBean(ResolvePlaceCandidatesUseCase.class, () -> mock(ResolvePlaceCandidatesUseCase.class))
				.withBean(ProviderConcurrencyCoordinator.class, () -> mock(ProviderConcurrencyCoordinator.class))
				.withPropertyValues("pinpop.placeresolution.source-context-cache.enabled=true",
						"pinpop.placeresolution.save-proof.keys=v1=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
						"pinpop.placeresolution.save-proof.active-kid=v1")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(IssueAsyncPlaceSaveProofUseCase.class);
					assertThat(context.getBean(IssueAsyncPlaceSaveProofUseCase.class))
							.isInstanceOf(PlaceSaveProofV2Service.class);
					assertThat(context.getBean(ExtractionJobResultUseCase.class))
							.isInstanceOf(com.pinpop.extractionjob.application.service.ExtractionJobResultService.class);
					verifyNoInteractions(this.jdbc, dataSource, lookup);
				});
	}

	@Test
	void missingProofCapabilityRemainsUnavailableWithoutReadingPrivateData() {
		this.runner.withUserConfiguration(ExtractionJobApiBootstrapConfiguration.class).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(ExtractionJobResultUseCase.class);
			assertThat(context.getBean(ExtractionJobResultUseCase.class)
					.read(UUID.randomUUID(), UUID.randomUUID()))
					.isEqualTo(new ExtractionJobResultUseCase.Rejected(
							ExtractionJobResultUseCase.Reason.FEATURE_UNAVAILABLE));
			verifyNoInteractions(this.jdbc);
		});
	}

	@Test
	void retentionOffKeepsResultReaderForTerminalStateConvergence() {
		this.runner.withUserConfiguration(ExtractionJobApiBootstrapConfiguration.class, ProofConfiguration.class)
				.withPropertyValues("pinpop.extraction-jobs.retention-authorized=false")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean(ExtractionJobResultUseCase.class))
							.isInstanceOf(com.pinpop.extractionjob.application.service.ExtractionJobResultService.class);
					verifyNoInteractions(this.jdbc, context.getBean(IssueAsyncPlaceSaveProofUseCase.class));
				});
	}

	@Test
	void featureOffDoesNotRegisterResultReaderOrCipher() {
		this.runner.withUserConfiguration(ExtractionJobApiBootstrapConfiguration.class, ProofConfiguration.class)
				.withPropertyValues("pinpop.extraction-jobs.enabled=false")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).doesNotHaveBean(ExtractionDataCipher.class);
					assertThat(context).doesNotHaveBean(ExtractionJobResultUseCase.class);
					verifyNoInteractions(this.jdbc);
				});
	}

	@Test
	void workerProfileDoesNotRegisterApiResultReader() {
		this.runner.withUserConfiguration(ExtractionJobApiBootstrapConfiguration.class, ProofConfiguration.class)
				.withPropertyValues("spring.profiles.active=worker")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).doesNotHaveBean(ExtractionJobResultUseCase.class);
					verifyNoInteractions(this.jdbc);
				});
	}

	@Configuration(proxyBeanMethods = false)
	static class ProofConfiguration {
		@Bean
		IssueAsyncPlaceSaveProofUseCase asyncProofs() {
			return mock(IssueAsyncPlaceSaveProofUseCase.class);
		}

		@Bean
		ProjectAsyncPlaceResultUseCase asyncResultProjection() {
			return mock(ProjectAsyncPlaceResultUseCase.class);
		}
	}
}
