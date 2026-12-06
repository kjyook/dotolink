package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.opsobservability.application.service.RuntimeTelemetryService;
import com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.ProviderPreflight;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import com.pinpop.extraction.infrastructure.apify.ApifyClient;
import com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter;
import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.LoopbackOnlyApifyHttpTransport;
import com.pinpop.extraction.infrastructure.authorization.CurrentPublicDerivedPersistenceAuthorization;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = {
			"PINPOP_SOURCE_CONTEXT_CACHE_AUTHORIZATION_REGISTRY_VERSION=not-a-build",
			"PINPOP_SOURCE_CONTEXT_CACHE_AUTHORIZATION_HMAC_SECRET=malformed",
			"PINPOP_SOURCE_CONTEXT_CACHE_AUTHORIZATION_ENTRIES=malformed"
		})
class ExtractionBootstrapConfigurationTest {

	@Autowired
	private ConfigurableApplicationContext applicationContext;

	@Autowired
	private ExtractionProviderProperties properties;

	@Autowired
	private ProviderPreflight preflight;

	@Autowired
	private ProviderConcurrencyCoordinator concurrency;

	@Autowired
	private ApifyClient apifyClient;

	@Autowired
	private ApifyHttpTransport apifyHttpTransport;

	@Autowired
	private List<CaptionAcquisition> captionAcquisitions;

	@Autowired
	private List<NormalizeInstagramUrlUseCase> normalizers;

	@Autowired
	private List<OpenCaptionAcquisitionUseCase> captionAcquisitionUseCases;

	@Autowired
	private List<PlaceExtraction> placeExtractions;

	@Autowired
	private List<com.pinpop.extraction.application.port.out.DerivedPersistenceAuthorization>
			derivedPersistenceAuthorizations;

	@Test
	void bindsTheProductionSanitizedObservationSink() {
		assertThat(new ExtractionBootstrapConfiguration().providerObservationSink())
				.isInstanceOf(com.pinpop.extraction.infrastructure.observability
						.LoggingProviderObservationSink.class);
	}

	@Test
	void bootsDefaultOffWithBootstrapOwnedSinglePortBindingsAndNoOutboundStartupWork()
			throws Exception {
		assertThat(this.properties.isProvidersEnabled()).isFalse();
        assertThat(this.applicationContext.getBeansOfType(com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase.class)).isEmpty();
		assertThat(this.properties.getApify().isEnabled()).isFalse();
		assertThat(this.preflight.evaluate()).isInstanceOfSatisfying(
				ProviderPreflightResult.Rejected.class,
				rejected -> assertThat(rejected.acquisition().reasonCode())
					.isEqualTo("FEATURE_DISABLED"));
		var admitted = this.concurrency.acquireRequest(new RequestAdmissionCommand(
				ProviderRoute.PREVIEW,
				System.nanoTime() + Duration.ofSeconds(1).toNanos(),
				() -> false));
		assertThat(admitted).isInstanceOf(AdmissionResult.Granted.class);
		((AdmissionResult.Granted) admitted).lease().close();
		assertThat(this.apifyClient).isNotNull();
		assertThat(this.apifyHttpTransport)
			.isInstanceOf(LoopbackOnlyApifyHttpTransport.class);
		assertThat(this.captionAcquisitions).hasSize(1);
		assertThat(this.captionAcquisitions.getFirst())
			.isInstanceOf(ApifyCaptionAcquisitionAdapter.class);
		assertThat(this.normalizers).singleElement()
				.isInstanceOf(NormalizeInstagramUrlService.class);
		assertThat(this.captionAcquisitionUseCases).singleElement()
				.isInstanceOf(CaptionAcquisitionWorkflow.class);
		assertThat(this.placeExtractions).hasSize(1);
		assertThat(this.placeExtractions.getFirst())
			.isInstanceOf(ModelInferencePlaceExtractionBridge.class);
		assertThat(factoryBeanName("captionAcquisition"))
			.isEqualTo("extractionBootstrapConfiguration");
		assertThat(factoryBeanName("normalizeInstagramUrlUseCase"))
			.isEqualTo("extractionBootstrapConfiguration");
		assertThat(factoryBeanName("openCaptionAcquisitionUseCase"))
			.isEqualTo("extractionBootstrapConfiguration");
		assertThat(factoryBeanName("placeExtraction"))
			.isEqualTo("extractionBootstrapConfiguration");
		assertThat(this.derivedPersistenceAuthorizations).singleElement()
				.isInstanceOf(CurrentPublicDerivedPersistenceAuthorization.class)
				.satisfies(authorization -> {
					assertThat(authorization.ready()).isTrue();
					assertThat(authorization.authorize(
							new com.pinpop.extraction.application.port.out
									.DerivedPersistenceAuthorization.Command(
											"POST", "ABCde", "3.1.24", "3.1.24",
											"apify-instagram-caption-public-derived-cache-v1",
											com.pinpop.extraction.application.port.out
													.AcquisitionStatus.SUCCEEDED,
											com.pinpop.extraction.application.port.out
													.CleanupStatus.SUCCEEDED,
											com.pinpop.extraction.application.port.out
													.CaptionStatus.COLLECTED)))
							.isEqualTo(com.pinpop.extraction.application.port.out
									.DerivedPersistenceAuthorization.Decision
											.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED);
				});
		assertThat(this.applicationContext.containsBean(
				"derivedPersistenceAuthorizationProperties")).isFalse();

		var propertyBindingMethod = ExtractionBootstrapConfiguration.class
			.getDeclaredMethod("extractionProviderProperties");
		assertThat(propertyBindingMethod.isAnnotationPresent(ConfigurationProperties.class))
			.isTrue();
		assertThat(ExtractionProviderProperties.class
			.isAnnotationPresent(ConfigurationProperties.class)).isFalse();
	}

