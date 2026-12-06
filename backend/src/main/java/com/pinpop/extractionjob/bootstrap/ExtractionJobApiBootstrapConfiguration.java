package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.security.SecureRandom;
import java.time.Clock;

import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.api.ExtractionJobController;
import com.pinpop.extractionjob.api.ExtractionSourceCapabilitiesController;
import com.pinpop.extractionjob.api.NativeExtractionAccessController;
import com.pinpop.extractionjob.api.NativeShareIngestionController;
import com.pinpop.extractionjob.api.ExtractionNotificationController;
import com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionNotificationService;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcNativeExtractionAccessService;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation;
import com.pinpop.extractionjob.application.service.ObservedNativeExtractionAccessService;
import com.pinpop.extractionjob.infrastructure.observability.MicrometerNativeExtractionAccessObservation;
import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.ReadTikTokAdmissionUseCase;
import com.pinpop.extractionjob.application.port.in.ReadYoutubeAdmissionUseCase;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcYoutubeAdmissionState;
import com.pinpop.extractionjob.application.port.in.ReadRecentPostExtractions;
import com.pinpop.extractionjob.application.port.in.ExtractionHistoryCursorSigner;
import com.pinpop.extractionjob.application.service.HmacExtractionHistoryCursorSigner;
import com.pinpop.extractionjob.application.service.ReadRecentPostExtractionsService;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcRecentPostExtractions;
import com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec;
import com.pinpop.extractionjob.application.service.ExtractionJobService;
import com.pinpop.extractionjob.application.service.ExtractionJobResultService;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.ExtractionKeyringParser;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcTikTokAdmissionState;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobResultService;
import com.pinpop.placeresolution.application.port.in.IssueAsyncPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.in.ProjectAsyncPlaceResultUseCase;
import tools.jackson.databind.ObjectMapper;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
@Import({ ExtractionJobController.class, ExtractionSourceCapabilitiesController.class, NativeExtractionAccessController.class,
		NativeShareIngestionController.class, ExtractionNotificationController.class,com.pinpop.extractionjob.api.NaverExtractionNotificationController.class })
public class ExtractionJobApiBootstrapConfiguration {
    @Bean
    @ConditionalOnBean(JdbcClient.class)
    ReadTikTokAdmissionUseCase readTikTokAdmission(JdbcClient jdbc, ExtractionJobSettings settings, Environment environment) {
        var admission = new JdbcTikTokAdmissionState(jdbc);
        return () -> settings.accepting() && flag(environment, "pinpop.placeresolution.naver.enabled") && admission.enabled();
    }

    @Bean
    @ConditionalOnBean(JdbcClient.class)
    ReadYoutubeAdmissionUseCase readYoutubeAdmission(JdbcClient jdbc, ExtractionJobSettings settings,
            Environment environment, ObjectProvider<YoutubeAdmissionPolicy> policies) {
        var admission = new JdbcYoutubeAdmissionState(jdbc);
        return () -> {
            var policy = policies.getIfAvailable();
            return policy != null && settings.accepting()
                    && flag(environment, "pinpop.placeresolution.naver.enabled") && admission.enabled() && policy.ready();
        };
    }

    @Bean com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverResultAuthority(ObjectProvider<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase> access){return NaverExtractionAuthorityFactory.create(access);}


    @Bean
    com.pinpop.extractionjob.application.port.out.ExtractionJobObservation extractionJobObservation(
            ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries,
            ObjectProvider<com.pinpop.opsobservability.application.port.in.RuntimeTelemetry> traces) {
        var registry = registries.getIfAvailable();
        return new TracingExtractionJobObservation(registry == null ? com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.noOp()
                : new com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobObservation(registry, "api"), traces.getIfAvailable(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry::none));
    }

    @Bean
    com.pinpop.extractionjob.application.port.in.ObserveExtractionJobAdmissionUseCase extractionJobAdmissionObservation(
            com.pinpop.extractionjob.application.port.out.ExtractionJobObservation observation) {
        return new com.pinpop.extractionjob.application.service.ExtractionJobAdmissionObservationService(observation);
    }

