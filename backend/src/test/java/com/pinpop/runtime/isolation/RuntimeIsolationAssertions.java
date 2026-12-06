package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import com.pinpop.extraction.bootstrap.ExtractionBootstrapConfiguration;
import com.pinpop.health.bootstrap.HealthBootstrapConfiguration;
import com.pinpop.modelinference.bootstrap.ModelInferenceBootstrapConfiguration;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionBootstrapConfiguration;
import com.pinpop.worker.bootstrap.WorkerRabbitConnectionProbeConfiguration;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

final class RuntimeIsolationAssertions {

	private static final Set<String> API_PATHS = Set.of(
            "/api/v1/client-release-policy/ios",
            "/api/v3/extraction-source-capabilities",
            "/api/v3/naver-bookmark-imports/preview",
            "/api/v3/naver-bookmark-imports/resolve",
            "/api/v3/naver-bookmark-imports/save-batches",
            "/api/v3/saved-place-cards/enrichment-intents/query",
            "/api/v3/saved-place-cards/{cardId}/enrichment-intents/retry",
			"/api/v1/announcements",
			"/api/v1/announcements/{id}",
			"/api/v1/support/tickets",
			"/api/v1/support/tickets/{id}",
			"/api/v1/ops/capabilities",
			"/api/v1/ops/support/tickets",
			"/api/v1/ops/support/tickets/{id}",
			"/api/v1/ops/support/tickets/{id}/acknowledgement",
			"/api/v1/ops/support/tickets/{id}/reply",
			"/api/v1/ops/support/tickets/{id}/notification-retries",
			"/api/v1/ops/announcements",
			"/api/v1/ops/announcements/{id}",

            "/api/v3/saved-place-cards/from-map",
            "/api/v3/saved-place-cards/batch",
            "/api/v3/saved-place-cards/source-information-comparisons",
            "/api/v3/map-place-searches",
            "/api/v3/place-searches",
            "/api/v3/place-address-searches",
            "/api/v3/place-selection-proofs",
            "/api/v3/place-candidate-resolutions",
            "/api/v3/extraction-history",
            "/api/v3/extraction-history/sources/{sourceId}",
            "/api/v3/extraction-jobs",
            "/api/v3/extraction-jobs/{jobId}",
            "/api/v3/extraction-jobs/{jobId}/result",
            "/api/v3/extraction-jobs/{jobId}/retries",
            "/api/v3/extraction-jobs/{jobId}/dismissal",

			"/api/v1/health",
			"/api/v1/day-itineraries",
			"/api/v1/day-itineraries/{scheduleId}",
			"/api/v1/saved-place-courses",
			"/api/v1/saved-place-courses/{courseId}",
			"/api/v1/saved-place-schedules",
			"/api/v1/saved-place-schedules/{scheduleId}",
			"/api/v1/saved-place-schedules/calendar",
			"/api/v1/extraction-previews",
			"/api/v1/place-candidate-resolutions",
			"/api/v2/place-candidate-resolutions",
			"/api/v2/place-searches",
            "/api/v2/map-place-searches",
            "/api/v2/saved-place-cards/from-map",
            "/api/v2/saved-place-cards/{cardId}/visits",
            "/api/v2/saved-place-cards/{cardId}/visit-state",
            "/api/v2/place-address-searches",
            "/api/v2/place-candidate-resolutions/quality",
            "/api/v2/extraction-jobs",
            "/api/v2/extraction-jobs/{jobId}/retries",
            "/api/v2/extraction-jobs/{jobId}/result",
            "/api/v2/native-share-ingestions",
            "/api/v2/place-selection-proofs",
			"/api/v1/auth/bootstrap",
			"/api/v1/auth/apple/bootstrap",
			"/api/v1/auth/apple/login-attempts",
			"/api/v1/auth/apple/login-attempts/complete",
			"/api/v1/auth/kakao/native-capabilities",
			"/api/v1/auth/kakao/native-login-attempts",
			"/api/v1/auth/kakao/native-login-attempts/complete",
			"/api/v1/auth/csrf",
			"/api/v1/auth/native-sessions/confirm",
			"/api/v1/auth/me",
			"/api/v1/auth/session/refresh",
			"/api/v1/auth/policy-acceptances",
			"/api/v1/auth/sessions/current",
			"/api/v1/auth/sessions",
			"/api/v1/auth/account",
			"/api/v1/auth/providers/kakao/unlink-events",
			"/api/v1/saved-place-cards/batch",
            "/api/v2/saved-place-cards/batch",
                                "/api/v2/saved-place-cards/source-information-comparisons",
			"/api/v1/saved-place-cards",
			"/api/v1/saved-place-cards/*",
			"/api/v2/saved-place-cards",
            "/api/v2/saved-place-card-details/**",
            "/api/v2/saved-place-card-images/query",
			"/api/v2/saved-place-map-pins",
			"/api/v2/saved-place-walking-routes",
			"/api/v1/saved-place-cards/{cardId}/visit-plan",
			"/api/v1/saved-place-cards/{cardId}/visits",
			"/api/v1/saved-place-cards/{cardId}/visit-state",
			"/api/v2/saved-place-library",
            "/api/v2/saved-place-library/recent-visits",
			"/api/v2/saved-place-library/cards/{cardId}",
			"/api/v2/saved-place-library/cards/{cardId}/keywords",
			"/api/v2/saved-place-library/cards/{cardId}/favorite",
			"/api/v1/extraction-jobs",
			"/api/v1/extraction-jobs/{jobId}",
			"/api/v1/extraction-jobs/{jobId}/result",
			"/api/v1/extraction-jobs/{jobId}/retries",
			"/api/v1/extraction-jobs/{jobId}/dismissal",
			"/api/v1/native-share-ingestion/grants/{installationId}",
			"/api/v1/native-share-ingestions",
            "/api/v3/native-share-ingestions",
            "/api/v3/native-notifications/extractions",
            "/api/v3/native-notifications/extractions/summary",
            "/api/v3/native-notifications/resolutions",
            "/api/v3/native-notifications/extractions/{jobId}/read",
			"/api/v1/native-notifications/devices/{installationId}",
			"/api/v1/native-notifications/extractions",
			"/api/v1/native-notifications/extractions/summary",
			"/api/v1/native-notifications/resolutions",
			"/api/v1/native-notifications/extractions/{jobId}/read");

