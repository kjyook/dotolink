package com.pinpop.placeenrichment.infrastructure.tavily;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLHandshakeException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.FailureReason;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus;

class TavilyPlaceResearchAdapterTest {

	@Test
	void distinguishesRealEmptySearchResultsFromTextWithoutSupportedFacts() throws Exception {
		byte[] search = "{\"results\":[]}".getBytes(StandardCharsets.UTF_8);
		byte[] extract = validExtractResponse();
		List<TavilyTelemetry.Event> events = new CopyOnWriteArrayList<>();
		TavilyHttpTransport transport = (request, cap) -> json(200,
				request.uri().getPath().equals("/search") ? search : extract);
		var result = adapter(transport, events::add).research(request());
		assertThat(result.general().status()).isEqualTo(StageStatus.NOT_FOUND);
		assertThat(result.businessHours().status()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(events).anySatisfy(event -> {
			assertThat(event.operation()).isEqualTo(TavilyTelemetry.Operation.SEARCH_BASIC);
			assertThat(event.diagnostic()).isEqualTo(TavilyTelemetry.Diagnostic.EMPTY_RESULTS);
			assertThat(event.resultCount()).isZero();
			assertThat(event.validTextChannelCount()).isZero();
			assertThat(event.callCount()).isEqualTo(1);
		});
	}

	@Test
	void recordsTypedTransportDiagnosticsWithoutMessagesOrChangingRetryDecisions() throws Exception {
		record FailureCase(IOException exception, TavilyTelemetry.Diagnostic diagnostic, FailureReason reason) { }
		String sentinel = "private-transport-sentinel";
		var cases = List.of(
				new FailureCase(new HttpConnectTimeoutException(sentinel), TavilyTelemetry.Diagnostic.CONNECT_TIMEOUT,
						FailureReason.PROVIDER_TIMEOUT),
				new FailureCase(new HttpTimeoutException(sentinel), TavilyTelemetry.Diagnostic.REQUEST_TIMEOUT,
						FailureReason.PROVIDER_TIMEOUT),
				new FailureCase(new IOException(sentinel, new UnknownHostException(sentinel)),
						TavilyTelemetry.Diagnostic.DNS_FAILURE, FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE),
				new FailureCase(new IOException(sentinel, new UnresolvedAddressException()),
						TavilyTelemetry.Diagnostic.DNS_FAILURE, FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE),
				new FailureCase(new SSLHandshakeException(sentinel), TavilyTelemetry.Diagnostic.TLS_FAILURE,
						FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE),
				new FailureCase(new ConnectException(sentinel), TavilyTelemetry.Diagnostic.CONNECTION_FAILURE,
						FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE),
				new FailureCase(new IOException(sentinel), TavilyTelemetry.Diagnostic.TRANSPORT_IO_FAILURE,
						FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE));
		byte[] search = validSearchResponse();
		byte[] extract = validExtractResponse();
		for (String path : List.of("/search", "/extract")) {
			for (FailureCase failure : cases) {
				List<TavilyTelemetry.Event> events = new CopyOnWriteArrayList<>();
				TavilyHttpTransport transport = (request, cap) -> {
					if (request.uri().getPath().equals(path)) {
						throw failure.exception();
					}
					return json(200, request.uri().getPath().equals("/search") ? search : extract);
				};
				var result = adapter(transport, events::add).research(request());
				var failed = path.equals("/search") ? result.general() : result.businessHours();
				var sibling = path.equals("/search") ? result.businessHours() : result.general();
				assertThat(failed.failure().reason()).isEqualTo(failure.reason());
				assertThat(failed.failure().retryable()).isTrue();
				assertThat(failed.failure().retryAfterSeconds()).isEqualTo(60);
				assertThat(sibling.status()).isEqualTo(StageStatus.AVAILABLE);
				assertThat(events).hasSize(2).anySatisfy(event ->
						assertThat(event.diagnostic()).isEqualTo(failure.diagnostic()));
				assertThat(events).allSatisfy(event -> assertThat(event.callCount()).isEqualTo(1));
				assertThat(events.toString()).doesNotContain(sentinel, "UnknownHostException", "SSLHandshakeException");
			}
		}
	}

	@Test
	void transportCauseInspectionIsCycleSafeDepthBoundedAndDoesNotInferFromMessages() {
		IOException first = new IOException("TLS DNS 429 connection reset");
		IOException second = new IOException("private-cause-sentinel");
		first.initCause(second);
		second.initCause(first);
		assertThat(TavilyPlaceResearchAdapter.transportDiagnostic(first))
				.isEqualTo(TavilyTelemetry.Diagnostic.TRANSPORT_IO_FAILURE);
		Throwable deep = new UnknownHostException("private-host-sentinel");
		for (int index = 0; index < 8; index++) {
			deep = new IOException("private-wrapper-sentinel", deep);
		}
		assertThat(TavilyPlaceResearchAdapter.transportDiagnostic(deep))
				.isEqualTo(TavilyTelemetry.Diagnostic.TRANSPORT_IO_FAILURE);
		assertThat(TavilyPlaceResearchAdapter.transportDiagnostic(new InterruptedException("private")))
				.isEqualTo(TavilyTelemetry.Diagnostic.TRANSPORT_INTERRUPTED);
		assertThat(TavilyPlaceResearchAdapter.transportDiagnostic(new Exception("DNS TLS 429")))
				.isEqualTo(TavilyTelemetry.Diagnostic.TRANSPORT_UNCLASSIFIED);
	}

	@Test
	void localStageFailuresAreNotRetryableTimeoutsAndDoNotDiscardTheOtherStage() throws Exception {
		byte[] search = validSearchResponse();
		byte[] extract = validExtractResponse();
		for (String failedPath : List.of("/search", "/extract")) {
			for (boolean initializationError : List.of(false, true)) {
				List<TavilyTelemetry.Event> events = new CopyOnWriteArrayList<>();
				TavilyHttpTransport transport = (request, cap) -> {
					if (request.uri().getPath().equals(failedPath)) {
						if (initializationError) {
							throw new ExceptionInInitializerError("private-source-sentinel");
						}
						throw new IllegalStateException("private-source-sentinel");
					}
					return json(200, request.uri().getPath().equals("/search") ? search : extract);
				};
				PlaceResearchTypes.Result result = adapter(transport, events::add).research(request());
				var failed = failedPath.equals("/search") ? result.general() : result.businessHours();
				var sibling = failedPath.equals("/search") ? result.businessHours() : result.general();
				assertThat(failed.failure().reason()).isEqualTo(FailureReason.PROVIDER_RESPONSE_INVALID);
				assertThat(failed.failure().retryable()).isFalse();
				assertThat(sibling.status()).isEqualTo(StageStatus.AVAILABLE);
				assertThat(events).hasSize(2).anySatisfy(event -> {
					assertThat(event.diagnostic()).isEqualTo(TavilyTelemetry.Diagnostic.NORMALIZATION_FAILURE);
					assertThat(event.reason()).isEqualTo(TavilyTelemetry.Reason.PROVIDER_RESPONSE_INVALID);
				});
				assertThat(events.toString()).doesNotContain("private-source-sentinel");
			}
		}
	}

	@Test
	void researchCompositionReportsExactExtractNormalizationFailure() {
		List<TavilyTelemetry.Event> events = new CopyOnWriteArrayList<>();
		TavilyHttpTransport transport = (request, cap) -> {
			throw new IllegalStateException("private-source-sentinel");
		};
		var result = adapter(transport, events::add).researchBusinessHours(request());

		assertThat(result.failure().reason()).isEqualTo(FailureReason.PROVIDER_RESPONSE_INVALID);
		assertThat(result.failure().retryable()).isFalse();
		assertThat(events).singleElement().satisfies(event -> {
			assertThat(event.operation()).isEqualTo(TavilyTelemetry.Operation.EXTRACT_ADVANCED);
			assertThat(event.diagnostic()).isEqualTo(TavilyTelemetry.Diagnostic.NORMALIZATION_FAILURE);
		});
		assertThat(events.toString()).doesNotContain("private-source-sentinel");
	}

	@Test
	void missingOrNullExtractContentIsNotAProtocolFailure() throws Exception {
		byte[] search = validSearchResponse();
		for (String rawMember : List.of("", ",\"raw_content\":null")) {
			byte[] extract = ("{\"results\":[{\"url\":\"https://place.map.kakao.com/12345\""
					+ rawMember + "}]}").getBytes(StandardCharsets.UTF_8);
			List<TavilyTelemetry.Event> events = new CopyOnWriteArrayList<>();
			TavilyHttpTransport transport = (request, cap) -> json(200,
					request.uri().getPath().equals("/search") ? search : extract);
			var result = adapter(transport, events::add).research(request());
			assertThat(result.businessHours().status()).isEqualTo(StageStatus.NOT_FOUND);
			assertThat(events).anySatisfy(event -> {
				assertThat(event.operation()).isEqualTo(TavilyTelemetry.Operation.EXTRACT_ADVANCED);
				assertThat(event.diagnostic()).isEqualTo(TavilyTelemetry.Diagnostic.CONTENT_MISSING);
			});
		}
	}

	@Test
	void dispatchesExactSearchAndExtractInParallelWithoutLoopbackCredential() throws Exception {
		byte[] search = validSearchResponse();
		byte[] extract = validExtractResponse();
		ParallelTransport transport = new ParallelTransport(search, extract);
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();
		var adapter = adapter(transport, telemetry::add);

		PlaceResearchTypes.Result result = adapter.research(request());

		assertThat(transport.parallelDispatch()).isTrue();
		assertThat(result.general().status()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(result.general().facts()).hasSize(4);
		assertThat(result.general().facts()).allSatisfy(fact -> fact.citations()
				.forEach(citation -> {
					assertThat(citation.sourceUrl()).doesNotContain("#");
					assertThat(citation.sourceTitle()).isEqualTo("카페 온");
					assertThat(citation.publishedAt()).isNull();
				}));
		assertThat(result.businessHours().status()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(result.businessHours().facts()).hasSize(1);
		assertThat(telemetry).hasSize(2)
			.extracting(TavilyTelemetry.Event::operation)
			.containsExactlyInAnyOrder(TavilyTelemetry.Operation.SEARCH_BASIC,
					TavilyTelemetry.Operation.EXTRACT_ADVANCED);
		assertThat(telemetry).allMatch(event -> event.callCount() == 1);
		assertThat(telemetry).allMatch(event -> event.provider()
				== TavilyTelemetry.Provider.TAVILY);

		HttpRequest searchRequest = transport.requests().get("/search");
		HttpRequest extractRequest = transport.requests().get("/extract");
		assertThat(searchRequest.headers().firstValue("Authorization")).isEmpty();
		assertThat(extractRequest.headers().firstValue("Authorization")).isEmpty();
		assertThat(searchRequest.timeout()).contains(java.time.Duration.ofSeconds(8));
		assertThat(extractRequest.timeout()).contains(java.time.Duration.ofSeconds(10));
		assertThat(body(searchRequest)).isEqualTo(
				"{\"query\":\"카페 온 서울특별시 마포구 어울마당로 12\","
				+ "\"topic\":\"general\",\"search_depth\":\"basic\",\"auto_parameters\":false,"
				+ "\"max_results\":5,\"include_answer\":false,"
				+ "\"include_raw_content\":\"markdown\",\"include_images\":false,"
				+ "\"include_image_descriptions\":false,\"include_favicon\":false,"
				+ "\"include_usage\":false,\"safe_search\":false,\"exact_match\":false,"
				+ "\"language\":\"ko\",\"filter_by_language\":false,"
				+ "\"country\":\"south korea\"}");
		assertThat(body(extractRequest)).isEqualTo(
				"{\"urls\":[\"https://place.map.kakao.com/12345\"],"
				+ "\"extract_depth\":\"advanced\",\"format\":\"markdown\","
				+ "\"include_images\":false,\"include_favicon\":false,"
				+ "\"include_usage\":true,\"timeout\":10}");
	}

	@Test
	@Timeout(value = 2, unit = TimeUnit.SECONDS)
	void totalDeadlineInterruptsBothCallsAndRecordsOnlyTimeoutOutcomes() {
		InterruptibleTransport transport = new InterruptibleTransport();
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();
		var adapter = new TavilyPlaceResearchAdapter(
				new TavilyEndpoint(URI.create("http://127.0.0.1:32123"), null),
				transport, telemetry::add, Duration.ofMillis(100));

		PlaceResearchTypes.Result result = adapter.research(request());

		assertThat(result.general().failure().reason())
			.isEqualTo(FailureReason.PROVIDER_TIMEOUT);
		assertThat(result.businessHours().failure().reason())
			.isEqualTo(FailureReason.PROVIDER_TIMEOUT);
		assertThat(transport.interruptedCalls()).isEqualTo(2);
		assertThat(telemetry).hasSize(2).allSatisfy(event -> {
			assertThat(event.outcome()).isEqualTo(TavilyTelemetry.Outcome.RETRY_PENDING);
			assertThat(event.reason()).isEqualTo(TavilyTelemetry.Reason.PROVIDER_TIMEOUT);
			assertThat(event.diagnostic()).isEqualTo(TavilyTelemetry.Diagnostic.ATTEMPT_DEADLINE);
			assertThat(event.callCount()).isEqualTo(1);
		});
	}

	@Test
	void classifiesStatusBeforeBodyAndHonorsBoundedRetryAfter() throws Exception {
		HttpHeaders headers = HttpHeaders.of(Map.of(
				"Retry-After", List.of("120")), (left, right) -> true);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? new TavilyBoundedResponse(429, headers, new byte[0])
				: json(200, validExtractResponse());

		PlaceResearchTypes.Result result = adapter(transport, TavilyTelemetry.noop())
				.research(request());

		assertThat(result.general().failure().reason())
			.isEqualTo(FailureReason.PROVIDER_RATE_LIMITED);
		assertThat(result.general().failure().retryable()).isTrue();
		assertThat(result.general().failure().retryAfterSeconds()).isEqualTo(120);
		assertThat(result.businessHours().status()).isEqualTo(StageStatus.AVAILABLE);
	}

	@Test
	void acceptsOnlyStrictImfFixdateRetryAfterValues() throws Exception {
		HttpHeaders strict = HttpHeaders.of(Map.of(
				"Date", List.of("Wed, 02 Sep 2026 01:02:03 GMT"),
				"Retry-After", List.of("Wed, 02 Sep 2026 01:04:03 GMT")),
				(left, right) -> true);
		TavilyHttpTransport valid = (request, cap) -> request.uri().getPath().equals("/search")
				? new TavilyBoundedResponse(429, strict, new byte[0])
				: json(200, validExtractResponse());

		assertThat(adapter(valid, TavilyTelemetry.noop()).research(request())
				.general().failure().retryAfterSeconds()).isEqualTo(120);

		HttpHeaders noncanonical = HttpHeaders.of(Map.of(
				"Date", List.of("Wed, 02 Sep 2026 01:02:03 GMT"),
				"Retry-After", List.of("Wed, 2 Sep 2026 01:04:03 GMT")),
				(left, right) -> true);
		TavilyHttpTransport invalid = (request, cap) -> request.uri().getPath().equals("/search")
				? new TavilyBoundedResponse(429, noncanonical, new byte[0])
				: json(200, validExtractResponse());

		assertThat(adapter(invalid, TavilyTelemetry.noop()).research(request())
				.general().failure().retryAfterSeconds()).isEqualTo(60);
	}

	@Test
	void acceptsSyntacticallyValidMediaParametersAndRejectsMalformedOnes() throws Exception {
		TavilyHttpTransport valid = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, validSearchResponse(),
						"application/json; charset=\"UTF-8\"; profile=\"a;b\"")
				: json(200, validExtractResponse());

		assertThat(adapter(valid, TavilyTelemetry.noop()).research(request()).general().status())
			.isEqualTo(StageStatus.AVAILABLE);

		TavilyHttpTransport malformed = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, validSearchResponse(),
						"application/json; charset=\"UTF-8")
				: json(200, validExtractResponse());

		assertThat(adapter(malformed, TavilyTelemetry.noop()).research(request())
				.general().failure().reason()).isEqualTo(FailureReason.PROVIDER_RESPONSE_INVALID);
	}

	@Test
	void mapsRedirectToPermanentPolicyFailureWithoutFollowingIt() throws Exception {
		TavilyHttpTransport transport = (request, cap) -> new TavilyBoundedResponse(
				302, HttpHeaders.of(Map.of("Location", List.of("https://evil.invalid")),
						(left, right) -> true), new byte[0]);

		PlaceResearchTypes.Result result = adapter(transport, TavilyTelemetry.noop())
				.research(request());

		assertThat(result.general().failure().reason())
			.isEqualTo(FailureReason.PROVIDER_POLICY_REJECTED);
		assertThat(result.general().failure().retryable()).isFalse();
		assertThat(result.businessHours().failure().reason())
			.isEqualTo(FailureReason.PROVIDER_POLICY_REJECTED);
	}

	@Test
	void classifiesRetryableStatusesForBothCallsWithoutParsingBodyMetadata()
			throws Exception {
		for (int status : List.of(429, 500)) {
			TavilyHttpTransport transport = (request, cap) -> new TavilyBoundedResponse(
					status, HttpHeaders.of(Map.of("Content-Type", List.of("text/plain")),
							(left, right) -> true), new byte[0]);

			PlaceResearchTypes.Result result = adapter(transport, TavilyTelemetry.noop())
				.research(request());
			FailureReason expected = status == 429 ? FailureReason.PROVIDER_RATE_LIMITED
					: FailureReason.PROVIDER_SERVER_ERROR;
			assertThat(result.general().failure().reason()).isEqualTo(expected);
			assertThat(result.businessHours().failure().reason()).isEqualTo(expected);
			assertThat(result.general().failure().retryable()).isTrue();
			assertThat(result.businessHours().failure().retryable()).isTrue();
		}
	}

	@Test
	void treatsSyntacticallyValidHugeRetryAfterAsPermanentOutOfPolicy() throws Exception {
		HttpHeaders headers = HttpHeaders.of(Map.of(
				"Retry-After", List.of("999999999999999999999999999999")),
				(left, right) -> true);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? new TavilyBoundedResponse(503, headers, new byte[0])
				: json(200, validExtractResponse());

		PlaceResearchTypes.Result result = adapter(transport, TavilyTelemetry.noop())
				.research(request());

		assertThat(result.general().failure().reason())
			.isEqualTo(FailureReason.RETRY_AFTER_OUT_OF_POLICY);
		assertThat(result.general().failure().retryable()).isFalse();
	}

	@Test
	void rejectsAnOversizeRawSearchUrlBeforeFragmentCanonicalization() throws Exception {
		String url = "https://public.example.org/a#" + "x".repeat(3_000);
		byte[] search = ("{\"results\":[{\"url\":\"" + url
				+ "\",\"raw_content\":\"# 카페 온\\n서울 마포구 길 12\\n대표 메뉴: 말차\"}]}")
				.getBytes(StandardCharsets.UTF_8);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, search) : json(200, validExtractResponse());

		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();
		PlaceResearchTypes.Result result = adapter(transport, telemetry::add)
				.research(request());

		assertThat(result.general().status()).isEqualTo(StageStatus.NOT_FOUND);
		assertThat(result.general().facts()).isEmpty();
		assertThat(telemetry).filteredOn(event -> event.operation()
				== TavilyTelemetry.Operation.SEARCH_BASIC).singleElement()
			.extracting(TavilyTelemetry.Event::localRejectionCount).isEqualTo(1);
	}

