package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs;
import com.pinpop.extraction.infrastructure.observability.LoggingProviderObservationSink;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorDiagnostic;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorParse;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class ApifyProviderErrorObservationTest {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();
	private static final CaptionAcquisitionProfile PROFILE =
			CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1;
	private static final String RUN = """
			{"data":{"id":"R7ForbidRun99","status":"SUCCEEDED","buildNumber":"3.1.24",
			"options":{"maxTotalChargeUsd":0.05},
			"stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
			"defaultDatasetId":"R7ForbidDataset99","defaultKeyValueStoreId":"R7ForbidStore99",
			"defaultRequestQueueId":"R7ForbidQueue99"}}
			""";

	@AfterEach void clearInterrupt() { Thread.interrupted(); }

	static Stream<Arguments> classifiedDatasets() {
		var cases = new ArrayList<Arguments>();
		cases.add(Arguments.of(dataset(null), ProviderErrorCode.NONE, ProviderErrorParse.ABSENT, null));
		cases.add(Arguments.of(dataset("null"), ProviderErrorCode.NONE, ProviderErrorParse.ABSENT, null));
		cases.add(Arguments.of(dataset("\"\""), ProviderErrorCode.NONE, ProviderErrorParse.EMPTY, "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED"));
		cases.add(Arguments.of(dataset("\"restricted_page\""), ProviderErrorCode.RESTRICTED_PAGE, ProviderErrorParse.CLASSIFIED, "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED"));
        cases.add(Arguments.of(dataset("\"not_found\""), ProviderErrorCode.NOT_FOUND, ProviderErrorParse.CLASSIFIED, "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED"));
		for (String error : List.of("R7_FORBIDDEN_PROVIDER_MESSAGE", " restricted_page", "RESTRICTED_PAGE",
				"restricted_page\n", "a".repeat(64), "é".repeat(32), "😀".repeat(16))) {
			cases.add(Arguments.of(dataset(MAPPER.writeValueAsString(error)), ProviderErrorCode.UNKNOWN,
					ProviderErrorParse.UNRECOGNIZED, "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED"));
		}
		for (String error : List.of("a".repeat(65), "é".repeat(32) + "a", "😀".repeat(16) + "a", "a".repeat(4096))) {
			cases.add(Arguments.of(dataset(MAPPER.writeValueAsString(error)), ProviderErrorCode.NONE,
					ProviderErrorParse.LIMIT_EXCEEDED, "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED"));
		}
		for (String error : List.of("\"\\uD800\"", "\"\\uDC00\"", "\"" + "a".repeat(65) + "\\uD800\"")) {
			cases.add(Arguments.of(dataset(error), ProviderErrorCode.NONE,
					ProviderErrorParse.INVALID_SHAPE, "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED"));
		}
		for (String error : List.of("7", "false", "{}", "[]")) {
			cases.add(Arguments.of(dataset(error), ProviderErrorCode.NONE,
					ProviderErrorParse.INVALID_SHAPE, "APIFY_RESULT_SHAPE_INVALID"));
		}
		for (String body : List.of("{}", "[7]", "[{\"error\":\"restricted_page\",\"unknownField\":\"R7_FORBIDDEN_PROVIDER_MESSAGE\"}]")) {
			cases.add(Arguments.of(body, ProviderErrorCode.NONE, ProviderErrorParse.INVALID_SHAPE, "APIFY_RESULT_SHAPE_INVALID"));
		}
		cases.add(Arguments.of("[]", ProviderErrorCode.NONE, ProviderErrorParse.INVALID_SHAPE, "APIFY_RESULT_EMPTY"));
		cases.add(Arguments.of("[{},{}]", ProviderErrorCode.NONE, ProviderErrorParse.INVALID_SHAPE, "APIFY_RESULT_FANOUT"));
		return cases.stream();
	}

	@ParameterizedTest @MethodSource("classifiedDatasets")
	void productionClientClassifiesWithoutChangingOutcomeCallsCleanupOrLeakingText(
			String dataset, ProviderErrorCode code, ProviderErrorParse parse, String reason) {
		var observations = new CopyOnWriteArrayList<ProviderObservation>();
		var requests = new CopyOnWriteArrayList<HttpRequest>();
		try (var logs = new CapturedPipelineLogs(LoggingProviderObservationSink.class)) {
			var sink = sink(observations);
			var result = acquire(client((request, cap) -> {
				requests.add(request);
				if (request.method().equals("POST")) return response(200, RUN);
				if (request.method().equals("GET")) {
					assertThat(cap).isEqualTo(128 * 1024);
					return response(200, dataset);
				}
				return response(204, "");
			}, sink), "R7_FORBIDDEN_PRINCIPAL", PROFILE);
			assertThat(result.acquisition().reasonCode()).isEqualTo(reason);
			assertThat(result.acquisition().retryable()).isFalse();
			assertThat(result.document() == null).isEqualTo(reason != null);
			assertThat(result.cleanup().status().name()).isEqualTo("SUCCEEDED");
			assertThat(requests).hasSize(6);
			assertThat(result.calls().runCreateCalls()).isOne();
			assertThat(result.calls().datasetCalls()).isOne();
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(4);
			assertThat(java.net.URLDecoder.decode(requests.get(1).uri().getRawQuery(), StandardCharsets.UTF_8))
					.isEqualTo("limit=2&fields=type,shortCode,caption,url,inputUrl,productType,displayUrl,error,errorDescription,requestErrorMessages");
			assertThat(observations.stream().filter(o -> o.stage() == ProviderObservation.Stage.ACQUISITION))
					.singleElement().extracting(ProviderObservation::providerError)
					.isEqualTo(new ProviderErrorDiagnostic(code, parse));
			assertThat(observations.stream().filter(o -> o.stage() == ProviderObservation.Stage.CLEANUP))
					.hasSize(5).allSatisfy(o -> assertThat(o.providerError()).isEqualTo(ProviderErrorDiagnostic.notEvaluated()));
			assertThat(logs.messages().stream().filter(m -> m.contains("event=PROVIDER_ERROR")))
					.singleElement().asString().contains("provider_error_code=" + code + " provider_error_parse=" + parse);
			logs.assertSafe();
		}
	}

	@Test void unevaluatedFailuresAndOtherProfilesNeverReadOrClassifyAnError() {
		for (String mode : List.of("create", "dataset-http", "invalid-json", "cap", "caption", "preview")) {
			var observations = new CopyOnWriteArrayList<ProviderObservation>();
			var result = acquire(client((request, cap) -> {
				if (request.method().equals("POST")) return response(mode.equals("create") ? 401 : 200, RUN);
				if (request.method().equals("GET")) {
					if (mode.equals("cap")) throw new ResponseTooLargeException();
					if (mode.equals("caption") || mode.equals("preview")) {
						assertThat(request.uri().getQuery()).doesNotContain("error");
						return response(200, dataset(null));
					}
					return response(mode.equals("dataset-http") ? 500 : 200,
							mode.equals("invalid-json") ? "{ invalid" : dataset("\"restricted_page\""));
				}
				return response(204, "");
			}, sink(observations)), "unevaluated-" + mode,
					mode.equals("caption") ? CaptionAcquisitionProfile.CAPTION_ONLY_V1
							: mode.equals("preview") ? CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2 : PROFILE);
			assertThat(observations.stream().filter(o -> o.stage() == ProviderObservation.Stage.ACQUISITION))
					.singleElement().extracting(ProviderObservation::providerError)
					.isEqualTo(ProviderErrorDiagnostic.notEvaluated());
			if (!mode.equals("create")) assertThat(result.cleanup().status().name()).isEqualTo("SUCCEEDED");
		}
	}

	@Test void cleanupFailureAndInterruptionRetainTheAcquisitionDiagnostic() {
		for (boolean interrupt : List.of(false, true)) {
			var observations = new CopyOnWriteArrayList<ProviderObservation>();
			var calls = new AtomicInteger();
			var result = acquire(client((request, cap) -> {
				calls.incrementAndGet();
				if (request.method().equals("POST")) return response(200, RUN);
				if (request.method().equals("GET")) return response(200, dataset("\"restricted_page\""));
				if (request.uri().getPath().contains("/datasets/")) {
					if (interrupt) { Thread.currentThread().interrupt(); throw new InterruptedException("R7_FORBIDDEN_STACK"); }
					return response(500, "R7_FORBIDDEN_PROVIDER_BODY");
				}
				return response(204, "");
			}, sink(observations)), "cleanup-diagnostic", PROFILE);
			assertThat(result.acquisition().reasonCode()).isEqualTo("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED");
			assertThat(result.cleanup().status().name()).isEqualTo("FAILED");
			assertThat(calls.get()).isEqualTo(7);
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(5);
			assertThat(observations.stream().filter(o -> o.stage() == ProviderObservation.Stage.ACQUISITION))
					.singleElement().extracting(ProviderObservation::providerError)
					.isEqualTo(new ProviderErrorDiagnostic(ProviderErrorCode.RESTRICTED_PAGE, ProviderErrorParse.CLASSIFIED));
			assertThat(Thread.interrupted()).isEqualTo(interrupt);
		}
	}

	@Test void sharedClientKeepsSequentialAndConcurrentRequestDiagnosticsSeparate() throws Exception {
		var observations = new CopyOnWriteArrayList<ProviderObservation>();
		var payload = new ThreadLocal<String>();
		var barrier = new AtomicReference<CountDownLatch>();
		var client = client((request, cap) -> {
			if (request.method().equals("POST")) return response(200, RUN);
			if (request.method().equals("GET")) {
				if (barrier.get() != null) {
					barrier.get().countDown();
					if (!barrier.get().await(5, TimeUnit.SECONDS)) throw new AssertionError("requests did not overlap");
				}
				return response(200, payload.get());
			}
			return response(204, "");
		}, sink(observations));
		payload.set(dataset("\"restricted_page\"")); acquire(client, "sequential-known", PROFILE);
		payload.set(dataset(null)); acquire(client, "sequential-success", PROFILE);
		barrier.set(new CountDownLatch(2));
		try (var executor = Executors.newFixedThreadPool(2)) {
			var known = executor.submit(() -> { payload.set(dataset("\"restricted_page\"")); return acquire(client, "parallel-known", PROFILE); });
			var unknown = executor.submit(() -> { payload.set(dataset("\"R7_FORBIDDEN_PROVIDER_MESSAGE\"")); return acquire(client, "parallel-unknown", PROFILE); });
			assertThat(known.get(10, TimeUnit.SECONDS).cleanup().status().name()).isEqualTo("SUCCEEDED");
			assertThat(unknown.get(10, TimeUnit.SECONDS).cleanup().status().name()).isEqualTo("SUCCEEDED");
		}
		assertDiagnostic(observations, "sequential-known", ProviderErrorCode.RESTRICTED_PAGE, ProviderErrorParse.CLASSIFIED);
		assertDiagnostic(observations, "sequential-success", ProviderErrorCode.NONE, ProviderErrorParse.ABSENT);
		assertDiagnostic(observations, "parallel-known", ProviderErrorCode.RESTRICTED_PAGE, ProviderErrorParse.CLASSIFIED);
		assertDiagnostic(observations, "parallel-unknown", ProviderErrorCode.UNKNOWN, ProviderErrorParse.UNRECOGNIZED);
	}

	@Test void loopbackHttpClientCarriesRestrictedCodeThroughAllCleanupIntoProductionLogger() throws Exception {
		try (var stub = new ApifyStubServer(); var http = java.net.http.HttpClient.newHttpClient();
				var logs = new CapturedPipelineLogs(LoggingProviderObservationSink.class)) {
			stub.enqueue(200, RUN); stub.enqueue(200, dataset("\"restricted_page\""));
			for (int n = 0; n < 4; n++) stub.enqueueNoContent();
			var client = new ApifyClient(stub.baseUri(), new JdkApifyHttpTransport(http), MAPPER,
					Clock.systemUTC(), System::nanoTime, new LoggingProviderObservationSink());
			assertThat(acquire(client, "loopback", PROFILE).cleanup().status().name()).isEqualTo("SUCCEEDED");
			assertThat(stub.requests()).hasSize(6);
			assertThat(logs.messages()).anyMatch(m -> m.contains("provider_error_code=restricted_page provider_error_parse=CLASSIFIED"));
			logs.assertSafe();
		}
	}

	private static void assertDiagnostic(List<ProviderObservation> observations, String id,
			ProviderErrorCode code, ProviderErrorParse parse) {
		assertThat(observations.stream().filter(o -> o.requestId().equals(id) && o.stage() == ProviderObservation.Stage.ACQUISITION))
				.singleElement().extracting(ProviderObservation::providerError).isEqualTo(new ProviderErrorDiagnostic(code, parse));
	}

	private static ProviderObservationSink sink(List<ProviderObservation> observations) {
		var logger = new LoggingProviderObservationSink();
		return observation -> { observations.add(observation); logger.record(observation); };
	}

	private static ApifyClient client(ApifyHttpTransport transport, ProviderObservationSink sink) {
		return new ApifyClient(URI.create("http://127.0.0.1:8081/v2"), transport, MAPPER, Clock.systemUTC(), System::nanoTime, sink);
	}

	private static ApifyAcquisitionResult acquire(ApifyClient client, String id, CaptionAcquisitionProfile profile) {
		var target = ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(CapturedPipelineLogs.URL)).url();
		return client.acquire(id, target, new ApifyConfiguration("R7_FORBIDDEN_CREDENTIAL", "3.1.24", new BigDecimal("0.05")), profile);
	}

	private static BoundedResponse response(int status, String body) {
		return new BoundedResponse(status, body.getBytes(StandardCharsets.UTF_8));
	}

	private static String dataset(String errorJson) {
		return "[{\"type\":\"Video\",\"shortCode\":\"" + CapturedPipelineLogs.SHORTCODE
				+ "\",\"caption\":\"R7_FORBIDDEN_CAPTION\",\"url\":\"" + CapturedPipelineLogs.URL
				+ "\",\"productType\":\"feed\"" + (errorJson == null ? "" : ",\"error\":" + errorJson) + "}]";
	}
}