	private static final List<String> API_FEATURE_PACKAGE_PREFIXES = List.of(
            "com.pinpop.clientreleasepolicy.",
			"com.pinpop.announcements.api.",
			"com.pinpop.support.api.",
			"com.pinpop.announcements.bootstrap.AnnouncementApiConfiguration",
			"com.pinpop.support.bootstrap.SupportApiConfiguration",
			"com.pinpop.auth.bootstrap.operator.",

			"com.pinpop.extraction.",
			"com.pinpop.health.",
			"com.pinpop.modelinference.",
			"com.pinpop.placeresolution.",
			"com.pinpop.extractionjob.api.",
			"com.pinpop.extractionjob.bootstrap.ExtractionJobApi",
			"com.pinpop.extractionjob.bootstrap.NativeShareIngress",
			"com.pinpop.savedplacecard.",
			"com.pinpop.savedplacecourse.");

	private static final String[] API_INBOUND_TYPES = {
        "com.pinpop.placeresolution.api.bookmarkimport.NaverBookmarkImportController",
        "com.pinpop.savedplacecard.api.bookmarkimport.NaverBookmarkImportSaveController",
        "com.pinpop.savedplacecard.api.enrichmentintent.EnrichmentIntentController",
		"com.pinpop.announcements.api.AnnouncementController",
		"com.pinpop.support.api.SupportController",
		"com.pinpop.announcements.api.AnnouncementExceptionHandler",
		"com.pinpop.support.api.SupportExceptionHandler",
		"com.pinpop.announcements.api.AnnouncementHttpContext",
		"com.pinpop.support.api.SupportHttpContext",

        "com.pinpop.savedplacecard.api.NaverMapPlaceSaveController",
        "com.pinpop.savedplacecard.api.NaverPlaceBatchController",
        "com.pinpop.placeresolution.api.NaverManualPlaceSearchController",
        "com.pinpop.extractionjob.api.NaverExtractionNotificationController",
        "com.pinpop.extractionjob.api.ExtractionSourceCapabilitiesController",
        "com.pinpop.placeresolution.api.NaverMapPlaceSearchController",
        "com.pinpop.placeresolution.api.NaverSelectionProofController",
        "com.pinpop.placeresolution.api.NaverPlaceCandidateResolutionController",
		"com.pinpop.savedplacecourse.api.SavedPlaceCourseController",
		"com.pinpop.auth.api.account.KakaoUnlinkWebhookController",
		"com.pinpop.auth.api.session.AuthBootstrapController",
		"com.pinpop.auth.api.session.AuthSessionController",
		"com.pinpop.extraction.api.BoundedRequestBodyReader",
		"com.pinpop.extraction.api.ExtractionPreviewController",
		"com.pinpop.extraction.api.ExtractionPreviewRequestDecoder",
		"com.pinpop.health.api.HealthCheckController",
		"com.pinpop.extractionjob.api.ExtractionJobController",
		"com.pinpop.extractionjob.api.ExtractionNotificationController",
		"com.pinpop.extractionjob.api.NativeExtractionAccessController",
		"com.pinpop.extractionjob.api.NativeShareIngestionController",
		"com.pinpop.placeresolution.api.PlaceCandidateResolutionController",
		"com.pinpop.placeresolution.api.PlaceCandidateResolutionV2Controller",
		"com.pinpop.placeresolution.api.PlaceCandidateQualityController",
		"com.pinpop.placeresolution.api.ManualPlaceSearchController",
        "com.pinpop.placeresolution.api.MapPlaceSearchController",
        "com.pinpop.savedplacecard.api.MapPlaceSaveController",
        "com.pinpop.savedplacecard.api.visit.LocationVisitController",
		"com.pinpop.placeresolution.api.PlaceSelectionProofController",
		"com.pinpop.placeresolution.api.PlaceResolutionHttpRequestContextFactory",
		"com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader",
		"com.pinpop.placeresolution.api.PlaceResolutionRequestDecoder",
		"com.pinpop.savedplacecard.api.SavedPlaceCardBatchController",
		"com.pinpop.savedplacecard.api.query.SavedPlaceCardQueryController",
		"com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryController",
		"com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewController",
		"com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteController",
		"com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryController",
        "com.pinpop.savedplacecard.api.libraryux.RecentVisitsController"
	};

