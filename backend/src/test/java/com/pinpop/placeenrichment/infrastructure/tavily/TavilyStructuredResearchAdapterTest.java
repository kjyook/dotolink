package com.pinpop.placeenrichment.infrastructure.tavily;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.*;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.SubmissionAccessFailure;
import com.pinpop.placeenrichment.domain.research.ResearchFact;

class TavilyStructuredResearchAdapterTest {
	private static final Instant NOW = Instant.parse("2026-09-12T01:00:00Z");
	private static final String SOURCE = "https://cafe.example.org/menu";
	private static final String SECOND = "https://blog.example.org/visit";
	private static final ExecutionContext EXECUTION =
			new ExecutionContext(new UUID(0, 1), 1, new UUID(0, 2));
	private static Request request() {
		return request(NOW);
	}
	private static Request request(Instant observedAt) {
		return new Request("123", "카페 온", "서울 마포구 와우산로 12", null, null, observedAt);
	}

	@Test
	void productionRequestIsMiniStructuredResearchWithoutPrivateInputsOrExtraTools() {
		Map<String, Object> body = TavilyResearchSchema.body(request());
		assertThat(body).containsEntry("model", "mini").containsEntry("stream", false);
		assertThat(((Map<?, ?>) body.get("output_schema")).containsKey("type")).isFalse();
		assertThat(body.get("input").toString()).contains("카페 온", "서울 마포구 와우산로 12")
				.doesNotContain(EXECUTION.jobId().toString(), EXECUTION.token().toString());
	}

	@Test
	void missingExecutionContextRejectsWithoutAnyProviderCall() {
		AtomicInteger calls = new AtomicInteger();
		TavilyHttpTransport transport = (wire, cap) -> {
			calls.incrementAndGet();
			return json(500, Map.of());
		};
		Request request = new Request("123", "카페 온", "서울 마포구 와우산로 12",
				null, null, NOW);

		Result result = adapter(transport, new MemoryReceipt()).research(request);

		assertThat(result.general().failure().reason())
				.isEqualTo(FailureReason.PROVIDER_POLICY_REJECTED);
		assertThat(result.businessHours().failure().reason())
				.isEqualTo(FailureReason.PROVIDER_POLICY_REJECTED);
		assertThat(calls).hasValue(0);
	}

	@Test
	void acceptsBroadWordingAndLinkedSiblingsWithoutTrustingUnreturnedSources() {
		Map<String, Object> content = content();
		content.put("features", List.of(item("text", "음악과 채광이 좋지만 좌석은 좁다는 후기", SOURCE)));
		content.put("menus", List.of(item("name", "소금빵", SOURCE),
				item("name", "다른 메뉴", "https://absent.example.org/menu")));
		content.put("prices", "malformed field must not erase menus");
		content.put("parking", List.of(Map.of("text", "인근 공영주차장 유료 이용", "availability", "CONDITIONAL",
				"source_urls", List.of(SOURCE))));
		Result result = parse(content);
		assertThat(result.general().facts()).hasSize(3);
		assertThat(result.general().validSubsetOnly()).isTrue();
		assertThat(result.general().facts()).noneMatch(f -> f.value() instanceof ResearchFact.Parking);
		assertThat(result.general().facts().getFirst().value().toString()).contains("좌석은 좁다는 후기");
	}

	@Test
	void keepsParkingNegationAndConditionsInsteadOfPromotingThemToAvailable() {
		Map<String, Object> content = content();
		content.put("parking", List.of(
				Map.of("text", "주차 가능하지 않음", "availability", "AVAILABLE",
						"source_urls", List.of(SOURCE)),
				Map.of("text", "매장 이용 시 주차 가능", "availability", "AVAILABLE",
						"source_urls", List.of(SOURCE)),
				Map.of("text", "평일에만 주차 가능", "availability", "AVAILABLE",
						"source_urls", List.of(SOURCE))));
		Result result = parse(content);
		assertThat(result.general().facts()).anyMatch(fact -> fact.value().equals(
				new ResearchFact.Parking(ResearchFact.Availability.UNAVAILABLE)));
		assertThat(result.general().facts()).noneMatch(fact -> fact.value().equals(
				new ResearchFact.Parking(ResearchFact.Availability.AVAILABLE)));
		assertThat(result.general().facts()).anyMatch(fact -> fact.value().toString()
				.contains("매장 이용 시 주차 가능"));
		assertThat(result.general().facts()).anyMatch(fact -> fact.value().toString()
				.contains("평일에만 주차 가능"));
	}

