package com.pinpop.extraction.bootstrap;

import java.util.Map;
import java.math.BigDecimal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization;
import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.application.port.in.ExtractionRequestContextFactory;
import com.pinpop.extraction.application.port.in.ExtractionPreviewUseCase;
import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.ProviderPreflight;
import com.pinpop.extraction.application.service.ExtractionPreviewService;
import com.pinpop.extraction.application.service.CaptionAcquisitionPreflight;
import com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import com.pinpop.extraction.infrastructure.observability.LoggingProviderObservationSink;
import com.pinpop.extraction.infrastructure.apify.ApifyClient;
import com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter;
import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.JdkApifyHttpTransport;
import com.pinpop.extraction.infrastructure.authorization.CurrentPublicDerivedPersistenceAuthorization;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservationSink;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.runtime.bootstrap.ProviderPipelineRuntimeCondition;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.out.RemoteRunCapacity;
import com.pinpop.extraction.application.service.TikTokCaptionAcquisitionService;
import com.pinpop.extraction.infrastructure.apify.ApifyTikTokCaptionAcquisition;
import com.pinpop.extraction.infrastructure.publicdocument.TikTokPublicDocumentAcquisition;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import tools.jackson.databind.ObjectMapper;

/**
 * Owns extraction runtime composition. Constructing these beans performs no outbound call; the
 * default-off preflight and provider-phase lease still gate every provider request.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(ProviderPipelineRuntimeCondition.class)
public class ExtractionBootstrapConfiguration {

    @Bean(destroyMethod = "close")
    @Profile("worker")
    @ConditionalOnProperty(name = "pinpop.extraction.tiktok.acquisition-enabled", havingValue = "true")
    TikTokPublicDocumentAcquisition tiktokPublicDocumentAcquisition() {
        return new TikTokPublicDocumentAcquisition(Clock.systemUTC());
    }

    @Bean
    @Profile("worker")
    @ConditionalOnProperty(name = "pinpop.extraction.tiktok.acquisition-enabled", havingValue = "true")
    TikTokCaptionAcquisitionUseCase tiktokCaptionAcquisition(TikTokPublicDocumentAcquisition direct,
            ApifyHttpTransport transport, SharedRunCapacity shared,
            ProviderUsageObserver usage) {
        var clock = Clock.systemUTC();
        RemoteRunCapacity sharedOnly = (ticket, remaining) -> {
            if (shared.mode() != SharedRunCapacity.Mode.SHARED) throw new InterruptedException();
            var bound = shared.workerPermit(UUID.fromString(ticket));
            return new RemoteRunCapacity.Permit() {
                @Override public boolean start() {
                    return shared.mode() == SharedRunCapacity.Mode.SHARED && bound.start();
                }
                @Override public boolean interruptedBeforeDispatch() { return bound.interruptedBeforeDispatch(); }
                @Override public boolean dispatchResponseUnknown() { return bound.dispatchResponseUnknown(); }
                @Override public void notCreated() { bound.notCreated(); }
                @Override public void finish(boolean confirmed) { bound.finish(confirmed); }
                @Override public void close() { bound.close(); }
            };
        };
        var actor = new ApifyTikTokCaptionAcquisition(ApifyClient.PRODUCTION_BASE_URI, transport, clock,
                System::nanoTime, sharedOnly, usage);
        return new TikTokCaptionAcquisitionService(direct, actor, clock);
    }

    @Bean(destroyMethod="close")
    @org.springframework.context.annotation.Profile("worker")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="pinpop.extraction.direct-acquisition-enabled",havingValue="true")
    com.pinpop.extraction.infrastructure.publicdocument.InstagramPublicDocumentAcquisition instagramPublicDocumentAcquisition() {
        return new com.pinpop.extraction.infrastructure.publicdocument.InstagramPublicDocumentAcquisition(java.time.Clock.systemUTC());
    }
    @Bean
    @org.springframework.context.annotation.Profile("worker")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="pinpop.extraction.direct-acquisition-enabled",havingValue="true")
    com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase acquireCurrentPublicDocumentUseCase(
            com.pinpop.extraction.infrastructure.publicdocument.InstagramPublicDocumentAcquisition transport) {
        return new com.pinpop.extraction.application.service.AcquireCurrentPublicDocumentService(transport);
    }

    @Bean(destroyMethod="close")
    @org.springframework.context.annotation.Profile("worker")
    @ConditionalOnProperty(name="pinpop.extraction.direct-acquisition-enabled", havingValue="true")
    com.pinpop.extraction.infrastructure.publicdocument.InstagramOcrMediaSource instagramOcrMediaSource(
            com.pinpop.extraction.infrastructure.publicdocument.InstagramPublicDocumentAcquisition transport) {
        return new com.pinpop.extraction.infrastructure.publicdocument.InstagramOcrMediaSource(transport);
    }

    @Bean
    @org.springframework.context.annotation.Profile("worker")
    @ConditionalOnProperty(name="pinpop.extraction.direct-acquisition-enabled", havingValue="true")
    com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase instagramOcrMediaUseCase(
            com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition acquisition) {
        return new com.pinpop.extraction.application.service.InstagramOcrMediaService(acquisition);
    }

	@Bean
    @ConditionalOnMissingBean(ProviderUsageObserver.class)
    ProviderUsageObserver extractionProviderUsageObserver(ObjectProvider<ProviderTelemetry> telemetry, org.springframework.core.env.Environment environment) {
        ProviderTelemetry target=telemetry.getIfAvailable();
        if(target==null) return ProviderUsageObserver.noop();
        return ProviderUsageObserver.safe(new ProviderUsageObserver() {
            @Override public void activate(String operation,String model) { if (environment.getProperty("pinpop.extraction.providers-enabled", Boolean.class, false)
                        && environment.getProperty("pinpop.extraction.apify.enabled", Boolean.class, false)) target.activate("apify",operation,model); }
            @Override public Call open(String operation,String model) {
                ProviderTelemetry.Call call=target.open("apify",operation,model);
                return new Call() {
                    @Override public void dispatched() { call.dispatched(); }
                    @Override public void result(String outcome) { call.result(outcome); }
                    @Override public void usage(Map<String,BigDecimal> units,boolean complete,String state,BigDecimal usd) {
                        call.usage(units,complete,state,usd);
                    }
                };
            }
        });
    }


	@Bean
	@ConfigurationProperties("pinpop.extraction")
	ExtractionProviderProperties extractionProviderProperties() {
		return new ExtractionProviderProperties();
	}

	@Bean
	com.pinpop.extraction.application.port.out.DerivedPersistenceAuthorization
			derivedPersistenceAuthorization() {
		return new CurrentPublicDerivedPersistenceAuthorization();
	}

	@Bean
	AuthorizeDerivedPersistenceUseCase authorizeDerivedPersistenceUseCase(
			com.pinpop.extraction.application.port.out.DerivedPersistenceAuthorization registry) {
		return new AuthorizeDerivedPersistenceUseCase() {
			@Override
			public boolean ready() {
				return registry.ready();
			}

			@Override
			public DerivedPersistenceAuthorization authorize(Command command) {
				var handoff = command.acquisition();
				var document = handoff.document();
				if (document == null) {
					return DerivedPersistenceAuthorization.notAuthorized();
				}
				var provenance = document.provenance();
				var decision = registry.authorize(
						new com.pinpop.extraction.application.port.out
								.DerivedPersistenceAuthorization.Command(
									command.target().inputRouteKind().name(),
									command.target().shortcode(),
									provenance.configuredBuild(),
									provenance.returnedBuild(),
									provenance.profileVersion(),
									com.pinpop.extraction.application.port.out.AcquisitionStatus
											.valueOf(handoff.acquisition().status().name()),
									com.pinpop.extraction.application.port.out.CleanupStatus
											.valueOf(handoff.cleanup().status().name()),
									com.pinpop.extraction.application.port.out.CaptionStatus
											.valueOf(document.caption().status().name())));
				return new DerivedPersistenceAuthorization(
						DerivedPersistenceAuthorization.Decision.valueOf(decision.name()),
						DerivedPersistenceAuthorization.POLICY_VERSION);
			}
		};
	}

	@Bean
	CaptionAcquisitionPreflight captionAcquisitionPreflight(
			ExtractionProviderProperties properties) {
		return new ConfiguredCaptionAcquisitionPreflight(properties);
	}

	@Bean
	ConfiguredProviderPreflight providerPreflight(
			CaptionAcquisitionPreflight captionAcquisitionPreflight,
			CheckModelInferenceReadinessUseCase modelInferenceReadiness) {
		return new ConfiguredProviderPreflight(
				captionAcquisitionPreflight, modelInferenceReadiness);
	}

	@Bean
	@ConditionalOnMissingBean(ProviderObservationSink.class)
	ProviderObservationSink providerObservationSink() {
		return new LoggingProviderObservationSink();
	}

	@Bean
	ApifyHttpTransport apifyHttpTransport() {
		HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return new JdkApifyHttpTransport(httpClient);
	}

    @Bean
    com.pinpop.extraction.application.port.out.RemoteRunCapacity remoteRunCapacity(
            com.pinpop.apifycapacity.application.port.in.SharedRunCapacity shared,
            org.springframework.core.env.Environment environment) {
        final boolean worker = environment.matchesProfiles("worker");
        return (requestId, remaining) -> {
            com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Permit permit;
            if (worker) {
                if (shared.mode() == com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.LEGACY) {
                    permit = shared.legacyPermit();
                } else {
                java.util.UUID ticket;
                try { ticket = java.util.UUID.fromString(requestId); }
                catch (IllegalArgumentException | NullPointerException invalid) { ticket = null; }
                permit = shared.workerPermit(ticket);
                }
            } else {
                permit = shared.awaitApi(remaining);
            }
            final var bound = permit;
            return new com.pinpop.extraction.application.port.out.RemoteRunCapacity.Permit() {
                @Override public boolean start() { return bound.start(); }
                @Override public boolean interruptedBeforeDispatch() { return bound.interruptedBeforeDispatch(); }
                @Override public boolean dispatchResponseUnknown() { return bound.dispatchResponseUnknown(); }
                @Override public void notCreated() { bound.notCreated(); }
                @Override public void finish(boolean confirmed) { bound.finish(confirmed); }
                @Override public void close() { bound.close(); }
            };
        };
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(com.pinpop.extraction.infrastructure.diagnostics.ApifyAcquisitionDiagnostics.class)
    com.pinpop.extraction.infrastructure.diagnostics.ApifyAcquisitionDiagnostics apifyAcquisitionDiagnostics(
            org.springframework.core.env.Environment environment) {
        return new com.pinpop.extraction.infrastructure.diagnostics.PrivateApifyAcquisitionDiagnostics(
                environment.getProperty("PINPOP_APIFY_DIAGNOSTICS_ENABLED", "false"),
                environment.getProperty("PINPOP_APIFY_DIAGNOSTICS_DIRECTORY", ""),
                environment.matchesProfiles("worker")
                    ? com.pinpop.extraction.infrastructure.diagnostics.PrivateApifyAcquisitionDiagnostics.RuntimeRole.WORKER
                    : com.pinpop.extraction.infrastructure.diagnostics.PrivateApifyAcquisitionDiagnostics.RuntimeRole.API,
                Clock.systemUTC());
    }

	@Bean
	ApifyClient apifyClient(
			ObjectMapper objectMapper,
			ProviderObservationSink observationSink,
			ApifyHttpTransport apifyHttpTransport,
			ProviderUsageObserver usageObserver,
            com.pinpop.extraction.application.port.out.RemoteRunCapacity remoteRunCapacity,
            com.pinpop.extraction.infrastructure.diagnostics.ApifyAcquisitionDiagnostics diagnostics) {
		return new ApifyClient(
				ApifyClient.PRODUCTION_BASE_URI,
				apifyHttpTransport,
				objectMapper,
				Clock.systemUTC(),
				System::nanoTime,
				observationSink, usageObserver, remoteRunCapacity, diagnostics);
	}

	@Bean
	@ConditionalOnMissingBean(PlaceExtractionObservationSink.class)
	PlaceExtractionObservationSink placeExtractionObservationSink() {
		return PlaceExtractionObservationSink.noOp();
	}

	@Bean
	CaptionAcquisition captionAcquisition(
			ApifyClient apifyClient) {
		return new ApifyCaptionAcquisitionAdapter(apifyClient);
	}

	@Bean
	NormalizeInstagramUrlUseCase normalizeInstagramUrlUseCase() {
		return new NormalizeInstagramUrlService();
	}

	@Bean
	CaptionAcquisitionWorkflow openCaptionAcquisitionUseCase(
			CaptionAcquisitionPreflight captionAcquisitionPreflight,
			ProviderConcurrencyCoordinator concurrency,
			CaptionAcquisition captionAcquisition,
			ExecutorService extractionProviderExecutor) {
		return new CaptionAcquisitionWorkflow(
				captionAcquisitionPreflight,
				concurrency,
				captionAcquisition,
				extractionProviderExecutor);
	}

	@Bean
	PlaceExtraction placeExtraction(
			RunStructuredPromptUseCase runStructuredPrompt,
			ObjectMapper objectMapper,
			PlaceExtractionObservationSink observationSink) {
		return new ModelInferencePlaceExtractionBridge(
				runStructuredPrompt, objectMapper, observationSink);
	}

	@Bean
	@ConditionalOnMissingBean(ExtractionRequestContextFactory.class)
	ExtractionRequestContextFactory extractionRequestContextFactory() {
		return ExtractionRequestContext::startDefault;
	}

	/**
	 * The bridge dependency fixes reverse shutdown order: provider tasks drain before the
	 * extraction adapter and, through its composition chain, before the capability's transport —
	 * the bridge is created after the run use case, which resolves its transport while being
	 * composed, so reverse destruction closes this executor first and that transport last.
	 */
	@Bean(destroyMethod = "close")
	ExecutorService extractionProviderExecutor(PlaceExtraction lifecycleDependency,
			ObjectProvider<RuntimeTelemetry> telemetry) {
		RuntimeTelemetry traces = telemetry.getIfAvailable(RuntimeTelemetry::none);
		var threads = Thread.ofVirtual().name("pinpop-extraction-provider-", 0).factory();
		return Executors.newThreadPerTaskExecutor(task -> {
			// This executor creates each thread in its submitting caller, before the handoff.
			String parent = traces.capture();
			return threads.newThread(() -> {
				try (var binding = traces.attach(parent)) {
					task.run();
				}
			});
		});
	}

	@Bean
	ExtractionPreviewUseCase extractionPreviewUseCase(
			ProviderPreflight preflight,
			CaptionAcquisitionWorkflow captionAcquisitionWorkflow,
			PlaceExtraction placeExtraction,
			ExecutorService extractionProviderExecutor,
			ProviderConcurrencyCoordinator concurrency) {
		return new ExtractionPreviewService(
				preflight,
				captionAcquisitionWorkflow,
				placeExtraction,
				extractionProviderExecutor,
				concurrency);
	}
}