	private static final String[] WORKER_FORBIDDEN_GRAPH_TYPES = {
		"com.pinpop.announcements.application.port.in.AnnouncementUseCases",
		"com.pinpop.support.application.port.in.SupportUseCases",
		"com.pinpop.auth.application.port.in.operator.OperatorAuthority",

        "com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase",
        "com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase",
        "com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase",
        "com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase",
        "com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase",
        "com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport",
        "com.pinpop.savedplacecard.application.port.in.NeutralLibraryCardUseCase",
        "com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase",
        "com.pinpop.placeresolution.application.port.in.NaverManualPlaceSearchUseCase",
        "com.pinpop.extractionjob.application.port.in.NaverExtractionNotificationUseCase",
        "com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase",
        "com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase",
        "com.pinpop.placeresolution.application.port.in.MapPlaceSearchUseCase",
        "com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase",
        "com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase",
        "com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase",
		"com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase",
		"com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRecentVisitsRepository",
		"com.pinpop.extraction.bootstrap.ExtractionProviderProperties",
		"com.pinpop.extraction.infrastructure.apify.ApifyClient",
		"com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter",
		"com.pinpop.extraction.infrastructure.apify.JdkApifyHttpTransport",
		"com.pinpop.extraction.application.port.in.ExtractionPreviewUseCase",
		"com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase",
		"com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase",
		"com.pinpop.modelinference.bootstrap.ModelInferenceProperties",
		"com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport",
		"com.pinpop.modelinference.infrastructure.gemini.JdkGeminiHttpTransport",
		"com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase",
		"com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase",
		"com.pinpop.placeresolution.bootstrap.PlaceResolutionProperties",
		"com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport",
		"com.pinpop.placeresolution.infrastructure.kakao.KakaoPlaceLookupAdapter",
		"com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase",
		"com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2UseCase",
		"com.pinpop.savedplacecard.application.port.in.query.libraryv2"
				+ ".ListSavedPlaceLibraryCardsUseCase",
		"com.pinpop.savedplacecard.application.port.in.query.mappreviewv2"
				+ ".ListSavedPlaceMapPreviewsUseCase",
		"com.pinpop.savedplacecard.bootstrap.database.mappreviewv2"
				+ ".SavedPlaceMapPreviewReadiness",
		"com.pinpop.savedplacecard.application.port.in.route.walkingv1"
				+ ".FindSavedPlaceWalkingRouteUseCase",
		"com.pinpop.savedplacecard.infrastructure.route.walkingv1"
				+ ".KakaoWalkingDirectionsAdapter"
	};