	@Test
	void rejectsInvalidParkingAvailabilityBeforeConditionalWordingWithoutErasingSiblings() {
		Map<String, Object> content = content();
		content.put("features", List.of());
		content.put("menus", List.of(item("name", "소금빵", SOURCE)));
		content.put("business_hours", List.of(hours(SOURCE, "2023-01-01", "09:00")));
		content.put("parking", List.of(
				Map.of("text", "인근 공영 주차장 이용", "availability", "BOGUS",
						"source_urls", List.of(SOURCE)),
				Map.of("text", "주말에만 주차 가능", "availability", "conditional",
						"source_urls", List.of(SOURCE)),
				Map.of("text", "주차장 제공", "availability", "AVAILABLE",
						"source_urls", List.of(SOURCE))));
		Result result = parse(content);
		assertThat(result.general().validSubsetOnly()).isTrue();
		assertThat(result.general().facts()).hasSize(2);
		assertThat(result.general().facts()).anyMatch(fact -> fact.value().equals(
				new ResearchFact.Parking(ResearchFact.Availability.AVAILABLE)));
		assertThat(result.general().facts()).noneMatch(fact -> fact.value() instanceof ResearchFact.SignatureFeature);
		assertThat(result.businessHours().facts()).hasSize(1);
	}

	@Test
	void choosesNewestExplicitSourceAndKeepsDateAndWebProvenance() {
		Map<String, Object> content = content();
		content.put("business_hours", List.of(hours(SOURCE, "2023-01-01", "09:00"),
				hours(SECOND, "2025-10-01", "10:00")));
		var selected = parse(content).businessHours().facts().getFirst();
		assertThat(selected.citations().getFirst().publishedAt()).isEqualTo(Instant.parse("2025-09-30T15:00:00Z"));
		assertThat(selected.citations().getFirst().retrievalMethod()).isEqualTo(ResearchFact.RetrievalMethod.TAVILY_RESEARCH);
		assertThat(((ResearchFact.BusinessHours) selected.value()).days().getFirst().openIntervals().getFirst().start())
				.isEqualTo("10:00");
	}

