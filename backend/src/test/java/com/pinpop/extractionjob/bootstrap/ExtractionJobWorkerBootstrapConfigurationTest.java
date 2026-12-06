package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.RelayExtractionJobsUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.extractionjob.worker.ExtractionJobMaintenanceWorker;
import com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.ObjectMapper;

class ExtractionJobWorkerBootstrapConfigurationTest {

    @Test
    void workerProfileResolvesTheDeployedTikTokFlagsAndDefaultsOff() throws Exception {
        var caption = Map.of(
                "acquisition-enabled", "PINPOP_TIKTOK_ACQUISITION_ENABLED",
                "collection-authorized", "PINPOP_TIKTOK_COLLECTION_AUTHORIZED",
                "model-input-authorized", "PINPOP_TIKTOK_MODEL_INPUT_AUTHORIZED",
                "private-derived-display-authorized", "PINPOP_TIKTOK_PRIVATE_DERIVED_DISPLAY_AUTHORIZED");
        var ocr = Map.of(
                "enabled", "PINPOP_TIKTOK_CAROUSEL_OCR_ENABLED",
                "download-authorized", "PINPOP_TIKTOK_CAROUSEL_OCR_DOWNLOAD_AUTHORIZED",
                "recognition-authorized", "PINPOP_TIKTOK_CAROUSEL_OCR_RECOGNITION_AUTHORIZED",
                "model-input-authorized", "PINPOP_TIKTOK_CAROUSEL_OCR_MODEL_INPUT_AUTHORIZED",
                "private-derived-save-authorized", "PINPOP_TIKTOK_CAROUSEL_OCR_PRIVATE_DERIVED_SAVE_AUTHORIZED");
        var environment = new MockEnvironment();
        environment.setActiveProfiles("worker");
        new YamlPropertySourceLoader().load("worker", new ClassPathResource("application-worker.yml"))
                .forEach(environment.getPropertySources()::addLast);

        caption.keySet().forEach(property ->
                assertThat(environment.getProperty("pinpop.extraction.tiktok." + property)).isEqualTo("false"));
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokCarouselOcrAuthorized(environment)).isFalse();
        caption.values().forEach(name -> environment.setProperty(name, "true"));
        caption.keySet().forEach(property ->
                assertThat(environment.getProperty("pinpop.extraction.tiktok." + property)).isEqualTo("true"));
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokCarouselOcrAuthorized(environment)).isFalse();

        environment.setProperty("PINPOP_INSTAGRAM_SHARE_OCR_ENABLED", "true");
        ocr.values().forEach(name -> environment.setProperty(name, "true"));
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokCarouselOcrAuthorized(environment)).isTrue();
        environment.setProperty(ocr.get("private-derived-save-authorized"), "false");
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokCarouselOcrAuthorized(environment)).isFalse();
        assertThat(environment.getProperty("pinpop.extraction-job.instagram-share-ocr.enabled")).isEqualTo("true");
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokFallback(environment)).isNull();
    }

    @Test
    void carouselRequiresTheFeatureSwitchAndEachIndependentPhotoRight() {
        var names = java.util.List.of("enabled", "download-authorized", "recognition-authorized",
                "model-input-authorized", "private-derived-save-authorized");
        var prefix = "pinpop.extraction-job.tiktok-carousel-ocr.";
        var environment = new org.springframework.mock.env.MockEnvironment();
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokCarouselOcrAuthorized(environment)).isFalse();
        for (String name : names) environment.setProperty(prefix + name, "true");
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokCarouselOcrAuthorized(environment)).isTrue();
        for (String name : names) {
            environment.setProperty(prefix + name, "false");
            assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokCarouselOcrAuthorized(environment)).isFalse();
            environment.setProperty(prefix + name, "true");
        }
    }

	@Test
	void productionSchedulerDiscardsDelayedAndPeriodicTasksAfterShutdown() {
		var scheduler = (java.util.concurrent.ScheduledThreadPoolExecutor)
				new ExtractionJobWorkerBootstrapConfiguration().extractionJobMaintenanceScheduler();
		try {
			assertThat(scheduler.getExecuteExistingDelayedTasksAfterShutdownPolicy()).isFalse();
			assertThat(scheduler.getContinueExistingPeriodicTasksAfterShutdownPolicy()).isFalse();
		}
		finally { scheduler.shutdown(); }
	}

	private static final String KEY =
			"v1=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	@Test
	void commonPaidSwitchOffKeepsMaintenanceWithoutConsumerOrProviderGraph() {
		new ApplicationContextRunner()
				.withUserConfiguration(
						ExtractionJobWorkerBootstrapConfiguration.class,
						Dependencies.class)
				.withPropertyValues(
						"spring.profiles.active=worker",
						"pinpop.extraction-jobs.enabled=true",
						"pinpop.extraction-jobs.accepting-enabled=false",
						"pinpop.extraction-jobs.worker-enabled=true",
						"pinpop.paid-extraction.enabled=false",
						"pinpop.extraction-jobs.delivery-enabled=false",
						"pinpop.extraction-jobs.push-enabled=false",
						"pinpop.extraction-jobs.retention-authorized=false",
						"EXTRACTION_JOBS_DATA_KEYRING=" + KEY,
						"EXTRACTION_JOBS_DIGEST_KEYRING=" + KEY)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(ExtractionJobWorkerStore.class);
					assertThat(context).hasSingleBean(ExtractionJobMaintenanceWorker.class);
					assertThat(context).doesNotHaveBean(RunExtractionJobUseCase.class);
					assertThat(context).doesNotHaveBean(RelayExtractionJobsUseCase.class);
					assertThat(context).doesNotHaveBean(RabbitExtractionJobListener.class);
				});
	}

	@Test
	void pushSessionCheckUsesTheSameCurrentPolicyTupleInTheWorker() {
		AuthSessionPersistencePort sessions = mock(AuthSessionPersistencePort.class);
		UUID ownerId = UUID.randomUUID();
		UUID sessionId = UUID.randomUUID();
		when(sessions.nativeDeliverySessionDisposition(
				ownerId, sessionId, "terms-v1", "privacy-v1"))
				.thenReturn(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		MockEnvironment environment = new MockEnvironment()
				.withProperty("PINPOP_AUTH_TERMS_VERSION", "terms-v1")
				.withProperty("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");

		CheckNativeDeliverySessionUseCase useCase =
				new ExtractionJobWorkerBootstrapConfiguration()
						.extractionPushDeliverySessionUseCase(sessions, environment);

		assertThat(useCase.check(ownerId, sessionId))
				.isEqualTo(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		verify(sessions).nativeDeliverySessionDisposition(
				ownerId, sessionId, "terms-v1", "privacy-v1");
	}

	@Test
	void enabledWorkerFailsClosedWhenThePaidBudgetBindingIsMissing() {
		@SuppressWarnings("unchecked")
		ObjectProvider<PaidProviderBudgetReservation> budgets = mock(ObjectProvider.class);
		when(budgets.getIfAvailable()).thenReturn(null);
		ExtractionJobSettings settings = new ExtractionJobSettings(
				true, false, true, true, false, true, "private-extraction-result-24h-v1");

		assertThatThrownBy(() -> new ExtractionJobWorkerBootstrapConfiguration()
				.extractionJobWorkerStore(mock(JdbcClient.class),
						mock(JdbcTransactionManager.class), mock(ExtractionDataCipher.class),
						mock(ExtractionDigestKeys.class), mock(ObjectMapper.class), settings, budgets,
						com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.noOp(),new org.springframework.beans.factory.support.StaticListableBeanFactory().getBeanProvider(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.class),new org.springframework.beans.factory.support.StaticListableBeanFactory().getBeanProvider(com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort.class),
                        new org.springframework.beans.factory.support.StaticListableBeanFactory()
                            .getBeanProvider(com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.class),
                        new org.springframework.beans.factory.support.StaticListableBeanFactory()
                            .getBeanProvider(com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession.class),
                        new org.springframework.mock.env.MockEnvironment()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("requires paid provider budget");
	}

    @Test
    void tiktokFallbackRequiresTheVerifiedAccountGenerationCredentialAndProductCharge() throws Exception {
        String fixtureCredential = "synthetic-verified-credential";
        var digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(fixtureCredential.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var environment = new MockEnvironment()
                .withProperty("pinpop.extraction.tiktok.product-fallback-verified", "true")
                .withProperty("pinpop.extraction.tiktok.verified-account-scope", "synthetic-account")
                .withProperty("pinpop.extraction.tiktok.verified-account-generation", "2")
                .withProperty("pinpop.extraction.tiktok.product-fallback-max-charge-usd", "0.05")
                .withProperty("pinpop.apify-capacity.account-scope", "synthetic-account")
                .withProperty("pinpop.apify-capacity.generation", "2")
                .withProperty("pinpop.extraction.apify.api-token", fixtureCredential);
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokFallback(environment)).isNull();

        environment.setProperty("pinpop.extraction.tiktok.verified-credential-sha256", digest);
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokFallback(environment).maxChargeUsd())
                .isEqualByComparingTo("0.05");
        environment.setProperty("pinpop.extraction.apify.api-token", "synthetic-rotated-credential");
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokFallback(environment)).isNull();

        environment.setProperty("pinpop.extraction.apify.api-token", fixtureCredential);
        environment.setProperty("pinpop.apify-capacity.generation", "3");
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokFallback(environment)).isNull();

        environment.setProperty("pinpop.apify-capacity.generation", "2");
        environment.setProperty("pinpop.extraction.tiktok.product-fallback-max-charge-usd", "0.50");
        assertThat(ExtractionJobWorkerBootstrapConfiguration.tikTokFallback(environment)).isNull();
    }

	@Configuration(proxyBeanMethods = false)
	static class Dependencies {
		@Bean javax.sql.DataSource dataSource() { return mock(javax.sql.DataSource.class); }
		@Bean JdbcClient jdbcClient() { return mock(JdbcClient.class); }
		@Bean JdbcTransactionManager transactionManager() {
			return mock(JdbcTransactionManager.class);
		}
		@Bean ObjectMapper objectMapper() { return mock(ObjectMapper.class); }
		@Bean ScheduledExecutorService existingWorkerScheduler() {
			return mock(ScheduledExecutorService.class);
		}
		@Bean ExistingWorker existingWorker(ScheduledExecutorService scheduler) {
			return new ExistingWorker(scheduler);
		}
	}

	record ExistingWorker(ScheduledExecutorService scheduler) { }
}