	private static final Set<String> ROUTINE_ONLY_SAVED_PLACE_TYPES = Set.of(
			"com.pinpop.savedplacecard.bootstrap.database.libraryv2"
					+ ".SavedPlaceLibraryV2RoutinePrivilegeConfiguration",
			"com.pinpop.savedplacecard.bootstrap.database.libraryv2"
					+ ".SavedPlaceLibraryV2RoutinePrivilegeRequirement");

	private static final String[] DEFAULT_OFF_PLACE_ENRICHMENT_TYPES = {
		"com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase",
		"com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort",
		"com.pinpop.placeenrichment.worker.consumer.RabbitPlaceEnrichmentListener",
		"com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerHoldRecovery"
	};

	private static final String[] AUTH_OPERATIONS_TYPES = {
		"com.pinpop.auth.bootstrap.account.AuthWorkerAccountBootstrapConfiguration",
		"com.pinpop.auth.bootstrap.account.AuthUnlinkTopologyReadiness",
		"com.pinpop.auth.worker.account.RabbitUnlinkListener",
		"com.pinpop.auth.worker.account.AuthOperationsWorker",
		"com.pinpop.auth.worker.account.AuthOperationsInitialSweepReadiness",
		"com.pinpop.auth.bootstrap.operations.AuthOperationsRuntimeReadiness",
		"com.pinpop.auth.bootstrap.operations.AuthOperationsHealthIndicator"
	};

	private RuntimeIsolationAssertions() {
	}