    @Bean
    @ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class})
    com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase extractionSelectionAuthority(
            JdbcClient jdbc, ExtractionJobSettings settings, JdbcTransactionManager transactionManager) {
        return new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionSelectionAuthority(
                jdbc, settings::retentionAuthorized, new TransactionTemplate(transactionManager));
    }

    @Bean
    @ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class, ExtractionDataCipher.class,
            com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase.class})
    com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase extractionSourceAuthority(
            JdbcClient jdbc, JdbcTransactionManager manager, ExtractionDataCipher cipher, ObjectMapper mapper,
            ExtractionJobSettings settings, com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase authority) {
        var service = new com.pinpop.extractionjob.application.service.ExtractionSourceAuthorityService(
                new JdbcExtractionJobResultService(jdbc, cipher, mapper, settings.retentionAuthorized()), authority);
        var transaction = new TransactionTemplate(manager); transaction.setReadOnly(true); transaction.setTimeout(1);
        return (owner, job, revision, budget) -> transaction.execute(status -> {
            jdbc.sql("select set_config('statement_timeout', :timeout, true)")
                    .param("timeout", Long.toString(Math.max(1, Math.min(750, budget)))).query(String.class).single();
            return service.read(owner, job, revision, budget);
        });
    }

	@Bean
	ExtractionJobSettings extractionJobSettings(Environment environment) {
		return new ExtractionJobSettings(
				flag(environment, "pinpop.extraction-jobs.enabled"),
				flag(environment, "pinpop.extraction-jobs.accepting-enabled")
						&& flag(environment, "pinpop.paid-extraction.enabled"),
				flag(environment, "pinpop.extraction-jobs.worker-enabled")
						&& flag(environment, "pinpop.paid-extraction.enabled"),
				flag(environment, "pinpop.extraction-jobs.delivery-enabled"),
				flag(environment, "pinpop.extraction-jobs.push-enabled"),
				flag(environment, "pinpop.extraction-jobs.retention-authorized"),
				environment.getProperty("pinpop.extraction-jobs.retention-profile", ""));
	}

	@Bean
	@ConditionalOnMissingBean(Clock.class)
	Clock extractionJobClock() { return Clock.systemUTC(); }

	@Bean
	@ConditionalOnMissingBean(NormalizeInstagramUrlUseCase.class)
	NormalizeInstagramUrlUseCase extractionJobUrlNormalizer() { return new NormalizeInstagramUrlService(); }

	@Bean
	@ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class})
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
	ExtractionDataCipher extractionDataCipher(Environment environment) {
		var parsed = ExtractionKeyringParser.parse(environment.getProperty("EXTRACTION_JOBS_DATA_KEYRING", ""));
		return new AesGcmExtractionDataCipher(parsed.keys(), parsed.activeKeyId(), new SecureRandom());
	}

	@Bean
	@ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class})
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
	ExtractionDigestKeys extractionDigestKeys(Environment environment) {
		var parsed = ExtractionKeyringParser.parse(environment.getProperty("EXTRACTION_JOBS_DIGEST_KEYRING", ""));
		return new InMemoryExtractionDigestKeys(parsed.keys(), parsed.activeKeyId());
	}

    @Bean
    @ConditionalOnBean(ExtractionDigestKeys.class)
    ExtractionHistoryCursorSigner extractionHistoryCursorSigner(ExtractionDigestKeys keys) {
        return new HmacExtractionHistoryCursorSigner(keys);
    }

    @Bean
    @ConditionalOnBean({JdbcClient.class, ExtractionDataCipher.class})
    ReadRecentPostExtractions readRecentPostExtractions(JdbcClient jdbc, ExtractionDataCipher cipher,
            ObjectMapper mapper, ExtractionJobSettings settings, NaverResultAuthority authority,
            ObjectProvider<NaverDurableSourceUseCase> durable) {
        var results = new JdbcExtractionJobResultService(jdbc, cipher, mapper, settings.retentionAuthorized())
                .withNaverAuthority(authority);
        var reader = new ReadRecentPostExtractionsService(new JdbcRecentPostExtractions(jdbc, authority), results, durable::getIfAvailable);
        return (owner, epoch, includeTikTok, after, limit, deadline) -> {
            if (!settings.enabled() || !settings.retentionAuthorized()) {
                throw new IllegalStateException("recent extraction history unavailable");
            }
            return reader.list(owner, epoch, includeTikTok, after, limit, deadline);
        };
    }

	@Bean
	@ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class,
			ExtractionDataCipher.class, ExtractionDigestKeys.class})
	ExtractionJobStore extractionJobStore(JdbcClient jdbc, JdbcTransactionManager transactionManager,
			ExtractionDataCipher cipher, ExtractionDigestKeys keys, Environment environment,ObjectProvider<com.pinpop.extractionjob.application.port.out.NaverResultAuthority> naver, org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext> traceContexts,
            ObjectProvider<YoutubeAdmissionPolicy> youtubePolicies) {
        return new JdbcExtractionJobStore(jdbc, new TransactionTemplate(transactionManager), cipher, keys,
                ExtractionBacklogConfiguration.from(environment), traceContexts.getIfAvailable(com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext::none))
            .withNaverAuthority(naver.getIfAvailable(com.pinpop.extractionjob.application.port.out.NaverResultAuthority::unavailable))
            .withYoutubeAdmission(youtubePolicies::getIfAvailable)
            .withAutomaticSaveAvailable(() -> environment.getProperty("pinpop.saved-place-card.enabled", Boolean.class, false));
	}

	@Bean
	@ConditionalOnBean({JdbcClient.class, ExtractionDataCipher.class,
			ExtractionDigestKeys.class})
	ExtractionJobKeyReferenceHealthIndicator extractionJobApiKeyReferenceHealthIndicator(
			JdbcClient jdbc, ExtractionDataCipher cipher, ExtractionDigestKeys keys) {
		return new ExtractionJobKeyReferenceHealthIndicator(jdbc, cipher, keys);
	}

	@Bean
	@ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class,
			ExtractionDataCipher.class, ExtractionDigestKeys.class,
			CheckNativeDeliverySessionUseCase.class})
	NativeExtractionAccessUseCase nativeExtractionAccessUseCase(JdbcClient jdbc,
			JdbcTransactionManager transactionManager, ExtractionDataCipher cipher,
			ExtractionDigestKeys keys, CheckNativeDeliverySessionUseCase sessions,
			Environment environment, ExtractionJobSettings settings,
			ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters) {
		String bundleId = environment.getProperty("APNS_BUNDLE_ID", "");
		String apnsEnvironment = environment.getProperty("APNS_ENVIRONMENT", "");
		if (settings.push() && (!bundleId.matches(
				"[A-Za-z0-9][A-Za-z0-9-]*(?:\\.[A-Za-z0-9][A-Za-z0-9-]*)+")
				|| !("SANDBOX".equals(apnsEnvironment)
						|| "PRODUCTION".equals(apnsEnvironment)))) {
			throw new IllegalArgumentException("APNs bundle/environment binding is malformed");
		}
		var meterRegistry = meters.getIfAvailable();
		var relief = new NativeExtractionAccessObservation.ReliefSignal();
		return new ObservedNativeExtractionAccessService(
				new JdbcNativeExtractionAccessService(jdbc, new TransactionTemplate(transactionManager),
						cipher, keys, sessions, new SecureRandom(), bundleId, apnsEnvironment, relief),
				meterRegistry == null ? NativeExtractionAccessObservation.NONE
						: new MicrometerNativeExtractionAccessObservation(meterRegistry), relief);
	}

	@Bean
	@ConditionalOnBean({JdbcClient.class, JdbcTransactionManager.class, ExtractionDigestKeys.class,
			CheckNativeDeliverySessionUseCase.class})
	ExtractionNotificationUseCase extractionNotificationUseCase(JdbcClient jdbc,
			JdbcTransactionManager transactionManager, ExtractionDigestKeys keys, Clock clock,
			CheckNativeDeliverySessionUseCase sessions, ExtractionJobSettings settings) {
		return new JdbcExtractionNotificationService(jdbc, new TransactionTemplate(transactionManager),
				keys, new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT), clock, sessions,
				settings.retentionAuthorized());
	}

    @Bean @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class,ExtractionDigestKeys.class,CheckNativeDeliverySessionUseCase.class})
    com.pinpop.extractionjob.application.port.in.NaverExtractionNotificationUseCase naverExtractionNotificationUseCase(JdbcClient jdbc,JdbcTransactionManager manager,ExtractionDigestKeys keys,Clock clock,CheckNativeDeliverySessionUseCase sessions,com.pinpop.extractionjob.application.port.out.NaverResultAuthority authority){
        var template=new JdbcExtractionNotificationService(jdbc,new TransactionTemplate(manager),keys,new ExtractionJobCursorCodec(keys,ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT),clock,sessions,true);
        return new com.pinpop.extractionjob.infrastructure.persistence.JdbcNaverExtractionNotificationService(jdbc,template,authority);
    }

	@Bean
	@ConditionalOnBean(ExtractionJobStore.class)
	@org.springframework.context.annotation.Primary
	ExtractionJobUseCase extractionJobUseCase(ExtractionJobStore store,
			NormalizeInstagramUrlUseCase normalizer, ExtractionDigestKeys keys, Clock clock,
			ExtractionJobSettings settings,
            Environment environment,
            ObjectProvider<com.pinpop.placeresolution.application.port.in.CheckPlaceCandidateRecoveryReadinessUseCase> readiness,
            com.pinpop.extractionjob.application.port.out.ExtractionJobObservation observation) {
		return new ExtractionJobService(store, normalizer, new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
				clock, settings.accepting(), settings.retentionAuthorized()).withQualityAcceptance(() -> flag(environment, "pinpop.placeresolution.quality-enabled") && readiness.getIfAvailable() != null && readiness.getIfAvailable().ready()).withObservation(observation);
	}

	@Bean
	@ConditionalOnBean({JdbcClient.class, ExtractionDataCipher.class})
	ExtractionJobResultUseCase extractionJobResultUseCase(
			JdbcClient jdbc, ExtractionDataCipher cipher, ObjectMapper mapper,
			ObjectProvider<IssueAsyncPlaceSaveProofUseCase> proofProviders,
			ObjectProvider<ProjectAsyncPlaceResultUseCase> projectionProviders,
			ExtractionJobSettings settings,
            ObjectProvider<com.pinpop.placeresolution.application.port.in.IssueQualityPlaceSaveProofUseCase> qualityProofs,
            ObjectProvider<com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase> naverProjections,
            ObjectProvider<com.pinpop.extractionjob.application.port.out.NaverResultAuthority> naverAuthority,ObjectProvider<ExtractionJobStore> jobs) {
		// Cross-feature definitions may be registered after this configuration's conditions.
		// Resolve the optional proof port during bean creation, after registration is complete.
		IssueAsyncPlaceSaveProofUseCase proofs = proofProviders.getIfAvailable();
		ProjectAsyncPlaceResultUseCase projections = projectionProviders.getIfAvailable();

		ExtractionJobResultStore store = new JdbcExtractionJobResultService(
				jdbc, cipher, mapper, settings.retentionAuthorized()).withNaverAuthority(naverAuthority.getIfAvailable(com.pinpop.extractionjob.application.port.out.NaverResultAuthority::unavailable));
        return (proofs==null||projections==null?new ExtractionJobResultService(store):new ExtractionJobResultService(store,projections,proofs)).withQuality(qualityProofs.getIfAvailable())
                .withNaver(naverProjections.getIfAvailable(),naverAuthority.getIfAvailable(),jobs.getIfAvailable());
	}

    @Bean @ConditionalOnBean(ExtractionJobStore.class)
    com.pinpop.extractionjob.application.port.in.NaverExtractionJobUseCase naverExtractionJobUseCase(ExtractionJobStore store,NormalizeInstagramUrlUseCase normalizer,ExtractionDigestKeys keys,Clock clock,ExtractionJobSettings settings,
            ObjectProvider<com.pinpop.extractionjob.application.port.out.NaverResultAuthority> authority,Environment environment,
            com.pinpop.extractionjob.application.port.out.ExtractionJobObservation observation){
        return new com.pinpop.extractionjob.application.service.NaverExtractionJobService(new ExtractionJobService(store,normalizer,new ExtractionJobCursorCodec(keys,ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),clock,settings.accepting(),settings.retentionAuthorized())
            .withObservation(observation)
            .forNaver(authority.getIfAvailable(com.pinpop.extractionjob.application.port.out.NaverResultAuthority::unavailable),()->flag(environment,"pinpop.placeresolution.naver.enabled")));
    }
    @Bean com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase readNaverExtractionSourceUseCase(ObjectProvider<ExtractionJobResultUseCase> results){
        return new com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase() {
            @Override public Source readNaverSource(java.util.UUID owner, java.util.UUID epoch, java.util.UUID job, long revision, long deadline) {
                return results.getIfAvailable() instanceof ExtractionJobResultService reader
                        ? reader.readNaverSource(owner, epoch, job, revision, deadline) : null;
            }
            @Override public Source readSource(java.util.UUID owner, java.util.UUID epoch, java.util.UUID job, long revision, long deadline) {
                return results.getIfAvailable() instanceof ExtractionJobResultService reader
                        ? reader.readSource(owner, epoch, job, revision, deadline) : null;
            }
            @Override public Source readSource(java.util.UUID owner, java.util.UUID epoch, java.util.UUID job, long revision, long deadline, SocialSourceContract contract) {
                return results.getIfAvailable() instanceof ExtractionJobResultService reader
                        ? reader.readSource(owner, epoch, job, revision, deadline, contract) : null;
            }
        };
    }

    @Bean @ConditionalOnBean(JdbcClient.class) com.pinpop.extractionjob.application.port.in.ReadExtractionCompletionUseCase readExtractionCompletion(
            JdbcClient jdbc,com.pinpop.extractionjob.application.port.out.NaverResultAuthority authority,org.springframework.jdbc.support.JdbcTransactionManager manager){
        return new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionCompletionReader(jdbc,authority,manager);
    }

	private static boolean flag(Environment environment, String key) {
		String value = environment.getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(key + " must be exact lowercase true or false");
		}
		return Boolean.parseBoolean(value);
	}

}