	@Test
	void testTransportRejectsTheProductionApifyOriginBeforeNetworkAccess() {
		HttpRequest request = HttpRequest
			.newBuilder(ApifyClient.PRODUCTION_BASE_URI.resolve("/actor-runs/run123"))
			.timeout(Duration.ofSeconds(1))
			.GET()
			.build();

		assertThatThrownBy(() -> this.apifyHttpTransport.send(request, 1024))
			.isInstanceOf(AssertionError.class)
			.hasMessage("test transport blocked a non-loopback provider request");
	}


	@Test
	void actualNoProfileApiAndEnabledWorkerGraphsBindTheSameSinkWithoutStartupRecords() {
		for (String profile : List.of("", "api", "worker")) for (boolean direct : List.of(false, true)) {
			try (var logs = new com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs(
					com.pinpop.extraction.infrastructure.observability.LoggingProviderObservationSink.class)) {
				new org.springframework.boot.test.context.runner.ApplicationContextRunner()
						.withUserConfiguration(ExtractionBootstrapConfiguration.class)
						.withBean(tools.jackson.databind.ObjectMapper.class, () -> tools.jackson.databind.json.JsonMapper.builder().build())
						.withBean(com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase.class,
								() -> org.mockito.Mockito.mock(com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase.class))
						.withBean(com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase.class,
								() -> org.mockito.Mockito.mock(com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase.class))
						.withBean(ProviderConcurrencyCoordinator.class, () -> org.mockito.Mockito.mock(ProviderConcurrencyCoordinator.class))
                        .withBean(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class, () -> org.mockito.Mockito.mock(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class))
						.withPropertyValues("spring.profiles.active=" + profile,
                                "pinpop.extraction.direct-acquisition-enabled=" + direct,
								"pinpop.extraction-jobs.enabled=true", "pinpop.extraction-jobs.worker-enabled=true",
								"pinpop.extraction.providers-enabled=true", "pinpop.extraction.apify.enabled=true",
								"pinpop.extraction.apify.api-token=synthetic-fixture",
								"pinpop.extraction.apify.actor-build=3.1.24", "pinpop.extraction.apify.max-total-charge-usd=0.05")
						.run(context -> {
							assertThat(context).hasNotFailed();
                            assertThat(context.getBeansOfType(com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase.class)).hasSize(profile.equals("worker") && direct ? 1 : 0);
							assertThat(context).hasSingleBean(com.pinpop.extraction.infrastructure.observability.ProviderObservationSink.class);
							var sink = context.getBean(com.pinpop.extraction.infrastructure.observability.ProviderObservationSink.class);
							assertThat(sink).isInstanceOf(com.pinpop.extraction.infrastructure.observability.LoggingProviderObservationSink.class);
							assertThat(org.springframework.test.util.ReflectionTestUtils.getField(context.getBean(ApifyClient.class), "observationSink")).isSameAs(sink);
							assertThat(logs.events()).isEmpty();
						});
			}
		}
	}