	static void assertApiRuntime(
			ConfigurableApplicationContext context,
			RequestMappingHandlerMapping mappings) {
		assertThat(customApiPaths(mappings)).containsExactlyInAnyOrderElementsOf(API_PATHS);
		assertThat(context.getBeanNamesForType(ExtractionBootstrapConfiguration.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(ModelInferenceBootstrapConfiguration.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(PlaceResolutionBootstrapConfiguration.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(HealthBootstrapConfiguration.class)).hasSize(1);
		for (String inboundType : API_INBOUND_TYPES) {
			assertBeanCount(context, inboundType, 1);
		}
		assertThat(context.getBeanNamesForType(WorkerRabbitConnectionProbeConfiguration.class))
				.isEmpty();
		assertThat(context.containsBean("workerRabbitConnectionProbe")).isFalse();
		for (String graphType : AUTH_OPERATIONS_TYPES) {
			assertBeanCount(context, graphType, 0);
		}
		for (String graphType : DEFAULT_OFF_PLACE_ENRICHMENT_TYPES) {
			assertBeanCount(context, graphType, 0);
		}
		for (String routineOnlyType : ROUTINE_ONLY_SAVED_PLACE_TYPES) {
			assertBeanCount(context, routineOnlyType, 1);
		}
	}

	static void assertWorkerRuntime(
			ConfigurableApplicationContext context,
			RequestMappingHandlerMapping mappings) {
		assertWorkerCoreRuntime(context, mappings);

		assertThat(context.getBeanNamesForType(DataSource.class)).isEmpty();
		assertThat(context.getBeanNamesForType(JdbcClient.class)).isEmpty();
		assertThat(context.getBeanNamesForType(PlatformTransactionManager.class)).isEmpty();
		for (String graphType : AUTH_OPERATIONS_TYPES) {
			assertBeanCount(context, graphType, 0);
		}
		assertThat(context.containsBean("authOperationsTaskScheduler")).isFalse();
		assertBeanCount(
				context,
				"com.pinpop.auth.bootstrap.database.PostgresqlAuthHealthIndicator",
				0);
	}

	static void assertWorkerAuthOperationsRuntime(
			ConfigurableApplicationContext context,
			RequestMappingHandlerMapping mappings) {
		assertWorkerCoreRuntime(context, mappings);

		assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(PlatformTransactionManager.class)).hasSize(1);
		assertBeanCount(
				context,
				"com.pinpop.auth.bootstrap.database.PostgresqlAuthHealthIndicator",
				1);
		assertThat(context.containsBean("postgresqlAuthHealthIndicator")).isTrue();
		for (String graphType : AUTH_OPERATIONS_TYPES) {
			assertBeanCount(context, graphType, 1);
		}
		assertThat(context.containsBean("authUnlinkDeclarables")).isTrue();
		assertThat(context.containsBean("authOperationsTaskScheduler")).isTrue();
		var listeners = context.getBean(
				org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry.class);
		assertThat(listeners.getListenerContainer(
				com.pinpop.auth.worker.account.RabbitUnlinkListener.LISTENER_ID)).isNotNull();
	}

	private static void assertWorkerCoreRuntime(
			ConfigurableApplicationContext context,
			RequestMappingHandlerMapping mappings) {
		assertThat(customApiPaths(mappings)).isEmpty();
		assertThat(context.getBeanNamesForType(ExtractionBootstrapConfiguration.class)).isEmpty();
		assertThat(context.getBeanNamesForType(ModelInferenceBootstrapConfiguration.class)).isEmpty();
		assertThat(context.getBeanNamesForType(PlaceResolutionBootstrapConfiguration.class)).isEmpty();
		assertThat(context.getBeanNamesForType(HealthBootstrapConfiguration.class)).isEmpty();
		for (String inboundType : API_INBOUND_TYPES) {
			assertBeanCount(context, inboundType, 0);
		}
		for (String graphType : WORKER_FORBIDDEN_GRAPH_TYPES) {
			assertBeanCount(context, graphType, 0);
		}
		for (String graphType : DEFAULT_OFF_PLACE_ENRICHMENT_TYPES) {
			assertBeanCount(context, graphType, 0);
		}
		for (String routineOnlyType : ROUTINE_ONLY_SAVED_PLACE_TYPES) {
			assertBeanCount(context, routineOnlyType, 1);
		}
		assertThat(productionApiFeatureBeanInventory(context))
				.describedAs("production API feature beans present in the Worker runtime")
				.isEmpty();
		assertThat(context.containsBean("extractionProviderExecutor")).isFalse();
		assertThat(context.containsBean("placeResolutionLookupExecutor")).isFalse();
		assertThat(context.getBeanNamesForType(WorkerRabbitConnectionProbeConfiguration.class))
				.hasSize(1);
		assertThat(context.containsBean("workerRabbitConnectionProbe")).isTrue();
	}

	private static Set<String> customApiPaths(RequestMappingHandlerMapping mappings) {
		return mappings.getHandlerMethods().keySet().stream()
				.flatMap(mapping -> mapping.getPatternValues().stream())
				.filter(path -> path.startsWith("/api/"))
				.collect(Collectors.toUnmodifiableSet());
	}

	private static Set<String> productionApiFeatureBeanInventory(
			ConfigurableApplicationContext context) {
		ConfigurableListableBeanFactory beanFactory = context.getBeanFactory();
		return Arrays.stream(beanFactory.getBeanDefinitionNames())
				.map(beanName -> registrationOwner(beanFactory, beanName))
				.filter(owner -> owner != null && !isTestClasspathType(owner))
				.map(Class::getName)
				.filter(typeName -> API_FEATURE_PACKAGE_PREFIXES.stream()
						.anyMatch(typeName::startsWith))
				.filter(typeName -> !ROUTINE_ONLY_SAVED_PLACE_TYPES.contains(typeName))
				.collect(Collectors.toUnmodifiableSet());
	}

	private static Class<?> registrationOwner(
			ConfigurableListableBeanFactory beanFactory, String beanName) {
		BeanDefinition definition = beanFactory.getBeanDefinition(beanName);
		String factoryBeanName = definition.getFactoryBeanName();
		if (factoryBeanName != null) {
			return beanFactory.getType(factoryBeanName);
		}
		Class<?> resolvedType = definition.getResolvableType().resolve();
		return resolvedType != null ? resolvedType : beanFactory.getType(beanName);
	}

	private static boolean isTestClasspathType(Class<?> type) {
		URL location = type.getProtectionDomain().getCodeSource() == null
				? null
				: type.getProtectionDomain().getCodeSource().getLocation();
		if (location == null) {
			return false;
		}
		String source = location.toExternalForm();
		return source.contains("/classes/java/test/") || source.contains("/test-classes/");
	}

	private static void assertBeanCount(
			ConfigurableApplicationContext context, String className, int expectedCount) {
		try {
			Class<?> type = Class.forName(className);
			assertThat(context.getBeanNamesForType(type))
					.describedAs("bean inventory for %s", className)
					.hasSize(expectedCount);
		}
		catch (ClassNotFoundException exception) {
			throw new AssertionError("inventory class is missing: " + className, exception);
		}
	}
}
