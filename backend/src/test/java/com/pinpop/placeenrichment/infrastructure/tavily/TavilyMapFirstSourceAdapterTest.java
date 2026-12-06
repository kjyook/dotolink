package com.pinpop.placeenrichment.infrastructure.tavily;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Flow;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import org.junit.jupiter.api.Test;

class TavilyMapFirstSourceAdapterTest {
	private final Access access = new Access();
	private static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, null, Instant.parse("2026-10-05T01:00:00Z")), "성수점");
	@Test void mapUsesAdvancedSixtySecondsAndRecordsNativeCreditsWithoutCredentials() {
		var adapter = adapter((request, cap) -> {
			assertThat(request.timeout()).contains(Duration.ofSeconds(60)); assertThat(request.headers().firstValue("Authorization")).isEmpty();
			var body = JsonSupport.JSON.readTree(body(request));
			assertThat(body.path("extract_depth").stringValue()).isEqualTo("advanced"); assertThat(body.path("timeout").intValue()).isEqualTo(60);
			assertThat(body.path("urls").get(0).stringValue()).isEqualTo("https://place.map.kakao.com/123");
			return json("{\"results\":[{\"url\":\"https://place.map.kakao.com/123\",\"title\":\"합성카페\",\"raw_content\":\"## 기본정보\\n주차 불가\"}],\"failed_results\":[],\"usage\":{\"credits\":2}}");
		});
		assertThat(KakaoMapEvidence.capture("123", adapter.map("123", () -> {})).usable()).isTrue();
		assertThat(access.sources).hasSize(1); assertThat(access.observations).singleElement().satisfies(observed -> {
			assertThat(observed.tavilyCredits()).isEqualByComparingTo("2"); assertThat(observed.durationMillis()).isGreaterThanOrEqualTo(0); assertThat(observed.promptTokens()).isNull();
		});
	}
	@Test void keywordOnlySearchIsOneBasicSearchTenWithoutRawContentOrExtract() {
		var adapter = adapter((request, cap) -> {
			assertThat(request.uri().getPath()).isEqualTo("/search");
			var body = JsonSupport.JSON.readTree(body(request));
			assertThat(body.path("max_results").intValue()).isEqualTo(10); assertThat(body.path("search_depth").stringValue()).isEqualTo("basic");
			assertThat(body.path("include_answer").booleanValue()).isFalse(); assertThat(body.path("include_raw_content").booleanValue()).isFalse();
			return json("{\"results\":[{\"url\":\"https://example.org/store\",\"title\":\"합성카페 성수점\",\"content\":\"혼밥 하기 좋음\",\"score\":0.9}]}");
		});
		assertThat(adapter.search(TARGET, Set.of(), () -> {}).sources()).hasSize(1);
		assertThat(access.observations).singleElement().satisfies(row -> assertThat(row.tavilyCredits()).isNull());
	}
	@Test void advancedRetryIsPerUrlOnlyForEligibleBasicFailures() {
		var sent = new ArrayList<tools.jackson.databind.JsonNode>();
		var adapter = adapter((request, cap) -> {
			var body = JsonSupport.JSON.readTree(body(request)); sent.add(body);
			if (sent.size() == 1) return json("{\"results\":[{\"url\":\"https://example.org/a\",\"title\":\"합성카페 성수점\",\"raw_content\":\"합성카페 성수점 주차 불가\"}],\"failed_results\":[{\"url\":\"https://example.org/b\",\"error\":\"timeout\"},{\"url\":\"https://example.org/c\",\"error\":\"login required\"}]}");
			return json("{\"results\":[{\"url\":\"https://example.org/b\",\"title\":\"합성카페 성수점\",\"raw_content\":\"합성카페 성수점 주차 불가\"}],\"failed_results\":[]}");
		});
		var result = adapter.acquire(TARGET, List.of(source("a"), source("b"), source("c")), () -> {});
		assertThat(result.advancedCalls()).isOne(); assertThat(sent).hasSize(2);
		assertThat(sent.get(0).path("urls")).hasSize(3); assertThat(sent.get(0).path("extract_depth").stringValue()).isEqualTo("basic");
		assertThat(sent.get(1).path("urls")).hasSize(1); assertThat(sent.get(1).path("urls").get(0).stringValue()).endsWith("/b");
		assertThat(sent.get(1).path("extract_depth").stringValue()).isEqualTo("advanced");
		assertThat(result.sources().get(2).evidence()).isNull(); assertThat(access.sources).hasSize(2);
	}
	@Test void mapRejectsForeignUrlAndNeverRecordsItsContentAsEvidence() {
		var adapter = adapter((request, cap) -> json("{\"results\":[{\"url\":\"https://place.map.kakao.com/999\",\"title\":\"다른 가게\",\"raw_content\":\"## 기본정보\\n주차 가능\"}],\"failed_results\":[]}"));
		assertThat(KakaoMapEvidence.capture("123", adapter.map("123", () -> {})).outcome()).isEqualTo(KakaoMapEvidence.Outcome.CONTENT_INVALID);
		assertThat(access.sources).isEmpty();
	}
	@Test void timeoutAndUnknownTransportEffectKeepUsageUnknownInsteadOfZero() {
		for (boolean timeout : List.of(false, true)) {
			var adapter = adapter((request, cap) -> { throw timeout ? new HttpTimeoutException("synthetic") : new IOException("synthetic raw sentinel"); });
			adapter.map("123", () -> {});
			var last = access.observations.getLast(); assertThat(last.tavilyCredits()).isNull();
			assertThat(last.outcome()).isEqualTo(timeout ? MapFirstCallObservation.Outcome.TIMED_OUT : MapFirstCallObservation.Outcome.UNKNOWN);
			assertThat(access.failure.getMessage()).doesNotContain("sentinel");
		}
	}
	@Test void interruptedTransportRetainsCallerStopAndUnknownUsageWithoutAnotherCall() {
		var sends = new AtomicInteger();
		var adapter = adapter((request, cap) -> { sends.incrementAndGet(); throw new InterruptedException("synthetic"); });
		try {
			assertThatThrownBy(() -> adapter.map("123", () -> {})).isInstanceOfSatisfying(MapFirstProviderFailure.class,
					failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.CALLER_CANCELLED));
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
			assertThat(access.observations).singleElement().satisfies(row -> {
				assertThat(row.outcome()).isEqualTo(MapFirstCallObservation.Outcome.UNKNOWN);
				assertThat(row.tavilyCredits()).isNull(); assertThat(row.actualCallCount()).isNull();
			});
			assertThatThrownBy(() -> adapter.search(TARGET, Set.of(), () -> {})).isSameAs(access.failure);
			assertThat(sends).hasValue(1); assertThat(access.reservations).isOne(); assertThat(access.closed).isOne();
			assertThat(access.sources).isEmpty();
		}
		finally { Thread.interrupted(); }
	}
	@Test void oversizedSearchAndMalformedJsonDoNotBecomeEmptySuccess() {
		for (String body : List.of("{", "{\"results\":[] ,\"results\":[]}", "{\"results\":" + JsonSupport.JSON.writeValueAsString(Collections.nCopies(11, Map.of("url", "https://example.org/store", "title", "합성", "content", "synthetic"))) + "}")) {
			var result = adapter((request, cap) -> json(body)).search(TARGET, Set.of(Field.MENU), () -> {});
			assertThat(result.outcome()).isEqualTo(SearchAcquisitionOutcome.SEARCH_FAILED);
			assertThat(access.observations.getLast().outcome()).isEqualTo(MapFirstCallObservation.Outcome.INVALID_OUTPUT);
		}
	}
	@Test void operationShapeRejectionCompletesOnceAsInvalidAndPreservesKnownCredits() {
		for (boolean map : List.of(false, true)) {
			for (String payload : List.of("{\"usage\":{\"credits\":2}}", "{\"results\":[{\"content\":\"synthetic\"}],\"failed_results\":[],\"usage\":{\"credits\":2}}")) {
				var local = new Access();
				var adapter = new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), (request, cap) -> json(payload), local);
				if (map) adapter.map("123", () -> {}); else adapter.search(TARGET, Set.of(Field.MENU), () -> {});
				assertThat(local.closed).isOne();
				assertThat(local.observations).singleElement().satisfies(row -> {
					assertThat(row.outcome()).isEqualTo(MapFirstCallObservation.Outcome.INVALID_OUTPUT);
					assertThat(row.tavilyCredits()).isEqualByComparingTo("2");
				});
			}
		}
	}
	@Test void exhaustedHttp200MapFailuresRemainTransientAfterEmptySearch() {
		for (String error : List.of("timeout", "rate limit", "server error")) {
			var local = new Access();
			var adapter = new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), (request, cap) ->
					json(request.uri().getPath().equals("/extract")
							? "{\"results\":[],\"failed_results\":[{\"url\":\"https://place.map.kakao.com/123\",\"error\":\""+error+"\"}]}"
							: "{\"results\":[]}"), local);
			adapter.map("123", () -> {}); adapter.search(TARGET, Set.of(Field.MENU), () -> {});
			assertThat(local.failure.retryable()).isTrue(); assertThat(local.failure.hardStop()).isFalse();
			assertThat(local.failure.reason()).isEqualTo(error.equals("timeout") ? MapFirstProviderFailure.Reason.TIMEOUT
					: error.equals("rate limit") ? MapFirstProviderFailure.Reason.RATE_LIMITED : MapFirstProviderFailure.Reason.TAVILY_SERVER_ERROR);
			assertThat(local.reservations).isEqualTo(2);
		}
	}
	@Test void exhaustedAdvancedFailurePreservesUsableBasicSibling() {
		var sent=new AtomicInteger();
		var adapter=adapter((request,cap) -> json(sent.incrementAndGet()==1
				? "{\"results\":[{\"url\":\"https://example.org/a\",\"title\":\"합성카페 성수점\",\"raw_content\":\"합성카페 성수점 주차 불가\"}],\"failed_results\":[{\"url\":\"https://example.org/b\",\"error\":\"timeout\"}]}"
				: "{\"results\":[],\"failed_results\":[{\"url\":\"https://example.org/b\",\"error\":\"rate limit\"}]}"));
		var result=adapter.acquire(TARGET,List.of(source("a"),source("b")),()->{});
		assertThat(result.advancedCalls()).isOne(); assertThat(sent).hasValue(2);
		assertThat(access.sources).anySatisfy(source -> assertThat(source.url().getPath()).isEqualTo("/a"));
		assertThat(result.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
		assertThat(access.failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.RATE_LIMITED);
		assertThat(access.failure.retryable()).isTrue();
	}
	@Test void mapAndSearchTimeoutsUseTheBudgetLeftAfterReservation() {
		for (boolean map : List.of(true, false)) {
			Access budget = new Access();
			budget.afterReservation = map ? Duration.ofSeconds(1) : Duration.ofMillis(100);
			var adapter = new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), (request, cap) -> {
				assertThat(request.timeout()).contains(budget.afterReservation);
				return json(map ? "{\"results\":[],\"failed_results\":[]}" : "{\"results\":[]}");
			}, budget);
			if (map) adapter.map("123", () -> {}); else adapter.search(TARGET, Set.of(), () -> {});
			assertThat(budget.reservations).isOne(); assertThat(budget.closed).isOne();
			assertThat(budget.observations).hasSize(1);
		}
	}
	@Test void expirationDuringReservationStopsMapAndSearchWithoutSending() {
		for (boolean map : List.of(true, false)) {
			Access budget = new Access(); budget.afterReservation = Duration.ZERO;
			var adapter = new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), (request, cap) -> {
				throw new AssertionError("expired request must not be sent");
			}, budget);
			assertThatThrownBy(() -> { if (map) adapter.map("123", () -> {}); else adapter.search(TARGET, Set.of(), () -> {}); })
					.isInstanceOfSatisfying(MapFirstProviderFailure.class, failure -> {
						assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.DEADLINE);
						assertThat(failure.hardStop()).isTrue(); assertThat(failure.retryable()).isFalse();
					});
			assertThat(budget.reservations).isOne(); assertThat(budget.closed).isOne();
			assertThat(budget.observations).isEmpty(); assertThat(budget.failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.DEADLINE);
		}
	}

    @Test void independentCreditObservationPreservesPartialBusinessFailuresAndKnownZero() {
        for(String credit:List.of("1","0","null","\"2\"","-1")) {
            try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                var observed=new ObservedTavilyHttpTransport((request,cap)->json("{\"results\":{},\"usage\":{\"credits\":"+credit+"}}"),
                        metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class,"tavily"));
                var result=adapter(observed).search(TARGET,Set.of(),()->{});
                assertThat(result.outcome()).isEqualTo(SearchAcquisitionOutcome.SEARCH_FAILED);
                boolean known=credit.equals("1") || credit.equals("0");
                assertThat(metrics.count("pinpop.provider.dispatches","operation","search")).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.attempt.results","outcome","invalid_response")).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.cost.observations","state",known ? "estimated" : "missing_usage")).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.estimated.cost.usd")).isCloseTo(credit.equals("1") ? 0.008 : 0,org.assertj.core.data.Offset.offset(1e-12));
            }
        }
    }
    @Test void basicBatchAndAdvancedFallbackCountResponsesRatherThanUrlsOrCheckpointCallbacks() {
        try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var sent=new AtomicInteger();
            var transport=new ObservedTavilyHttpTransport((request,cap)->{
                if(sent.incrementAndGet()==1) return json("{\"results\":[],\"failed_results\":[{\"url\":\"https://example.org/a\",\"error\":\"timeout\"},{\"url\":\"https://example.org/b\",\"error\":\"login required\"}],\"usage\":{\"credits\":2}}");
                return json("{\"results\":[{\"url\":\"https://example.org/a\",\"title\":\"합성카페 성수점\",\"raw_content\":\"합성카페 성수점 주차 불가\"}],\"failed_results\":[],\"usage\":{\"credits\":1}}");
            },metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class,"tavily"));
            adapter(transport).acquire(TARGET,List.of(source("a"),source("b")),()->{});
            assertThat(sent).hasValue(2);
            assertThat(metrics.count("pinpop.provider.dispatches","operation","extract")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.usage.units","unit","credit")).isEqualTo(3);
            assertThat(metrics.count("pinpop.provider.estimated.cost.usd")).isCloseTo(0.024,org.assertj.core.data.Offset.offset(1e-12));
            assertThat(metrics.count("pinpop.provider.cost.observations","state","estimated")).isEqualTo(2);
        }
    }
    @Test void transportErrorsTimeoutAndCancellationHaveUnknownUsageAndNoNewErrorBodyRead() {
        for(String outcome:List.of("http_error","timeout","cancelled","transport_error")) {
            try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                var transport=new ObservedTavilyHttpTransport((request,cap)->{
                    if(outcome.equals("timeout")) throw new HttpTimeoutException("synthetic");
                    if(outcome.equals("cancelled")) throw new InterruptedException();
                    if(outcome.equals("transport_error")) throw new IOException();
                    return new TavilyBoundedResponse(500,HttpHeaders.of(Map.of(),(a,b)->true),new byte[0]);
                },metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class,"tavily"));
                try { new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null),transport,new Access()).search(TARGET,Set.of(),()->{}); } catch(MapFirstProviderFailure cancelled) { }
                finally { Thread.interrupted(); }
                assertThat(metrics.count("pinpop.provider.dispatches")).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.attempt.results","outcome",outcome)).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.cost.observations","state","missing_usage")).isEqualTo(1);
            }
        }
    }

    @Test void strictCreditParsingAndDuplicateCallbacksCannotCreateKnownZeroOrDoubleCost() throws Exception {
        for (String operation : List.of("search", "extract")) {
            for (String usage : List.of("{}", "{\"credits\":null}", "{\"credits\":\"2\"}", "{\"credits\":-1}",
                    "{\"credits\":1e999}", "{\"credits\":NaN}", "{\"credits\":1,\"credits\":2}")) {
                try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                    var observed = new ObservedTavilyHttpTransport((wire, cap) -> json("{\"results\":[],\"usage\":" + usage + "}"),
                        metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class, "tavily"));
                    var response = observed.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:3456/" + operation))
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), 1000);
                    response.complete("success"); response.complete("success");
                    assertThat(metrics.count("pinpop.provider.cost.observations", "state", "missing_usage")).isOne();
                    assertThat(metrics.count("pinpop.provider.attempt.results")).isOne();
                    assertThat(metrics.count("pinpop.provider.usage.units")).isZero();
                    assertThat(metrics.count("pinpop.provider.estimated.cost.usd")).isZero();
                }
            }
        }
    }

    @Test void checkpointFailureDoesNotReclassifyAValidProviderResponse() {
        try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var observed = new ObservedTavilyHttpTransport((wire, cap) -> json("{\"results\":[],\"usage\":{\"credits\":1}}"),
                metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class, "tavily"));
            var checkpoint = new Access() {
                @Override public Call reserve(MapFirstCallObservation.Stage stage) {
                    return new Call() {
                        public void complete(MapFirstCallObservation value) { throw new IllegalStateException("database unavailable"); }
                        public void close() { }
                    };
                }
            };
            var adapter = new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), observed, checkpoint);
            assertThatThrownBy(() -> adapter.search(TARGET, Set.of(), () -> { })).isInstanceOf(IllegalStateException.class);
            assertThat(metrics.count("pinpop.provider.attempt.results", "outcome", "success")).isOne();
            assertThat(metrics.count("pinpop.provider.cost.observations", "state", "estimated")).isOne();
        }
    }

	private TavilyMapFirstSourceAdapter adapter(TavilyHttpTransport transport) { return new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), transport, access); }
	private static SearchSource source(String id) { return new SearchSource(new SourceDocument(id, URI.create("https://example.org/" + id), "합성카페 성수점", "합성카페 성수점 주차 불가", null, 0), PageKind.DETAIL, SourceTier.OTHER, SourceCoverage.FULL, new ExplicitIdentity(null, "성수점", null), Map.of()); }
	private static TavilyBoundedResponse json(String body) { return new TavilyBoundedResponse(200, HttpHeaders.of(Map.of(), (a,b) -> true), body.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
	private static byte[] body(HttpRequest request) {
		var bytes = new ByteArrayOutputStream(); var done = new CompletableFuture<byte[]>();
		request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
			public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
			public void onNext(ByteBuffer buffer) { byte[] value = new byte[buffer.remaining()]; buffer.get(value); bytes.writeBytes(value); }
			public void onError(Throwable error) { done.completeExceptionally(error); }
			public void onComplete() { done.complete(bytes.toByteArray()); }
		}); return done.join();
	}
	private static class Access implements MapFirstCallAccess {
		final List<MapFirstCallObservation> observations = new ArrayList<>(); final List<SourceDocument> sources = new ArrayList<>(); MapFirstProviderFailure failure;
		Duration afterReservation; int reservations, closed;
		public void check() {
			if (failure != null && failure.hardStop()) throw failure;
			if (reservations > 0 && afterReservation != null && (afterReservation.isZero() || afterReservation.isNegative()))
				throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.DEADLINE, false, true);
		}
		public Duration remaining(Duration maximum) {
			check(); return reservations > 0 && afterReservation != null && afterReservation.compareTo(maximum) < 0 ? afterReservation : maximum;
		}
		public void failure(MapFirstProviderFailure value) { failure = value; }
		public void source(SourceDocument source, String method) { sources.add(source); }
		public Call reserve(MapFirstCallObservation.Stage stage) { reservations++; return new Call() { public void complete(MapFirstCallObservation value) { observations.add(value); } public void close() { closed++; } }; }
	}
}
