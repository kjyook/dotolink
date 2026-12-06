package com.pinpop.placeresolution.livecalibration;

import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extraction.bootstrap.ConfiguredCaptionAcquisitionPreflight;
import com.pinpop.extraction.bootstrap.ExtractionBootstrapConfiguration;
import com.pinpop.extraction.bootstrap.ExtractionProviderProperties;
import com.pinpop.extraction.bootstrap.LocalProviderPhaseGate;
import com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter;
import com.pinpop.extraction.infrastructure.apify.ApifyClient;
import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.JdkApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.LiveCalibrationApifyTimingTransport;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.bootstrap.ConfiguredModelProvider;
import com.pinpop.modelinference.bootstrap.ModelInferenceBootstrapConfiguration;
import com.pinpop.modelinference.bootstrap.ModelInferenceProperties;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.gemini.JdkGeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService;
import com.pinpop.placeresolution.application.service.PlaceResolutionRuntimePolicy;
import com.pinpop.placeresolution.bootstrap.ModelInferenceCollectionContextBridge;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionBootstrapConfiguration;
import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoPlaceLookupAdapter;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoProtocol;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Manual test-classpath composition of the production application and provider adapters. */
final class LiveCalibrationComposition implements AutoCloseable {

	private final ExecutorService extractionExecutor;
	private final KakaoLookupDispatcher lookupDispatcher;
	private final GeminiHttpTransport geminiDelegate;
	private final KakaoHttpTransport kakaoDelegate;
	private final ResolvePlaceCandidatesUseCase resolver;
	private boolean closed;

	private LiveCalibrationComposition(
			ExecutorService extractionExecutor,
			KakaoLookupDispatcher lookupDispatcher,
			GeminiHttpTransport geminiDelegate,
			KakaoHttpTransport kakaoDelegate,
			ResolvePlaceCandidatesUseCase resolver) {
		this.extractionExecutor = extractionExecutor;
		this.lookupDispatcher = lookupDispatcher;
		this.geminiDelegate = geminiDelegate;
		this.kakaoDelegate = kakaoDelegate;
		this.resolver = resolver;
	}

	static LiveCalibrationComposition create(
			LiveCalibrationProtocol.ProviderConfig config,
			String apifyToken,
			String geminiKey,
			String kakaoKey,
			LiveCalibrationRunState state) {
		return create(
				config, apifyToken, geminiKey, kakaoKey, state,
				new Transports(
						productionBean(
								ExtractionBootstrapConfiguration.class,
								"apifyHttpTransport",
								JdkApifyHttpTransport.class),
						productionBean(
								ModelInferenceBootstrapConfiguration.class,
								"geminiHttpTransport",
								JdkGeminiHttpTransport.class),
						productionBean(
								PlaceResolutionBootstrapConfiguration.class,
								"kakaoHttpTransport",
								JdkKakaoHttpTransport.class)));
	}