	@Test
	void emptyExactExtractContentCompletesAsNotFoundBeforeIdentityMatching() throws Exception {
		byte[] emptyExtract = ("{\"results\":[{\"url\":"
				+ "\"https://place.map.kakao.com/12345\",\"raw_content\":\"\"}],"
				+ "\"failed_results\":[]}").getBytes(StandardCharsets.UTF_8);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, validSearchResponse()) : json(200, emptyExtract);

		PlaceResearchTypes.Result result = adapter(transport, TavilyTelemetry.noop())
			.research(request());

		assertThat(result.businessHours().status()).isEqualTo(StageStatus.NOT_FOUND);
		assertThat(result.businessHours().facts()).isEmpty();
	}

	@Test
	void keepsValidContentWhenRawContentIsInvalid() throws Exception {
		String content = "카페 온은 서울특별시 마포구 어울마당로 12에 있다.\n"
				+ "말차라떼가 인기다.";
		byte[] search = ("{\"results\":[{\"url\":\"https://public.example.org/a\","
				+ "\"content\":\"" + escapedJson(content)
				+ "\",\"raw_content\":42}]}").getBytes(StandardCharsets.UTF_8);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, search) : json(200, validExtractResponse());

		PlaceResearchTypes.Result result = adapter(transport, TavilyTelemetry.noop())
				.research(request());

		assertThat(result.general().status()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(result.general().facts()).singleElement();
		assertThat(result.general().validSubsetOnly()).isTrue();
	}

	@Test
	void selectsAndDeduplicatesMatchingExtractSuccessBeforeFailedMembers() throws Exception {
		String body = "월요일은 09:00-18:00 운영합니다.\n일요일에는 휴무입니다.";
		byte[] extract = ("{\"results\":["
				+ "{\"url\":\"https://example.org/not-kakao\",\"raw_content\":\"무관\"},"
				+ "{\"url\":\"HTTPS://PLACE.MAP.KAKAO.COM:443/12345/#discard\","
				+ "\"raw_content\":\"" + escapedJson(body + "  \n") + "\"},"
				+ "{\"url\":\"https://place.map.kakao.com/12345\","
				+ "\"raw_content\":\"" + escapedJson(body) + "\"}],"
				+ "\"failed_results\":[{\"url\":\"https://place.map.kakao.com/12345\","
				+ "\"error\":\"provider member failed\"}]}")
				.getBytes(StandardCharsets.UTF_8);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, validSearchResponse()) : json(200, extract);
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();

		PlaceResearchTypes.Result result = adapter(transport, telemetry::add).research(request());

		assertThat(result.businessHours().status()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(telemetry).filteredOn(event -> event.operation()
				== TavilyTelemetry.Operation.EXTRACT_ADVANCED).singleElement()
			.satisfies(event -> {
				assertThat(event.resultCount()).isEqualTo(3);
				assertThat(event.failedResultCount()).isEqualTo(1);
				assertThat(event.matchingSourceCount()).isEqualTo(2);
				assertThat(event.normalizationPolicy())
					.isEqualTo("tavily-place-research-repair.v4");
			});
	}

	@Test
	void mapsMatchingFailedExtractMemberToSourceUnavailableNotFound() throws Exception {
		byte[] extract = """
				{"results":[],"failed_results":[{"url":"https://place.map.kakao.com/12345",\
				"error":"unavailable"}]}
				""".strip().getBytes(StandardCharsets.UTF_8);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, validSearchResponse()) : json(200, extract);
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();

		PlaceResearchTypes.Result result = adapter(transport, telemetry::add).research(request());

		assertThat(result.businessHours().status()).isEqualTo(StageStatus.NOT_FOUND);
		assertThat(telemetry).filteredOn(event -> event.operation()
				== TavilyTelemetry.Operation.EXTRACT_ADVANCED).singleElement()
			.extracting(TavilyTelemetry.Event::diagnostic)
			.isEqualTo(TavilyTelemetry.Diagnostic.SOURCE_UNAVAILABLE);
	}

	@Test
	void rejectsDifferentBodiesForTheSameRequestedExtractIdentity() throws Exception {
		byte[] extract = """
				{"results":[
				{"url":"https://place.map.kakao.com/12345","raw_content":"월요일은 09:00-18:00 운영합니다."},
				{"url":"https://place.map.kakao.com/12345/","raw_content":"월요일은 10:00-19:00 운영합니다."}
				]}
				""".strip().getBytes(StandardCharsets.UTF_8);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, validSearchResponse()) : json(200, extract);
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();

		PlaceResearchTypes.Result result = adapter(transport, telemetry::add).research(request());

		assertThat(result.businessHours().failure().reason())
			.isEqualTo(FailureReason.SOURCE_IDENTITY_UNVERIFIED);
		assertThat(telemetry).filteredOn(event -> event.operation()
				== TavilyTelemetry.Operation.EXTRACT_ADVANCED).singleElement()
			.extracting(TavilyTelemetry.Event::diagnostic)
			.isEqualTo(TavilyTelemetry.Diagnostic.BODY_IDENTITY_CONFLICT);
	}

	@Test
	void dropsUnrepresentableHoursCandidateWithoutFailingTheStage() throws Exception {
		String markdown = "# 카페 온\n서울특별시 마포구 어울마당로 12\n"
				+ "# 영업시간\n월 00:00-24:00\n월 22:00-02:00";
		byte[] extract = extractResponse(markdown);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, validSearchResponse()) : json(200, extract);
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();

		PlaceResearchTypes.Result result = adapter(transport, telemetry::add).research(request());

		assertThat(result.businessHours().status()).isEqualTo(StageStatus.NOT_FOUND);
		assertThat(result.businessHours().failure()).isNull();
		assertThat(telemetry).filteredOn(event -> event.operation()
				== TavilyTelemetry.Operation.EXTRACT_ADVANCED).singleElement()
			.satisfies(event -> {
				assertThat(event.outcome()).isEqualTo(TavilyTelemetry.Outcome.NOT_FOUND);
				assertThat(event.diagnostic())
					.isEqualTo(TavilyTelemetry.Diagnostic.NO_SUPPORTED_FACT);
			});
	}

	@Test
	void recordsBoundedInputTelemetryWithoutForcingPartial() throws Exception {
		String markdown = "# 카페 온\n서울특별시 마포구 어울마당로 12\n대표 메뉴: 말차\n"
				+ "무관한 줄\n".repeat(4_094);
		byte[] search = searchResponse("https://food.example.org/bounded", markdown);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, search) : json(200, validExtractResponse());
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();

		PlaceResearchTypes.Result result = adapter(transport, telemetry::add).research(request());

		assertThat(result.general().status()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(result.general().validSubsetOnly()).isFalse();
		assertThat(telemetry).filteredOn(event -> event.operation()
				== TavilyTelemetry.Operation.SEARCH_BASIC).singleElement()
			.extracting(TavilyTelemetry.Event::boundedInputTruncationCount).isEqualTo(1);
	}

	@Test
	void turnsAnOversizeOptionalRawTitleIntoNullWithoutRejectingTheFact() throws Exception {
		byte[] search = ("{\"results\":[{\"url\":\"https://public.example.org/a\","
				+ "\"title\":\"" + "x".repeat(257) + "\","
				+ "\"raw_content\":\"# 카페 온\\n서울 마포구 어울마당로 12\\n대표 메뉴: 말차\"}]}")
				.getBytes(StandardCharsets.UTF_8);
		TavilyHttpTransport transport = (request, cap) -> request.uri().getPath().equals("/search")
				? json(200, search) : json(200, validExtractResponse());

		PlaceResearchTypes.Result result = adapter(transport, TavilyTelemetry.noop())
				.research(request());

		assertThat(result.general().facts()).as(result.toString()).singleElement()
			.satisfies(fact -> assertThat(fact.citations()).singleElement()
				.satisfies(citation -> assertThat(citation.sourceTitle()).isNull()));
	}

	@Test
	void rejectedOversizeRequiredQueryRecordsZeroSearchCalls() throws Exception {
		Map<String, Integer> calls = new ConcurrentHashMap<>();
		TavilyHttpTransport transport = (request, cap) -> {
			calls.merge(request.uri().getPath(), 1, Integer::sum);
			return json(200, validExtractResponse());
		};
		List<TavilyTelemetry.Event> telemetry = new CopyOnWriteArrayList<>();
		var longRequest = new PlaceResearchTypes.Request("12345", "n".repeat(256),
				"a".repeat(512), null, "c".repeat(256),
				Instant.parse("2026-09-02T01:02:03Z"));

		PlaceResearchTypes.Result result = adapter(transport, telemetry::add)
				.research(longRequest);

		assertThat(result.general().failure().reason())
			.isEqualTo(FailureReason.PROVIDER_POLICY_REJECTED);
		assertThat(calls).doesNotContainKey("/search");
		assertThat(telemetry).filteredOn(event -> event.operation()
				== TavilyTelemetry.Operation.SEARCH_BASIC).singleElement()
			.extracting(TavilyTelemetry.Event::callCount).isEqualTo(0);
	}

	@Test
	void searchUsesOnlyTheBranchBearingNameAndLotAddressWhenRoadAddressIsAbsent() throws Exception {
		Map<String, HttpRequest> requests = new ConcurrentHashMap<>();
		TavilyHttpTransport transport = (http, cap) -> {
			requests.put(http.uri().getPath(), http);
			return json(200, "{\"results\":[]}".getBytes(StandardCharsets.UTF_8));
		};
		adapter(transport, TavilyTelemetry.noop()).research(new PlaceResearchTypes.Request(
				"12345", "카페 온 서촌점", null, "서울 종로구 누하동 123", "카페",
				Instant.parse("2026-09-02T01:02:03Z")));
		assertThat(body(requests.get("/search")))
			.contains("\"query\":\"카페 온 서촌점 서울 종로구 누하동 123\"")
			.doesNotContain("대표 메뉴", "시그니처", "가격대", "주차", "대표 특징");
		assertThat(requests).hasSize(2);
	}

	@Test
	void exact512ByteQueryIsSentWithoutOptionalCategoryOrSuffix() throws Exception {
		Map<String, HttpRequest> requests = new ConcurrentHashMap<>();
		TavilyHttpTransport transport = (http, cap) -> {
			requests.put(http.uri().getPath(), http);
			return json(200, "{\"results\":[]}".getBytes(StandardCharsets.UTF_8));
		};
		var result = adapter(transport, TavilyTelemetry.noop()).research(new PlaceResearchTypes.Request(
				"12345", "n".repeat(256), "a".repeat(255), null, "c".repeat(256),
				Instant.parse("2026-09-02T01:02:03Z")));
		assertThat(requests).containsKey("/search");
		assertThat(result.general().status()).isEqualTo(StageStatus.NOT_FOUND);
		assertThat(body(requests.get("/search"))).doesNotContain("c".repeat(256));
	}

	@Test
	void productionEndpointRequiresKeyAndLoopbackRejectsAnyKey() {
		assertThatThrownBy(() -> new TavilyEndpoint(
				URI.create("https://api.tavily.com"), null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new TavilyEndpoint(
				URI.create("http://127.0.0.1:8080"), "secret"))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new TavilyEndpoint(
				URI.create("http://localhost:8080"), null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void testTransportBlocksNonLoopbackBeforeDelegate() {
		var guard = new LoopbackOnlyTavilyHttpTransport((request, cap) -> {
			throw new AssertionError("delegate must not run");
		});
		HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.tavily.com/search"))
				.POST(HttpRequest.BodyPublishers.noBody()).build();

		assertThatThrownBy(() -> guard.send(request, 10))
			.isInstanceOf(AssertionError.class)
			.hasMessageContaining("non-loopback");
	}

	private TavilyPlaceResearchAdapter adapter(
			TavilyHttpTransport transport, TavilyTelemetry telemetry) {
		return new TavilyPlaceResearchAdapter(
				new TavilyEndpoint(URI.create("http://127.0.0.1:32123"), null),
				transport, telemetry);
	}

    @Test void directExtractKeepsReportedCreditsWhenItsBusinessShapeIsRejected() {
        try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var observed = new ObservedTavilyHttpTransport((wire, cap) -> new TavilyBoundedResponse(200,
                HttpHeaders.of(Map.of(), (key, value) -> true), "{\"results\":{},\"usage\":{\"credits\":2}}".getBytes(StandardCharsets.UTF_8)),
                metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class, "tavily"));
            var result = new TavilyPlaceResearchAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), observed, TavilyTelemetry.noop())
                .researchBusinessHours(request(), 30000);
            assertThat(result.failure()).isNotNull();
            assertThat(metrics.count("pinpop.provider.attempt.results", "operation", "extract", "outcome", "invalid_response")).isOne();
            assertThat(metrics.count("pinpop.provider.usage.units", "unit", "credit")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.estimated.cost.usd")).isCloseTo(0.016, org.assertj.core.data.Offset.offset(1e-12));
        }
    }

	private static PlaceResearchTypes.Request request() {
		return new PlaceResearchTypes.Request("12345", "카페 온",
				"서울특별시 마포구 어울마당로 12", null, "카페",
				Instant.parse("2026-09-02T01:02:03Z"));
	}

	private static TavilyBoundedResponse json(int status, byte[] body) {
		return json(status, body, "application/json; charset=UTF-8");
	}

	private static TavilyBoundedResponse json(int status, byte[] body, String contentType) {
		return new TavilyBoundedResponse(status, HttpHeaders.of(
				Map.of("Content-Type", List.of(contentType)),
				(left, right) -> true), body);
	}

	private static byte[] searchResponse(String url, String rawMarkdown) {
		String escaped = escapedJson(rawMarkdown);
		return ("{\"results\":[{\"url\":\"" + url
				+ "\",\"raw_content\":\"" + escaped + "\"}]}")
				.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] validSearchResponse() {
		String content = "카페 온은 서울특별시 마포구 어울마당로 12에 있다.\n"
				+ "말차라떼가 인기다.\n도자기 만들기 체험을 제공한다.";
		String raw = "카페 온 / 서울 마포구 어울마당로 12\n"
				+ "라떼는 6,000원이다.\n주차할 수 없다.";
		return ("{\"results\":[{\"url\":\"https://food.example.org/cafe-on#menu\","
				+ "\"title\":\"카페 온\",\"content\":\"" + escapedJson(content)
				+ "\",\"raw_content\":\"" + escapedJson(raw) + "\"}]}")
				.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] validExtractResponse() {
		return extractResponse("카페 온은 서울특별시 마포구 어울마당로 12에 있다.\n"
				+ "월요일은 09:00-18:00 운영합니다.\n"
				+ "화요일은 09:00-18:00 운영합니다.\n일요일에는 휴무입니다.");
	}

	private static byte[] extractResponse(String rawMarkdown) {
		return ("{\"results\":[{\"url\":\"https://place.map.kakao.com/12345\","
				+ "\"raw_content\":\"" + escapedJson(rawMarkdown)
				+ "\"}],\"failed_results\":[]}").getBytes(StandardCharsets.UTF_8);
	}

	private static String escapedJson(String value) {
		return value.replace("\\", "\\\\").replace("\"", "\\\"")
				.replace("\n", "\\n");
	}

	private static String body(HttpRequest request) throws Exception {
		var subscriber = new BodyCollector();
		request.bodyPublisher().orElseThrow().subscribe(subscriber);
		return new String(subscriber.body().get(),
				StandardCharsets.UTF_8);
	}

	private static final class BodyCollector implements Flow.Subscriber<ByteBuffer> {

		private final ByteArrayOutputStream output = new ByteArrayOutputStream();
		private final CompletableFuture<byte[]> body = new CompletableFuture<>();

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			subscription.request(Long.MAX_VALUE);
		}

		@Override
		public void onNext(ByteBuffer item) {
			byte[] bytes = new byte[item.remaining()];
			item.get(bytes);
			this.output.writeBytes(bytes);
		}

		@Override
		public void onError(Throwable throwable) {
			this.body.completeExceptionally(throwable);
		}

		@Override
		public void onComplete() {
			this.body.complete(this.output.toByteArray());
		}

		private CompletableFuture<byte[]> body() {
			return this.body;
		}
	}

	private static final class ParallelTransport implements TavilyHttpTransport {

		private final byte[] search;
		private final byte[] extract;
		private final CountDownLatch entered = new CountDownLatch(2);
		private final Map<String, HttpRequest> requests = new ConcurrentHashMap<>();
		private volatile boolean parallelDispatch;

		private ParallelTransport(byte[] search, byte[] extract) {
			this.search = search;
			this.extract = extract;
		}

		@Override
		public TavilyBoundedResponse send(HttpRequest request, int capBytes)
				throws InterruptedException {
			this.requests.put(request.uri().getPath(), request);
			this.entered.countDown();
			this.parallelDispatch = this.entered.await(2, TimeUnit.SECONDS);
			return json(200, request.uri().getPath().equals("/search")
					? this.search : this.extract);
		}

		private boolean parallelDispatch() {
			return this.parallelDispatch;
		}

		private Map<String, HttpRequest> requests() {
			return this.requests;
		}
	}

	private static final class InterruptibleTransport implements TavilyHttpTransport {

		private final CountDownLatch release = new CountDownLatch(1);
		private final AtomicInteger interruptedCalls = new AtomicInteger();

		@Override
		public TavilyBoundedResponse send(HttpRequest request, int capBytes)
				throws InterruptedException {
			try {
				this.release.await();
				throw new AssertionError("deadline must interrupt the provider call");
			}
			catch (InterruptedException exception) {
				this.interruptedCalls.incrementAndGet();
				throw exception;
			}
		}

		private int interruptedCalls() {
			return this.interruptedCalls.get();
		}
	}
}
