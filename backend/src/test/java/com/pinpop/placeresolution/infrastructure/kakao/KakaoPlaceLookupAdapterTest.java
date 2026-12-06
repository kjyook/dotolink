package com.pinpop.placeresolution.infrastructure.kakao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import javax.net.ssl.SSLException;

import com.pinpop.placeresolution.application.port.out.lookup.ObservationRetentionPolicy.Decision;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupFailure;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupReasonCodes;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupSelection;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;
import org.junit.jupiter.api.Test;

class KakaoPlaceLookupAdapterTest {

	private static final String API_KEY = "local-rest-api-key";

    @Test
    void usageCountsEachActualRequestWithoutInferringKakaoBilling() {
        try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var transport = new RecordingTransport(new KakaoBoundedResponse(200, response(true).getBytes()));
            var adapter = new KakaoPlaceLookupAdapter(transport, KakaoProtocol.PRODUCTION_BASE_URI, API_KEY,
                metrics.observer(com.pinpop.placeresolution.application.port.out.observability.ProviderUsageObserver.class, "kakao"));
            adapter.lookup(new PlaceLookupCommand("private-query", Duration.ofSeconds(1), () -> true));
            assertThatThrownBy(() -> adapter.lookup(command("private-query"), () -> { throw new IllegalStateException("pre-dispatch"); }))
                .isInstanceOf(IllegalStateException.class);
            assertThat(metrics.count("pinpop.provider.dispatches")).isZero();
            adapter.lookup(command("private-query"));
            adapter.lookup(command("private-query"));
            assertThat(metrics.count("pinpop.provider.dispatches", "operation", "keyword_search")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.usage.units", "unit", "request")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.cost.observations", "state", "missing_price")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.attempt.results", "outcome", "success")).isEqualTo(2);
            assertThat(metrics.scrape()).doesNotContain("private-query", API_KEY);
        }
    }

	@Test
	void sendsTheExactSingleKeywordRequestAndMapsOneDocumentWithoutFieldMixing() throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer()) {
			stub.enqueue(200, response(true, document(
					"101", "A 카페", "126.912", "37.511",
					"http://place.map.kakao.com/101", "서울 강남구", "")));
			try (JdkKakaoHttpTransport transport = transport()) {
				KakaoPlaceLookupAdapter adapter = adapter(transport, stub.baseUri());

				PlaceLookupDelivery delivery = delivered(
						adapter.lookup(command("서울 카페 & 차")));

				assertThat(stub.requests()).hasSize(1);
				KakaoStubServer.RecordedRequest request = stub.requests().getFirst();
				assertThat(request.method()).isEqualTo("GET");
				assertThat(request.body()).isEmpty();
				assertThat(request.uri().getRawPath()).isEqualTo(KakaoProtocol.KEYWORD_PATH);
				assertThat(request.uri().getRawQuery()).isEqualTo(
						"query=%EC%84%9C%EC%9A%B8%20%EC%B9%B4%ED%8E%98%20%26%20%EC%B0%A8"
								+ "&page=1&size=5&sort=accuracy");
				assertThat(request.headers().get("Authorization"))
						.containsExactly("KakaoAK " + API_KEY);
				assertThat(request.headers().get("Accept")).containsExactly("application/json");

				PlaceLookupSelection selection = delivery.select(observation -> Decision.RETAIN);
				assertThat(selection.observedCount()).isEqualTo(1);
				assertThat(selection.retainedCount()).isEqualTo(1);
				assertThat(selection.rejectedCount()).isZero();
				PlaceObservation observation = selection.retained().getFirst();
				assertThat(observation.providerCode()).isEqualTo("KAKAO");
				assertThat(observation.providerPlaceId()).isEqualTo("101");
				assertThat(observation.placeName()).isEqualTo("A 카페");
				assertThat(observation.categoryName()).isEqualTo("food > cafe > dessert");
				assertThat(observation.categoryGroupCode()).isEqualTo("CE7");
				assertThat(observation.categoryGroupName()).isEqualTo("카페");
				assertThat(observation.phone()).isEqualTo("02-111-2222");
				assertThat(observation.addressName()).isEqualTo("서울 강남구");
				assertThat(observation.roadAddressName()).isNull();
				assertThat(observation.longitude()).isEqualByComparingTo("126.912");
				assertThat(observation.latitude()).isEqualByComparingTo("37.511");
				assertThat(observation.placeUrl()).isEqualTo(
						URI.create("https://place.map.kakao.com/101"));
				assertThat(observation.providerRank()).isEqualTo(1);
			}
		}
	}

	@Test
	void preservesZeroAndFiveResultsAndNeverRequestsPageTwo() throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer()) {
			stub.enqueue(200, response(true));
			List<String> documents = new ArrayList<>();
			for (int rank = 1; rank <= 5; rank++) {
				documents.add(document(
						Integer.toString(rank),
						"place-" + rank,
						"126." + rank,
						"37." + rank,
						"https://place.map.kakao.com/" + rank,
						"서울 중구",
						""));
			}
			stub.enqueue(200, response(false, documents.toArray(String[]::new)));
			try (JdkKakaoHttpTransport transport = transport()) {
				KakaoPlaceLookupAdapter adapter = adapter(transport, stub.baseUri());
				PlaceLookupDelivery empty = delivered(adapter.lookup(command("empty")));
				PlaceLookupDelivery full = delivered(adapter.lookup(command("full")));

				assertThat(empty.documents()).isEmpty();
				assertThat(empty.candidateLimitReached()).isFalse();
				assertThat(full.documents()).hasSize(5);
				assertThat(full.candidateLimitReached()).isTrue();
				assertThat(full.select(observation -> Decision.RETAIN).retained())
						.extracting(PlaceObservation::providerRank)
						.containsExactly(1, 2, 3, 4, 5);
				assertThat(stub.requests()).hasSize(2);
				assertThat(stub.requests())
						.allSatisfy(request -> assertThat(request.uri().getRawQuery())
								.contains("page=1&size=5&sort=accuracy")
								.doesNotContain("page=2"));
			}
		}
	}

	@Test
	void enforcesExclusiveRejectionOrderAndOnlyRetainedIdsReserveDuplicates() throws Exception {
		String malformed = document(
				"7", "bad", "NaN", "37", "https://place.map.kakao.com/7", "서울 중구", "");
		String retained = document(
				"7", "kept", "126", "37", "https://place.map.kakao.com/7", "서울 중구", "");
		String unsafe = document(
				"8", "unsafe", "126", "37", "https://evil.example/8", "서울 중구", "");
		String duplicateAndUnsafe = document(
				"7", "duplicate", "126", "37", "https://evil.example/7", "서울 중구", "");
		String offRegion = document(
				"9", "off", "126", "37", "https://place.map.kakao.com/9", "부산 중구", "");
		PlaceLookupDelivery delivery = deliveredWithBody(response(
				true, malformed, retained, unsafe, duplicateAndUnsafe, offRegion));

		PlaceLookupSelection selection = delivery.select(observation ->
				"9".equals(observation.providerPlaceId())
						? Decision.REGION_MISMATCH
						: Decision.RETAIN);

		assertThat(selection.retained())
				.extracting(PlaceObservation::providerPlaceId)
				.containsExactly("7");
		assertThat(selection.rejectionReasonCounts())
				.isEqualTo(new PlaceLookupSelection.RejectionReasonCounts(
						0, 1, 0, 1, 1, 1));
		assertThat(selection.observedCount()).isEqualTo(5);
		assertThat(selection.retainedCount()).isEqualTo(1);
		assertThat(selection.rejectedCount()).isEqualTo(4);

		String first = document(
				"10", "first", "126", "37", "https://place.map.kakao.com/10", "부산 중구", "");
		String second = document(
				"10", "second", "126", "37", "https://place.map.kakao.com/10", "서울 중구", "");
		PlaceLookupSelection replacement = deliveredWithBody(response(true, first, second))
				.select(observation -> "first".equals(observation.placeName())
						? Decision.REGION_UNVERIFIABLE
						: Decision.RETAIN);
		assertThat(replacement.retained())
				.extracting(PlaceObservation::placeName)
				.containsExactly("second");
		assertThat(replacement.rejectionReasonCounts().regionUnverifiable()).isEqualTo(1);
		assertThat(replacement.rejectionReasonCounts().duplicateProviderId()).isZero();
	}

	@Test
	void rejectsUnsafeOrAmbiguousPlaceUrlsAndCanonicalizesOnlyExactBindings() throws Exception {
		List<String> rawUrls = List.of(
				"https://place.map.kakao.com/11/",
				"https://place.map.kakao.com/12?query=x",
				"https://user@place.map.kakao.com/13",
				"https://place.map.kakao.com:443/14",
				"https://place.map.kakao.com/%31%35");
		for (int index = 0; index < rawUrls.size(); index++) {
			String id = Integer.toString(index + 11);
			PlaceLookupSelection selection = deliveredWithBody(response(true, document(
					id, "unsafe", "126", "37", rawUrls.get(index), "서울", "")))
					.select(observation -> Decision.RETAIN);
			assertThat(selection.rejectionReasonCounts().invalidPlaceUrl()).isEqualTo(1);
		}

		PlaceObservation canonical = deliveredWithBody(response(true, document(
				"21", "safe", "126", "37",
				"http://PLACE.MAP.KAKAO.COM/21", "서울", "")))
				.select(observation -> Decision.RETAIN)
				.retained().getFirst();
		assertThat(canonical.placeUrl()).isEqualTo(
				URI.create("https://place.map.kakao.com/21"));
	}

	@Test
	void refusesOverlongOrCancelledQueriesWithoutCallingTheTransport() {
		RecordingTransport transport = new RecordingTransport(
				new KakaoBoundedResponse(200, response(true).getBytes()));
		KakaoPlaceLookupAdapter adapter = adapter(transport, KakaoProtocol.PRODUCTION_BASE_URI);
		String exact = "a".repeat(PlaceLookupContract.MAX_QUERY_BYTES);
		String over = "a".repeat(PlaceLookupContract.MAX_QUERY_BYTES + 1);

		assertThat(adapter.lookup(command(exact))).isInstanceOf(PlaceLookupResult.Delivered.class);
		assertThat(adapter.lookup(command(over))).isInstanceOf(PlaceLookupResult.QueryRejected.class);
		assertThat(adapter.lookup(new PlaceLookupCommand(
				"cancelled", Duration.ofSeconds(1), () -> true)))
				.isInstanceOfSatisfying(PlaceLookupResult.Failed.class, failed -> {
					assertThat(failed.failure().reason()).isEqualTo(PlaceLookupFailure.Reason.CANCELLED);
					assertThat(failed.failure().reasonCode())
							.isEqualTo(PlaceLookupReasonCodes.KAKAO_TIMED_OUT);
				});
		assertThat(transport.calls()).isEqualTo(1);

		AtomicBoolean cancellationAfterCommit = new AtomicBoolean();
		assertThat(adapter.lookup(
				new PlaceLookupCommand(
						"committed", Duration.ofSeconds(1), cancellationAfterCommit::get),
				() -> cancellationAfterCommit.set(true)))
				.isInstanceOf(PlaceLookupResult.Delivered.class);
		assertThat(transport.calls()).isEqualTo(2);
	}

	@Test
	void measuresTheQueryInUtf8AndCapsEachCallAtFourSeconds() {
		RecordingTransport transport = new RecordingTransport(
				new KakaoBoundedResponse(200, response(true).getBytes()));
		KakaoPlaceLookupAdapter adapter = adapter(transport, KakaoProtocol.PRODUCTION_BASE_URI);

		assertThat(adapter.lookup(command("가".repeat(170))))
				.isInstanceOf(PlaceLookupResult.Delivered.class);
		assertThat(adapter.lookup(command("가".repeat(171))))
				.isInstanceOf(PlaceLookupResult.QueryRejected.class);
		assertThat(transport.requests()).singleElement().satisfies(request ->
				assertThat(request.timeout()).contains(Duration.ofSeconds(4)));

		RecordingTransport shortBudget = new RecordingTransport(
				new KakaoBoundedResponse(200, response(true).getBytes()));
		KakaoPlaceLookupAdapter shortAdapter = adapter(
				shortBudget, KakaoProtocol.PRODUCTION_BASE_URI);
		shortAdapter.lookup(new PlaceLookupCommand(
				"query", Duration.ofMillis(750), () -> false));
		assertThat(shortBudget.requests()).singleElement().satisfies(request ->
				assertThat(request.timeout()).contains(Duration.ofMillis(750)));

		AtomicLong clock = new AtomicLong(Duration.ofSeconds(20).toNanos());
		long decisionDeadline = clock.get() + Duration.ofSeconds(10).toNanos();
		RecordingTransport absolute = new RecordingTransport(
				new KakaoBoundedResponse(200, response(true).getBytes()));
		KakaoPlaceLookupAdapter absoluteAdapter = adapter(
				absolute, KakaoProtocol.PRODUCTION_BASE_URI);
		assertThat(absoluteAdapter.lookup(
				new PlaceLookupCommand(
						"absolute",
						Duration.ofSeconds(10),
						() -> false,
						decisionDeadline,
						clock::get),
				() -> clock.addAndGet(Duration.ofSeconds(2).toNanos())))
				.isInstanceOf(PlaceLookupResult.Delivered.class);
		assertThat(absolute.deadlines()).containsExactly(
				Duration.ofSeconds(24).toNanos());
		assertThat(absolute.requests()).singleElement().satisfies(request ->
				assertThat(request.timeout()).contains(Duration.ofSeconds(4)));
	}

	@Test
	void responseParsingCannotProduceSuccessAtTheAbsoluteCallDeadline() {
		long startedAt = Duration.ofSeconds(20).toNanos();
		long expectedCallDeadline = startedAt + PlaceLookupCommand.CALL_DEADLINE.toNanos();
		AtomicInteger clockReads = new AtomicInteger();
		LongSupplier clock = () -> switch (clockReads.getAndIncrement()) {
			case 0 -> startedAt;
			case 1 -> expectedCallDeadline - 1L;
			default -> expectedCallDeadline;
		};
		KakaoHttpTransport transport = new KakaoHttpTransport() {
			@Override
			public KakaoBoundedResponse send(HttpRequest request, int capBytes) {
				throw new AssertionError("absolute transport overload is required");
			}

			@Override
			public KakaoBoundedResponse send(
					HttpRequest request,
					int capBytes,
					long deadlineNanos,
					LongSupplier nanoTime) {
				assertThat(deadlineNanos).isEqualTo(expectedCallDeadline);
				assertThat(nanoTime.getAsLong()).isEqualTo(expectedCallDeadline - 1L);
				return new KakaoBoundedResponse(200, response(true).getBytes());
			}
		};

		PlaceLookupResult result = adapter(transport, KakaoProtocol.PRODUCTION_BASE_URI)
				.lookup(new PlaceLookupCommand(
						"parse-deadline",
						Duration.ofSeconds(10),
						() -> false,
						startedAt + Duration.ofSeconds(10).toNanos(),
						clock));

		assertFailure(
				result,
				PlaceLookupFailure.Reason.TIMED_OUT,
				PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
				true);
		assertThat(clockReads).hasValue(3);
	}

	@Test
	void classifiesExactHttpStatusesWithoutRetrying() throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer()) {
			for (int status : List.of(408, 504, 429, 500, 502, 503, 400, 501)) {
				stub.enqueue(status, "{}");
			}
			try (JdkKakaoHttpTransport transport = transport()) {
				KakaoPlaceLookupAdapter adapter = adapter(transport, stub.baseUri());
				for (int status : List.of(408, 504)) {
					assertFailure(adapter.lookup(command("status-" + status)),
							PlaceLookupFailure.Reason.TIMED_OUT,
							PlaceLookupReasonCodes.KAKAO_TIMED_OUT, true);
				}
				assertFailure(adapter.lookup(command("status-429")),
						PlaceLookupFailure.Reason.RATE_LIMITED,
						PlaceLookupReasonCodes.KAKAO_RATE_LIMITED, true);
				for (int status : List.of(500, 502, 503)) {
					assertFailure(adapter.lookup(command("status-" + status)),
							PlaceLookupFailure.Reason.TRANSPORT_FAILED,
							PlaceLookupReasonCodes.KAKAO_UPSTREAM_UNAVAILABLE, true);
				}
				for (int status : List.of(400, 501)) {
					assertFailure(adapter.lookup(command("status-" + status)),
							PlaceLookupFailure.Reason.PROTOCOL_ERROR,
							PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR, false);
				}
				assertThat(stub.requests()).hasSize(8);
			}
		}
	}

	@Test
	void mapsAStalledWholeExchangeToTheRetryableKakaoTimeout() throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer()) {
			stub.enqueueStalledBody(200, 1_000);
			try (JdkKakaoHttpTransport transport = transport()) {
				KakaoPlaceLookupAdapter adapter = adapter(transport, stub.baseUri());

				assertFailure(adapter.lookup(new PlaceLookupCommand(
						"timeout", Duration.ofMillis(50), () -> false)),
						PlaceLookupFailure.Reason.TIMED_OUT,
						PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
						true);
				assertThat(stub.requests()).hasSize(1);
			}
		}
	}

	@Test
	void actualExchangeNaturallyFinishesAfterCancellationAndKeepsTheClientUsable()
			throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer();
				JdkKakaoHttpTransport transport = transport();
				ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor()) {
			stub.enqueueStalledBody(200, 500);
			stub.enqueue(200, response(true));
			AtomicBoolean cancelled = new AtomicBoolean();
			KakaoPlaceLookupAdapter adapter = adapter(transport, stub.baseUri());
			Future<PlaceLookupResult> first = caller.submit(() -> adapter.lookup(
					new PlaceLookupCommand(
							"natural-cancel", Duration.ofSeconds(2), cancelled::get)));

			long requestLimit = System.nanoTime() + Duration.ofSeconds(1).toNanos();
			while (stub.requests().isEmpty() && System.nanoTime() < requestLimit) {
				Thread.onSpinWait();
			}
			assertThat(stub.requests()).hasSize(1);
			cancelled.set(true);
			assertThat(first.isDone()).isFalse();

			assertFailure(first.get(2, TimeUnit.SECONDS),
					PlaceLookupFailure.Reason.PROTOCOL_ERROR,
					PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR,
					false);
			assertThat(adapter.lookup(command("client-still-open")))
					.isInstanceOf(PlaceLookupResult.Delivered.class);
			assertThat(stub.requests()).hasSize(2);
		}
	}

	@Test
	void rejectsInvalidTopLevelJsonSchemaAndDocumentFanoutAsProtocolErrors() throws Exception {
		for (String body : List.of(
				"not-json",
				"{}",
				"{\"meta\":{\"is_end\":\"true\"},\"documents\":[]}",
				"{\"meta\":{\"is_end\":true},\"documents\":[]} trailing",
				response(true, document("1", "a", "126", "37",
						"https://place.map.kakao.com/1", "서울", "")).replaceFirst(
						"\\\"documents\\\"", "\"documents\":[],\"documents\""),
				response(true,
						document("1", "a", "126", "37", "https://place.map.kakao.com/1", "서울", ""),
						document("2", "b", "126", "37", "https://place.map.kakao.com/2", "서울", ""),
						document("3", "c", "126", "37", "https://place.map.kakao.com/3", "서울", ""),
						document("4", "d", "126", "37", "https://place.map.kakao.com/4", "섛8", ""),
						document("5", "e", "126", "37", "https://place.map.kakao.com/5", "서울", ""),
						document("6", "f", "126", "37", "https://place.map.kakao.com/6", "서울", "")))) {
			assertFailure(resultWithBody(body),
					PlaceLookupFailure.Reason.PROTOCOL_ERROR,
					PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR, false);
		}
	}

	@Test
	void classifiesOnlyKnownTransientIoFamiliesAsRetryable() {
		for (IOException exception : List.of(
				new ConnectException(), new EOFException())) {
			assertFailure(resultWithFailure(exception),
					PlaceLookupFailure.Reason.TRANSPORT_FAILED,
					PlaceLookupReasonCodes.KAKAO_UPSTREAM_UNAVAILABLE, true);
		}
		for (IOException exception : List.of(
				new SSLException("certificate"),
				new InterruptedIOException(),
				new IOException("unknown"))) {
			assertFailure(resultWithFailure(exception),
					PlaceLookupFailure.Reason.PROTOCOL_ERROR,
					PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR, false);
		}
	}

	@Test
	void treatsDispatchInterruptAsTypedCancellationAndUnknownFaultAsProtocolError() {
		KakaoHttpTransport interrupted = new KakaoHttpTransport() {
			@Override
			public KakaoBoundedResponse send(HttpRequest request, int capBytes)
					throws InterruptedException {
				throw new InterruptedException("dispatched call interrupted");
			}
		};
		try {
			assertFailure(adapter(interrupted, KakaoProtocol.PRODUCTION_BASE_URI)
					.lookup(command("query")),
					PlaceLookupFailure.Reason.CANCELLED,
					PlaceLookupReasonCodes.KAKAO_TIMED_OUT,
					true);
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
		}
		finally {
			Thread.interrupted();
		}

		KakaoHttpTransport unknown = (request, capBytes) -> {
			throw new IllegalStateException("unknown transport fault");
		};
		assertFailure(adapter(unknown, KakaoProtocol.PRODUCTION_BASE_URI)
				.lookup(command("query")),
				PlaceLookupFailure.Reason.PROTOCOL_ERROR,
				PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR,
				false);
	}

	@Test
	void redactsEveryPrivateProviderValueFromDiagnostics() throws Exception {
		String query = "private-query-needle";
		String providerId = "987654321";
		String rawBody = response(true, document(
				providerId, "private-place-needle", "126", "37",
				"https://place.map.kakao.com/" + providerId, "서울", ""));
		PlaceLookupDelivery delivery = deliveredWithBody(rawBody);
		PlaceObservation observation = delivery
				.select(value -> Decision.RETAIN).retained().getFirst();
		KakaoBoundedResponse response = new KakaoBoundedResponse(200, rawBody.getBytes());

		assertThat(command(query).toString()).doesNotContain(query);
		assertThat(observation.toString())
				.doesNotContain(providerId, "private-place-needle", "126", "37");
		assertThat(response.toString()).doesNotContain(rawBody, providerId);
		assertThat(delivery.documents().toString()).doesNotContain(providerId);
	}

	@Test
	void refusesCredentialExfiltrationDestinationsAndRedirectFollowingClients() {
		RecordingTransport transport = new RecordingTransport(
				new KakaoBoundedResponse(200, response(true).getBytes()));
		for (URI destination : List.of(
				URI.create("https://example.com"),
				URI.create("http://dapi.kakao.com"),
				URI.create("https://dapi.kakao.com/path"),
				URI.create("http://localhost:8080"))) {
			assertThatThrownBy(() -> adapter(transport, destination))
					.isInstanceOf(IllegalArgumentException.class);
		}
		HttpClient redirecting = HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.ALWAYS)
				.build();
		assertThatThrownBy(() -> new JdkKakaoHttpTransport(redirecting))
				.isInstanceOf(IllegalArgumentException.class);
		redirecting.close();
		assertThatThrownBy(() -> KakaoProtocol.keywordEndpoint(null, "query"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(KakaoProtocol.canonicalPlaceUrl(
				"https://place.map.kakao.com/not-an-id", "not-an-id")).isNull();
	}

	private static PlaceLookupDelivery deliveredWithBody(String body) {
		return delivered(resultWithBody(body));
	}

	private static PlaceLookupResult resultWithBody(String body) {
		return adapter(new RecordingTransport(
				new KakaoBoundedResponse(200, body.getBytes())), KakaoProtocol.PRODUCTION_BASE_URI)
			.lookup(command("query"));
	}

	private static PlaceLookupResult resultWithFailure(IOException failure) {
		return adapter(new FailingTransport(failure), KakaoProtocol.PRODUCTION_BASE_URI)
				.lookup(command("query"));
	}

	private static PlaceLookupDelivery delivered(PlaceLookupResult result) {
		assertThat(result).isInstanceOf(PlaceLookupResult.Delivered.class);
		return ((PlaceLookupResult.Delivered) result).delivery();
	}

	private static void assertFailure(
			PlaceLookupResult result,
			PlaceLookupFailure.Reason reason,
			String reasonCode,
			boolean retryable) {
		assertThat(result).isInstanceOfSatisfying(PlaceLookupResult.Failed.class, failed -> {
			assertThat(failed.failure().reason()).isEqualTo(reason);
			assertThat(failed.failure().reasonCode()).isEqualTo(reasonCode);
			assertThat(failed.failure().retryable()).isEqualTo(retryable);
		});
	}

	private static KakaoPlaceLookupAdapter adapter(
			KakaoHttpTransport transport, URI baseUri) {
		return new KakaoPlaceLookupAdapter(transport, baseUri, API_KEY);
	}

	private static JdkKakaoHttpTransport transport() {
		return new JdkKakaoHttpTransport(HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.NEVER)
				.build());
	}

	private static PlaceLookupCommand command(String query) {
		return new PlaceLookupCommand(query, Duration.ofSeconds(20), () -> false);
	}

	private static String response(boolean isEnd, String... documents) {
		return "{\"meta\":{\"is_end\":" + isEnd + ",\"pageable_count\":"
				+ documents.length + "},\"documents\":["
				+ String.join(",", documents) + "]}";
	}

	private static String document(
			String id,
			String name,
			String longitude,
			String latitude,
			String placeUrl,
			String address,
			String roadAddress) {
		return """
				{
				  "id":"%s",
				  "place_name":"%s",
				  "category_name":"food > cafe > dessert",
				  "category_group_code":"CE7",
				  "category_group_name":"카페",
				  "phone":"02-111-2222",
				  "address_name":"%s",
				  "road_address_name":"%s",
				  "x":"%s",
				  "y":"%s",
				  "place_url":"%s"
				}
				""".formatted(id, name, address, roadAddress, longitude, latitude, placeUrl);
	}

	private static class RecordingTransport implements KakaoHttpTransport {

		private final KakaoBoundedResponse response;
		private final AtomicInteger calls = new AtomicInteger();
		private final List<HttpRequest> requests = new ArrayList<>();
		private final List<Long> deadlines = new ArrayList<>();

		private RecordingTransport(KakaoBoundedResponse response) {
			this.response = response;
		}

		@Override
		public KakaoBoundedResponse send(HttpRequest request, int capBytes) {
			this.calls.incrementAndGet();
			this.requests.add(request);
			return this.response;
		}

		@Override
		public KakaoBoundedResponse send(
				HttpRequest request, int capBytes, long deadlineNanos, LongSupplier nanoTime) {
			this.deadlines.add(deadlineNanos);
			return send(request, capBytes);
		}

		private int calls() {
			return this.calls.get();
		}

		private List<HttpRequest> requests() {
			return List.copyOf(this.requests);
		}

		private List<Long> deadlines() {
			return List.copyOf(this.deadlines);
		}
	}

	private static final class FailingTransport implements KakaoHttpTransport {

		private final IOException failure;

		private FailingTransport(IOException failure) {
			this.failure = failure;
		}

		@Override
		public KakaoBoundedResponse send(HttpRequest request, int capBytes) throws IOException {
			throw this.failure;
		}
	}
}