    @Test
    void independentPrivateDiagnosticsBindExactEnvFlagsAndApiWorkerRoleWithoutProviderCalls(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        temp = temp.toRealPath();
        var configuration = new ExtractionBootstrapConfiguration();
        var off = new org.springframework.mock.env.MockEnvironment();
        try (var diagnostics = configuration.apifyAcquisitionDiagnostics(off)) {
            assertThat(diagnostics.enabled()).isFalse();
        }
        for (String profile : List.of("", "api", "worker")) {
            var env = new org.springframework.mock.env.MockEnvironment();
            if (!profile.isEmpty()) env.setActiveProfiles(profile);
            var directory = temp.resolve(profile.isEmpty() ? "default-api" : profile);
            env.setProperty("PINPOP_APIFY_DIAGNOSTICS_ENABLED", "true");
            env.setProperty("PINPOP_APIFY_DIAGNOSTICS_DIRECTORY", directory.toString());
            try (var diagnostics = configuration.apifyAcquisitionDiagnostics(env)) {
                assertThat(diagnostics.enabled()).isTrue();
                diagnostics.capture(com.pinpop.extraction.infrastructure.diagnostics.ApifyDiagnosticProjection.project(
                        tools.jackson.databind.json.JsonMapper.builder().build().readTree("{\"error\":\"not_found\"}"), List.of()),
                        new com.pinpop.extraction.application.port.out.AcquisitionOutcome(
                                com.pinpop.extraction.application.port.out.AcquisitionStatus.FAILED,
                                "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED", false, List.of()),
                        new com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorDiagnostic(
                                com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode.NOT_FOUND,
                                com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorParse.CLASSIFIED));
                diagnostics.close();
                try (var files = java.nio.file.Files.list(directory)) {
                    var file = files.filter(f -> f.toString().endsWith(".jsonl")).findFirst().orElseThrow();
                    var record = tools.jackson.databind.json.JsonMapper.builder().build().readTree(java.nio.file.Files.readString(file));
                    assertThat(record.path("runtimeRole").stringValue()).isEqualTo(profile.equals("worker") ? "WORKER" : "API");
                }
            }
        }
        var invalid = new org.springframework.mock.env.MockEnvironment().withProperty("PINPOP_APIFY_DIAGNOSTICS_ENABLED", "true")
                .withProperty("PINPOP_APIFY_DIAGNOSTICS_DIRECTORY", "relative-path");
        try (var diagnostics = configuration.apifyAcquisitionDiagnostics(invalid)) { assertThat(diagnostics.enabled()).isFalse(); }
    }

	@Test
	void providerExecutorInheritsEachParentSamplingAndRestoresContextAfterSuccessAndFailure()
			throws Exception {
		try (var sink = new OtelRuntimeSignalSink("pinpop-api", "fixture", "local", 1,
				"", "", null, false)) {
			var actual = new RuntimeTelemetryService(sink, false);
			RuntimeTelemetry telemetry = org.mockito.Mockito.mock(RuntimeTelemetry.class,
					org.mockito.AdditionalAnswers.delegatesTo(actual));
			var restored = new LinkedBlockingQueue<Boolean>();
			org.mockito.Mockito.doAnswer(invocation -> {
				var binding = actual.attach(invocation.getArgument(0));
				return (RuntimeTelemetry.Binding) () -> {
					binding.close();
					restored.add(actual.capture() == null);
				};
			}).when(telemetry).attach(org.mockito.ArgumentMatchers.nullable(String.class));
			var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
			beans.addBean("telemetry", telemetry);
			try (var executor = new ExtractionBootstrapConfiguration().extractionProviderExecutor(
					this.placeExtractions.getFirst(), beans.getBeanProvider(RuntimeTelemetry.class))) {
				for (String flags : List.of("01", "00")) {
					String parent = "00-" + (flags.equals("01") ? "1" : "2").repeat(32)
							+ "-3333333333333333-" + flags;
					try (var caller = actual.attach(parent)) {
						var child = executor.submit(() -> {
							assertThat(Thread.currentThread().isVirtual()).isTrue();
							assertThat(actual.capture()).isEqualTo(parent);
							var provider = actual.begin(RuntimeTelemetry.Operation.PROVIDER_CALL,
									new RuntimeTelemetry.Fields("run_create", "provider", "apify", null), null, false);
							try { return provider.traceparent(); }
							finally { provider.finish("success"); }
						}).get(5, TimeUnit.SECONDS);
						assertThat(child).startsWith(parent.substring(0, 36)).endsWith("-" + flags)
								.isNotEqualTo(parent);
						assertThat(restored.poll(5, TimeUnit.SECONDS)).isTrue();
						assertThat(actual.capture()).isEqualTo(parent);
						var failed = executor.submit(() -> {
							assertThat(actual.capture()).isEqualTo(parent);
							throw new IllegalStateException("fixture failure");
						});
						assertThatThrownBy(() -> failed.get(5, TimeUnit.SECONDS))
								.isInstanceOf(ExecutionException.class)
								.hasCauseInstanceOf(IllegalStateException.class);
						assertThat(restored.poll(5, TimeUnit.SECONDS)).isTrue();
						assertThat(actual.capture()).isEqualTo(parent);
					}
					assertThat(actual.capture()).isNull();
				}
			}
		}
	}

	private String factoryBeanName(String beanName) {
		return this.applicationContext.getBeanFactory().getBeanDefinition(beanName)
			.getFactoryBeanName();
	}
}