	@Test
	void acceptsTheObservedSeoulCalendarDateAfterKoreanMidnight() {
		Instant observedAt = Instant.parse("2026-09-11T16:00:00Z");
		Map<String, Object> content = content();
		content.put("business_hours", List.of(hours(SOURCE, "2026-09-12", "09:00")));
		Result result = TavilyResearchResultParser.parse(
				JsonSupport.JSON.readTree(JsonSupport.JSON.writeValueAsBytes(envelope(content))),
				request(observedAt));
		assertThat(result.businessHours().facts()).singleElement().satisfies(fact ->
				assertThat(fact.citations().getFirst().publishedAt())
						.isEqualTo(Instant.parse("2026-09-11T15:00:00Z")));
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"copyright 2025", "Copyright 2025", "COPYRIGHT 2025", "CoPyRiGhT 2025",
			"Footer\nCopyright 2025\nAll rights reserved", "저작권 2025", "수집일 2025-10-01", "검색일 2025-10-01",
			"© 2025 PinPop", "ⓒ 2025 PinPop", "(c) 2025 PinPop", "(C) 2025 PinPop",
			"2025 PinPop. All rights reserved", "2025 PinPop. ALL\nRIGHTS RESERVED"
	})
	void rejectsFooterDatesWithoutDiscardingOlderExplicitHoursOrGeneralFacts(String evidence) {
		Map<String, Object> content = content();
		Map<String, Object> footer = hours(SECOND, "2025-10-01", "10:00");
		footer.put("date_evidence", evidence);
		content.put("business_hours", List.of(footer));
		Result withoutValidDate = parse(content);
		assertThat(withoutValidDate.businessHours().status()).isEqualTo(StageStatus.NOT_FOUND);
		assertThat(withoutValidDate.businessHours().facts()).isEmpty();
		assertThat(withoutValidDate.general().facts()).hasSize(1);

		content.put("business_hours", List.of(hours(SOURCE, "2023-01-01", "09:00"), footer));
		Result withOlderPublication = parse(content);
		assertThat(withOlderPublication.businessHours().facts()).singleElement().satisfies(fact -> {
			assertThat(fact.citations().getFirst().publishedAt())
					.isEqualTo(Instant.parse("2022-12-31T15:00:00Z"));
			assertThat(((ResearchFact.BusinessHours) fact.value()).days().getFirst()
					.openIntervals().getFirst().start()).isEqualTo("09:00");
		});
		assertThat(withOlderPublication.businessHours().validSubsetOnly()).isTrue();
		assertThat(withOlderPublication.general().facts()).hasSize(1);
	}

	@Test
	void sameLatestDateConflictDoesNotCombineSchedulesOrEraseGeneralFacts() {
		Map<String, Object> content = content();
		content.put("business_hours", List.of(hours(SOURCE, "2025-10-01", "09:00"),
				hours(SECOND, "2025-10-01", "10:00")));
		Result result = parse(content);
		assertThat(result.businessHours().status()).isEqualTo(StageStatus.CONFLICTED);
		assertThat(result.businessHours().facts()).isEmpty();
		assertThat(result.general().facts()).hasSize(1);
	}

	@Test
	void unknownDatesRemainUnknownAndMalformedOrFutureDatesAreFieldLocal() {
		Map<String, Object> content = content();
		content.put("business_hours", List.of(hours(SOURCE, "2025-02-30", "08:00"),
				hours(SOURCE, "2099-01-01", "09:00"), hours(SECOND, "", "10:00")));
		Result result = parse(content);
		assertThat(result.businessHours().facts()).hasSize(1);
		assertThat(result.businessHours().facts().getFirst().citations().getFirst().publishedAt()).isNull();
		assertThat(result.businessHours().validSubsetOnly()).isTrue();
		assertThat(result.general().facts()).hasSize(1);
	}

	@Test
	void invalidExceptionIsRejectedBeforeThePersistenceBoundary() {
		Map<String, Object> content = content();
		Map<String, Object> candidate = hours(SOURCE, "2025-01-01", "09:00");
		candidate.put("exceptions", List.of(Map.of("kind", "NTH_WEEKDAY", "label", "아무날",
				"status", "CLOSED", "openIntervals", List.of(), "breakIntervals", List.of())));
		content.put("business_hours", List.of(candidate));
		assertThat(parse(content).businessHours().facts()).isEmpty();
		assertThat(parse(content).general().facts()).hasSize(1);
	}

	@Test
	void wrongPlaceAndDuplicateOrTrailingJsonAreRejected() {
		Map<String, Object> content = content();
		content.put("place_name", "다른 카페 부산점");
		content.put("address", "부산 해운대구 해운대로 999");
		assertThat(parse(content).general().failure().reason()).isEqualTo(FailureReason.SOURCE_IDENTITY_UNVERIFIED);
		assertThatThrownBy(() -> JsonSupport.JSON.readTree("{\"x\":1,\"x\":2}")).isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> JsonSupport.JSON.readTree("{} {}" )).isInstanceOf(RuntimeException.class);
	}

	@Test
	void handlesCreate201Pending202AndCompleted200WithOnlyOneCreate() {
		MemoryReceipt receipt = new MemoryReceipt();
		List<String> paths = new ArrayList<>();
		AtomicInteger polls = new AtomicInteger();
		TavilyHttpTransport transport = (wire, cap) -> {
			String path = wire.uri().getPath(); paths.add(path);
			if (path.equals("/extract")) return json(200, Map.of("results", List.of(), "failed_results", List.of()));
			if (path.equals("/research")) return json(201, Map.of("request_id", "research-1", "status", "pending"));
			if (polls.incrementAndGet() == 1) return json(202, Map.of("request_id", "research-1", "status", "in_progress"));
			return json(200, envelope(content()));
		};
		Result result = adapter(transport, receipt).research(request(), EXECUTION, 180_000);
		assertThat(result.general().status()).as(result.toString()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(paths).containsExactly("/extract", "/research", "/research/research-1", "/research/research-1");
		assertThat(receipt.polls).isEqualTo(2);
	}

	@Test
	void durableDeadlineUsesDatabaseClockInsteadOfWorkerWallClock() {
		ResearchSubmissionPort receipt = new ResearchSubmissionPort() {
			@Override public Reservation reserve(ExecutionContext execution, byte[] digest) {
				Instant databaseNow = Instant.parse("2000-01-01T00:00:00Z");
				return new Reservation(true, null, databaseNow, databaseNow.plusSeconds(900));
			}
			@Override public boolean accepted(ExecutionContext execution, String requestId) { return true; }
			@Override public boolean reservePoll(ExecutionContext execution, String requestId) { return true; }
		};
		TavilyHttpTransport transport = (wire, cap) -> wire.uri().getPath().equals("/extract")
				? json(200, Map.of("results", List.of(), "failed_results", List.of()))
				: wire.uri().getPath().equals("/research")
						? json(201, Map.of("request_id", "research-1", "status", "pending"))
						: json(200, envelope(content()));

		assertThat(adapter(transport, receipt).research(request(), EXECUTION, 180_000).general().status())
				.isEqualTo(StageStatus.AVAILABLE);
	}

	@Test
	void usableKakaoScheduleWinsAsAWholeOverResearchHours() {
		MemoryReceipt receipt = new MemoryReceipt();
		Map<String, Object> content = content();
		content.put("business_hours", List.of(hours(SOURCE, "2025-01-01", "10:00")));
		TavilyHttpTransport transport = (wire, cap) -> {
			String path = wire.uri().getPath();
			if (path.equals("/extract")) return json(200, Map.of("results", List.of(Map.of(
					"url", "https://place.map.kakao.com/123",
					"raw_content", "카페 온\n서울 마포구 와우산로 12\n월요일은 09:00-18:00 운영합니다.\n화요일은 휴무입니다.")), "failed_results", List.of()));
			if (path.equals("/research")) return json(201, Map.of("request_id", "research-1", "status", "pending"));
			return json(200, envelope(content));
		};
		Result result = adapter(transport, receipt).research(request(), EXECUTION, 180_000);
		var selected = result.businessHours().facts().getFirst();
		assertThat(selected.citations().getFirst().sourceKind()).isEqualTo(ResearchFact.SourceKind.KAKAO_MAP_PLACE_PAGE);
		assertThat(((ResearchFact.BusinessHours) selected.value()).days().getFirst().openIntervals().getFirst().start())
				.isEqualTo("09:00");
		assertThat(result.general().facts()).as(result.toString()).hasSize(1);
	}

	@Test
	void lostCreateResponseNeverCreatesAnotherPaidResearchOnRetry() {
		MemoryReceipt receipt = new MemoryReceipt();
		AtomicInteger creates = new AtomicInteger();
		TavilyHttpTransport transport = (wire, cap) -> {
			if (wire.uri().getPath().equals("/extract")) return json(200, Map.of("results", List.of(), "failed_results", List.of()));
			creates.incrementAndGet(); throw new IOException("private upstream error sentinel");
		};
		assertThat(adapter(transport, receipt).research(request(), EXECUTION, 180_000).general().failure().reason())
				.isEqualTo(FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE);
		assertThat(adapter(transport, receipt).research(request(), EXECUTION, 180_000).general().failure().reason())
				.isEqualTo(FailureReason.PROVIDER_POLICY_REJECTED);
		assertThat(creates.get()).isOne();
	}

	@Test
	void knownIdResumesGetAndTotalPollBudgetCannotResetAcrossAttempts() {
		MemoryReceipt receipt = new MemoryReceipt(); receipt.reserved = true; receipt.id = "research-1"; receipt.polls = 35;
		List<String> paths = new ArrayList<>();
		TavilyHttpTransport transport = (wire, cap) -> {
			paths.add(wire.uri().getPath());
			return wire.uri().getPath().equals("/extract")
					? json(200, Map.of("results", List.of(), "failed_results", List.of()))
					: json(202, Map.of("request_id", "research-1", "status", "in_progress"));
		};
		Result first = adapter(transport, receipt).research(request(), EXECUTION, 180_000);
		assertThat(first.general().failure().reason()).as(first.toString()).isEqualTo(FailureReason.PROVIDER_TIMEOUT);
		assertThat(adapter(transport, receipt).research(request(), EXECUTION, 180_000).general().failure().reason()).isEqualTo(FailureReason.PROVIDER_TIMEOUT);
		assertThat(paths.stream().filter(p -> p.equals("/research/research-1")).count()).isOne();
		assertThat(paths).doesNotContain("/research", "/search", "/crawl");
	}

	@Test
	void submissionDatabaseFailureIsNotConvertedToPermanentProviderFailure() {
		ResearchSubmissionPort receipt = new ResearchSubmissionPort() {
			@Override public Reservation reserve(ExecutionContext execution, byte[] digest) {
				Instant databaseNow = Instant.now();
				return new Reservation(false, "research-1", databaseNow, databaseNow.plusSeconds(900));
			}
			@Override public boolean accepted(ExecutionContext execution, String requestId) {
				return true;
			}
			@Override public boolean reservePoll(ExecutionContext execution, String requestId) {
				throw new SubmissionAccessFailure();
			}
		};
		TavilyHttpTransport transport = (wire, cap) -> json(200,
				Map.of("results", List.of(), "failed_results", List.of()));
		assertThatThrownBy(() -> adapter(transport, receipt).research(request(), EXECUTION, 180_000))
				.isInstanceOf(SubmissionAccessFailure.class);
	}


    @Test void freshResearchBillsOnceAndResumeBillsOnlyItsNewDirectExtract() {
        try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            MemoryReceipt receipt=new MemoryReceipt();
            var observed=new ObservedTavilyHttpTransport((wire,cap)->{
                if(wire.uri().getPath().equals("/extract")) return json(200,Map.of("results",List.of(),"failed_results",List.of(),"usage",Map.of("credits",2)));
                if(wire.method().equals("POST")) return json(201,Map.of("request_id","research-1"));
                var body=new LinkedHashMap<String,Object>(envelope(content()));body.put("usage",Map.of("credits",4));return json(200,body);
            },metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class,"tavily"));
            var adapter=adapter(observed,receipt);
            adapter.research(request(),EXECUTION,180000);adapter.research(request(),EXECUTION,180000);
            assertThat(metrics.count("pinpop.provider.dispatches","operation","research_create")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.dispatches","operation","research_poll")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.dispatches","operation","extract")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.usage.units","operation","research_run","unit","credit")).isEqualTo(4);
            assertThat(metrics.count("pinpop.provider.usage.units","operation","extract","unit","credit")).isEqualTo(4);
            assertThat(metrics.count("pinpop.provider.estimated.cost.usd","operation","research_run")).isCloseTo(0.032,org.assertj.core.data.Offset.offset(1e-12));
            assertThat(metrics.count("pinpop.provider.cost.observations","operation","research_run","state","estimated")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.cost.observations","operation","research_run","state","resumed_unaccounted")).isEqualTo(1);
        }
    }

    @Test void researchIdentityAndStatusAreValidatedBeforeAttemptSuccess() {
        for (String invalid : List.of("create", "identity", "status", "business")) {
            try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                var observed = new ObservedTavilyHttpTransport((wire, cap) -> {
                    if (wire.uri().getPath().equals("/extract")) return json(200, Map.of("results", List.of(), "usage", Map.of("credits", 2)));
                    if (wire.method().equals("POST")) return json(201, invalid.equals("create") ? Map.of() : Map.of("request_id", "research-1"));
                    var body = new LinkedHashMap<String, Object>(envelope(content()));
                    body.put("usage", Map.of("credits", 4));
                    if (invalid.equals("identity")) body.put("request_id", "other-run");
                    if (invalid.equals("status")) body.put("status", "future-status");
                    if (invalid.equals("business")) body.put("content", 17);
                    return json(200, body);
                }, metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class, "tavily"));
                adapter(observed, new MemoryReceipt()).research(request(), EXECUTION, 180000);
                assertThat(metrics.count("pinpop.provider.attempt.results", "operation", invalid.equals("create") ? "research_create" : "research_poll", "outcome", "invalid_response")).isOne();
                assertThat(metrics.count("pinpop.provider.cost.observations", "operation", "research_run", "state", invalid.equals("business") ? "estimated" : "missing_usage")).isOne();
                assertThat(metrics.count("pinpop.provider.estimated.cost.usd", "operation", "research_run")).isCloseTo(invalid.equals("business") ? 0.032 : 0, org.assertj.core.data.Offset.offset(1e-12));
            }
        }
    }

    @Test void researchResponseAfterDeadlineIsTimeoutWithUnknownUsage() {
        try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var observed = new ObservedTavilyHttpTransport((wire, cap) -> {
                if (wire.uri().getPath().equals("/extract")) return json(200, Map.of("results", List.of()));
                Thread.sleep(150);
                return json(201, Map.of("request_id", "research-1"));
            }, metrics.observer(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class, "tavily"));
            adapter(observed, new MemoryReceipt()).research(request(), EXECUTION, 100);
            assertThat(metrics.count("pinpop.provider.attempt.results", "operation", "research_create", "outcome", "timeout")).isOne();
            assertThat(metrics.count("pinpop.provider.cost.observations", "operation", "research_run", "state", "missing_usage")).isOne();
        }
    }

	private static TavilyStructuredResearchAdapter adapter(TavilyHttpTransport transport, ResearchSubmissionPort receipt) {
		return new TavilyStructuredResearchAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:34567"), null),
				transport, TavilyTelemetry.noop(), receipt, Duration.ZERO);
	}
	private static TavilyBoundedResponse json(int code, Object value) {
		return new TavilyBoundedResponse(code, HttpHeaders.of(Map.of("Content-Type", List.of("application/json")), (a, b) -> true),
				JsonSupport.JSON.writeValueAsBytes(value));
	}
	private static Result parse(Map<String, Object> content) {
		return TavilyResearchResultParser.parse(JsonSupport.JSON.readTree(JsonSupport.JSON.writeValueAsBytes(envelope(content))), request());
	}
	private static Map<String, Object> envelope(Map<String, Object> content) {
		return Map.of("request_id", "research-1", "status", "completed", "content", content,
				"sources", List.of(Map.of("url", SOURCE, "title", "카페 소개"), Map.of("url", SECOND, "title", "방문 후기")));
	}
	private static Map<String, Object> content() {
		return new LinkedHashMap<>(Map.of("place_name", "카페 온", "address", "서울 마포구 와우산로 12",
				"features", List.of(item("text", "채광이 좋다는 후기", SOURCE)), "menus", List.of(), "prices", List.of(),
				"parking", List.of(), "business_hours", List.of()));
	}
	private static Map<String, Object> item(String key, String text, String source) {
		return Map.of(key, text, "source_urls", List.of(source));
	}
	private static Map<String, Object> hours(String source, String date, String start) {
		List<Map<String, Object>> days = List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN").stream()
				.map(day -> Map.<String, Object>of("day", day, "status", "OPEN", "openIntervals",
						List.of(Map.of("start", start, "end", "21:00", "endsNextDay", false)), "breakIntervals", List.of())).toList();
		return new LinkedHashMap<>(Map.of("source_url", source, "published_date", date, "date_evidence", date.isBlank() ? "" : "게시일 " + date,
				"days", days, "exceptions", List.of()));
	}
	private static final class MemoryReceipt implements ResearchSubmissionPort {
		boolean reserved; String id; int polls;
		@Override public synchronized Reservation reserve(ExecutionContext execution, byte[] digest) {
			boolean create = !reserved; reserved = true;
			Instant databaseNow = Instant.now();
			return new Reservation(create, id, databaseNow, databaseNow.plusSeconds(900));
		}
		@Override public boolean accepted(ExecutionContext execution, String requestId) { id = requestId; return true; }
		@Override public boolean reservePoll(ExecutionContext execution, String requestId) { if (polls >= 36) return false; polls++; return true; }
	}
}