	static LiveCalibrationComposition create(
			LiveCalibrationProtocol.ProviderConfig config,
			String apifyToken,
			String geminiKey,
			String kakaoKey,
			LiveCalibrationRunState state,
			Transports transports) {
		ObjectMapper objectMapper = JsonMapper.builder().build();
		NormalizeInstagramUrlService normalizer = new NormalizeInstagramUrlService();

		ExtractionProviderProperties extraction = new ExtractionProviderProperties();
		extraction.setProvidersEnabled(config.extractionProvidersEnabled());
		ExtractionProviderProperties.Apify apify = extraction.getApify();
		apify.setEnabled(config.apifyEnabled());
		apify.setApiToken(apifyToken);
		apify.setActorBuild(config.apifyActorBuild());
		apify.setMaxTotalChargeUsd(config.apifyMaxTotalChargeUsd());

		LiveCalibrationApifyTimingTransport timedApify =
				new LiveCalibrationApifyTimingTransport(
						transports.apify,
						new LiveCalibrationApifyTimingTransport.Listener() {
							@Override
							public Object before(
									LiveCalibrationApifyTimingTransport.Stage stage,
									boolean actorCreate) {
								return state.beforeApify(
										stage == LiveCalibrationApifyTimingTransport.Stage.ACQUISITION
												? LiveCalibrationRunState.ApifyStage.ACQUISITION
												: LiveCalibrationRunState.ApifyStage.CLEANUP,
										actorCreate);
							}

							@Override
							public void after(Object token, boolean exchangeSucceeded) {
								state.after((LiveCalibrationRunState.Dispatch) token,
										exchangeSucceeded);
						}
					});
		ApifyHttpTransport placeResolutionTimedApify = (request, capBytes) -> {
			if (!isSourcePreviewDatasetRead(request)) {
				return timedApify.send(request, capBytes);
			}
			Object token = state.beforeApify(LiveCalibrationRunState.ApifyStage.ACQUISITION, false);
			boolean succeeded = false;
			try {
				var response = transports.apify.send(request, capBytes);
				succeeded = true;
				return response;
			}
			finally {
				state.after((LiveCalibrationRunState.Dispatch) token, succeeded);
			}
		};
		ApifyClient apifyAdapter = new ApifyClient(
				ApifyClient.PRODUCTION_BASE_URI,
				placeResolutionTimedApify,
				objectMapper,
				Clock.systemUTC(),
				System::nanoTime,
				ProviderObservationSink.noOp());
		ExecutorService extractionExecutor = Executors.newThreadPerTaskExecutor(
				Thread.ofVirtual().name("pinpop-live-calibration-apify-", 0).factory());
		var concurrency =
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator();
		var captionPreflight = new ConfiguredCaptionAcquisitionPreflight(extraction);
		CaptionAcquisitionWorkflow acquisition = new CaptionAcquisitionWorkflow(
				captionPreflight,
				concurrency,
				new ApifyCaptionAcquisitionAdapter(apifyAdapter),
				extractionExecutor);

		ModelInferenceProperties inference = new ModelInferenceProperties();
		inference.setEnabled(config.modelInferenceEnabled());
		inference.getGemini().setApiKey(geminiKey);
		inference.getGemini().setBaseUri("");
		ConfiguredModelProvider modelProvider = new ConfiguredModelProvider(inference);
		GeminiModelTransport geminiTransport = new GeminiModelTransport(
				new GeminiExchange(LiveCalibrationTimedTransports.gemini(
						transports.gemini, state)),
				new NetworkntModelOutputSchemaValidator(),
				objectMapper);
		RunStructuredPromptUseCase prompt = LiveCalibrationTimedTransports.observingPrompt(
				new StructuredPromptService(
						Optional.of(geminiTransport), concurrency, System::nanoTime), state);

		KakaoPlaceLookupAdapter lookup = new KakaoPlaceLookupAdapter(
				LiveCalibrationTimedTransports.kakao(transports.kakao, state),
				KakaoProtocol.PRODUCTION_BASE_URI,
				kakaoKey);
		KakaoLookupDispatcher lookupDispatcher = new KakaoLookupDispatcher(
				lookup,
				concurrency,
				System::nanoTime,
				new KakaoLookupDispatcher.TaskLifecycleObserver() {
					@Override
					public void started() {
						LiveCalibrationLookupExecutor.beginDispatcherTask();
					}

					@Override
					public void terminal() {
						LiveCalibrationLookupExecutor.endDispatcherTask(state);
					}
				});
		var modelReadiness = new ModelInferenceReadinessService(modelProvider);
		ResolvePlaceCandidatesUseCase resolver = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(
						config.placeResolutionEnabled(), config.kakaoLocalEnabled(), true),
				normalizer,
				modelReadiness,
				acquisition,
				new ModelInferenceCollectionContextBridge(prompt),
				lookupDispatcher,
				concurrency);
		return new LiveCalibrationComposition(
				extractionExecutor, lookupDispatcher,
				transports.gemini, transports.kakao, resolver);
	}

	private static boolean isSourcePreviewDatasetRead(java.net.http.HttpRequest request) {
		String path = request.uri().getPath();
		return "GET".equals(request.method())
				&& path.contains("/datasets/")
				&& path.endsWith("/items")
				&& ("limit=2&fields="
						+ "type,shortCode,caption,url,inputUrl,productType,displayUrl")
						.equals(request.uri().getQuery());
	}

	record Transports(
			ApifyHttpTransport apify,
			GeminiHttpTransport gemini,
			KakaoHttpTransport kakao) {

		Transports {
			java.util.Objects.requireNonNull(apify, "apify");
			java.util.Objects.requireNonNull(gemini, "gemini");
			java.util.Objects.requireNonNull(kakao, "kakao");
		}
	}

	ResolvePlaceCandidatesUseCase resolver() {
		return this.resolver;
	}

	private static <T> T productionBean(
			Class<?> configurationType,
			String methodName,
			Class<T> expectedType) {
		try {
			Object configuration = configurationType.getConstructor().newInstance();
			var method = configurationType.getDeclaredMethod(methodName);
			if (method.getParameterCount() != 0 || !method.trySetAccessible()) {
				throw new ReflectiveOperationException();
			}
			return expectedType.cast(method.invoke(configuration));
		}
		catch (ReflectiveOperationException | ClassCastException exception) {
			throw new LiveCalibrationProtocol.ProtocolFailure(
					"production transport composition mismatch");
		}
	}

	@Override
	public void close() {
		if (!closeForCalibration()) {
			throw new LiveCalibrationProtocol.ProtocolFailure("provider resource drain failed");
		}
	}

	boolean closeForCalibration() {
		if (this.closed) {
			return true;
		}
		this.closed = true;
		return closeAll(
				this.lookupDispatcher,
				this.extractionExecutor,
				this.kakaoDelegate,
				this.geminiDelegate);
	}

	static boolean closeAll(AutoCloseable... resources) {
		boolean succeeded = true;
		for (AutoCloseable resource : resources) {
			try {
				resource.close();
			}
			catch (Exception | LinkageError failure) {
				succeeded = false;
			}
		}
		return succeeded;
	}
}
