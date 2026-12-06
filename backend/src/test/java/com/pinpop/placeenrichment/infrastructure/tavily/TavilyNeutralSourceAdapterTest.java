package com.pinpop.placeenrichment.infrastructure.tavily;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Flow;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static org.assertj.core.api.Assertions.*;

class TavilyNeutralSourceAdapterTest {
    static final Instant NOW = Instant.parse("2026-10-17T00:00:00Z");
    static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, "CAFE", NOW), "성수점");
    static final String TEXT = "합성카페 성수점\n서울 성동구 예시로 7\n주차 불가\n매일 09:00~20:00\n합성 라떼 6,000원";
    private static EnrichmentSourceProfile full(Source source) {
        return new EnrichmentSourceProfile(source, "fixture", "account", "app", "synthetic", "a".repeat(64), NOW.minusSeconds(1), NOW.plusSeconds(100), NOW.plusSeconds(200), "owner-purge",
            Arrays.stream(Capability.values()).sorted(Comparator.comparing(Enum::name)).toList(),
            List.of("address", "businessHours", "category", "keywords", "menus", "name", "parking", "photoCandidates", "prices"),
            source == Source.NAVER_PUBLIC_HTML ? List.of("address", "name") : List.of("address", "missingFields", "name", "selectedUrls"), List.of("description", "keywords"));
    }
    static final class Access implements NeutralEnrichmentCallAccess {
        final Map<NeutralEnrichmentCall.Operation, Integer> counts = new EnumMap<>(NeutralEnrichmentCall.Operation.class);
        final List<Observation> observations = new ArrayList<>();
        final Map<Source, EnrichmentSourceProfile> profiles = new EnumMap<>(Source.class);
        boolean query = true, revokedAfterReserve, revokeImagesAfterReserve, split; Duration remainingCap;
        Runnable dispatchGuard = () -> {};
        Access() { profiles.put(Source.TAVILY_WEB, full(Source.TAVILY_WEB)); profiles.put(Source.NAVER_PUBLIC_HTML, full(Source.NAVER_PUBLIC_HTML)); }
        public Instant now() { return NOW; } public void check() { }
        public Duration remaining(Duration maximum) { return remainingCap != null && remainingCap.compareTo(maximum) < 0 ? remainingCap : maximum; }
        public Optional<EnrichmentSourceProfile> profile(Source source) { return Optional.ofNullable(profiles.get(source)); }
        public boolean inputPermitsQuery(Set<String> fields) { assertThat(fields).containsExactlyInAnyOrder("name", "roadAddress"); return query; }
        public boolean inputPermitsModel(Set<String> fields) { return true; }
        public boolean available(NeutralEnrichmentCall.Operation op) { return counts.getOrDefault(op, 0) < op.maxDispatch(); }
        public Reservation reserve(NeutralEnrichmentDispatch request) {
            assertThat(available(request.operation())).isTrue(); counts.merge(request.operation(), 1, Integer::sum);
            if (revokedAfterReserve) query = false;
            if (revokeImagesAfterReserve) profiles.put(Source.TAVILY_WEB, withoutImages(full(Source.TAVILY_WEB), "FETCH_IMAGE"));
            return new Reservation() {
                public boolean splitPermitBudget(){return split;}
                public void preparePermit(){if(!split)beforeDispatch();}
                public void beforeDispatch() { dispatchGuard.run(); }
                public void complete(Observation observation) { observations.add(observation); }
                public void close() { }
            };
        }
    }
    private static NeutralEnrichmentDispatch authorization(NeutralEnrichmentCall.Operation op) {
        return new NeutralEnrichmentDispatch(op, Map.of(Source.TAVILY_WEB, Set.of("parking")),
            op == TAVILY_SEARCH ? Set.of("name", "address", "missingFields") : Set.of("selectedUrls"), Set.of(), Set.of());
    }
    @Test void sharedHttpTimeoutIsClampedAfterAuthorityTransactionConsumesBudget() {
        var access = new Access(); access.split = true; access.remainingCap = Duration.ofSeconds(10);
        access.dispatchGuard = () -> access.remainingCap = Duration.ofSeconds(2);
        var sends = new AtomicInteger();
        try (var adapter = adapter((request, cap) -> {
            assertThat(request.timeout()).contains(Duration.ofSeconds(2));
            sends.incrementAndGet();
            return json(Map.of("results", List.of(), "usage", Map.of("credits", 1)));
        }, access); var result = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
            assertThat(sends).hasValue(1);
        }
    }
    @Test void sharedDispatchUncertaintyStaysUnknownWhileConfirmedHttpFailuresStayTerminal(){
        for(boolean split:List.of(false,true))for(String failure:List.of("TIMEOUT","IO","INTERRUPT","HTTP")){
            var access=new Access();access.split=split;var sends=new AtomicInteger();
            try(var adapter=adapter((request,cap)->{
                sends.incrementAndGet();
                return switch(failure){
                    case "TIMEOUT"->throw new HttpTimeoutException("synthetic");
                    case "IO"->throw new IOException("synthetic");
                    case "INTERRUPT"->throw new InterruptedException("synthetic");
                    default->new TavilyBoundedResponse(500,HttpHeaders.of(Map.of(),(a,b)->true),new byte[0]);
                };
            },access)){
                if(failure.equals("INTERRUPT"))assertThatThrownBy(()->adapter.search(TARGET,Set.of(Field.PARKING),authorization(TAVILY_SEARCH)))
                    .isInstanceOf(split?NeutralEnrichmentExecutionPort.Interrupted.class:NeutralEnrichmentCallAccess.Stopped.class);
                else try(var result=adapter.search(TARGET,Set.of(Field.PARKING),authorization(TAVILY_SEARCH))){assertThat(result.search().outcome()).isEqualTo(SearchAcquisitionOutcome.SEARCH_FAILED);}
                var expected=split&&!failure.equals("HTTP")?NeutralEnrichmentCall.Outcome.UNKNOWN:switch(failure){
                    case "TIMEOUT"->NeutralEnrichmentCall.Outcome.TIMED_OUT;case "IO"->NeutralEnrichmentCall.Outcome.TRANSPORT_FAILED;
                    case "INTERRUPT"->NeutralEnrichmentCall.Outcome.CANCELLED;default->NeutralEnrichmentCall.Outcome.SERVER_ERROR;
                };
                assertThat(access.observations).singleElement().satisfies(o->{assertThat(o.outcome()).isEqualTo(expected);assertThat(o.tavilyCredits()).isNull();});
                assertThat(sends).hasValue(1);assertThat(access.counts).containsOnly(Map.entry(TAVILY_SEARCH,1));
            }finally{Thread.interrupted();}
        }
    }
    private static TavilyNeutralSourceAdapter adapter(TavilyHttpTransport transport, Access access) {
        return new TavilyNeutralSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), transport, access);
    }
    private static Map<String, Object> row(String suffix, String text) {
        return Map.of("url", "https://blog.example.org/" + suffix, "title", "합성카페 성수점", "content", text, "raw_content", text, "score", 0.9);
    }
    private static TavilyBoundedResponse json(Object value) { return new TavilyBoundedResponse(200, HttpHeaders.of(Map.of(), (a,b) -> true), JsonSupport.JSON.writeValueAsBytes(value)); }
    private static tools.jackson.databind.JsonNode body(HttpRequest request) throws Exception {
        var bytes = new ByteArrayOutputStream(); var done = new CompletableFuture<Void>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer buffer) { byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk); }
            public void onError(Throwable error) { done.completeExceptionally(error); }
            public void onComplete() { done.complete(null); }
        }); done.get(1, TimeUnit.SECONDS); return JsonSupport.JSON.readTree(bytes.toByteArray());
    }
    private static EnrichmentSourceProfile withoutImages(EnrichmentSourceProfile profile, String denied) {
        return new EnrichmentSourceProfile(profile.source(), profile.profileId(), profile.accountBinding(), profile.appBinding(), profile.evidenceReference(), profile.evidenceDigest(),
            profile.validFrom(), profile.validUntil(), profile.retentionDeadline(), profile.deletionObligation(),
            profile.capabilities().stream().filter(c -> !c.name().equals(denied)).toList(),
            profile.fieldAllowlist().stream().filter(f -> !f.equals(denied)).toList(), profile.queryInputFieldAllowlist(), profile.derivedOutputFieldAllowlist());
    }
    @Test void textOnlyGrantsNeverRequestOrRetainImagesInSearchOrExtract() {
        for (String denied : List.of("photoCandidates", "FETCH_IMAGE", "PERSIST_IMAGE", "after-reservation")) {
            var access = new Access(); access.profiles.put(Source.TAVILY_WEB, withoutImages(full(Source.TAVILY_WEB), denied));
            access.revokeImagesAfterReserve = denied.equals("after-reservation");
            try (var adapter = adapter((request, cap) -> {
                try { assertThat(body(request).path("include_images").booleanValue()).isFalse(); }
                catch (Exception error) { throw new IOException(error); }
                var item = new LinkedHashMap<>(row("a", TEXT + "\n![실내](https://images.example.org/body.jpg)"));
                item.put("images", List.of(Map.of("url", "https://images.example.org/page.jpg", "description", "실내")));
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                var extracted = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(search.search().sources()).hasSize(1);
                assertThat(extracted.sources().getFirst().outcome().usable()).isTrue();
                try (var selection = NaverDirectImageCandidates.select(null,
                    List.of(new NaverDirectImageCandidates.AcceptedPage(search.search().sources().getFirst().document().url(), 0)),
                    java.util.stream.Stream.concat(search.pages().stream(), extracted.pages().stream()).toList())) {
                    assertThat(selection.candidates()).isEmpty();
                }
            }
        }
    }
    @Test void invalidSearchEnvelopeOrRowsAreRecordedAsInvalidOutputExactlyOnce() {
        for (Object payload : List.of(Map.of(), Map.of("results", "invalid"), Map.of("results", List.of(Map.of("url", "https://example.org", "content", 42))))) {
            var access = new Access();
            try (var adapter = adapter((request, cap) -> json(payload), access);
                var result = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
                assertThat(result.search().outcome()).isEqualTo(SearchAcquisitionOutcome.SEARCH_FAILED);
                assertThat(access.observations).singleElement().satisfies(o -> assertThat(o.outcome()).isEqualTo(NeutralEnrichmentCall.Outcome.INVALID_OUTPUT));
                assertThat(access.counts.get(TAVILY_SEARCH)).isOne();
            }
        }
    }
    @Test void invalidExtractPayloadCannotRecordSuccessOrConsumeAdvancedSlot() {
        for (Object payload : List.of(Map.of(), Map.of("results", List.of(), "failed_results", List.of()),
            Map.of("results", List.of(row("unrequested", TEXT)), "failed_results", List.of()),
            Map.of("results", List.of(), "failed_results", List.of(Map.of("url", "https://blog.example.org/a", "error", 42))))) {
            var access = new Access();
            try (var adapter = adapter((request, cap) -> request.uri().getPath().equals("/search") ? json(Map.of("results", List.of(row("a", TEXT)))) : json(payload), access);
                var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                var extracted = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(access.observations.stream().map(NeutralEnrichmentCallAccess.Observation::outcome)).containsExactly(
                    NeutralEnrichmentCall.Outcome.SUCCEEDED, NeutralEnrichmentCall.Outcome.INVALID_OUTPUT);
                assertThat(access.counts).doesNotContainKey(TAVILY_EXTRACT_ADVANCED);
                assertThat(extracted.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
            }
        }
    }
    @Test void oneSearchContainsOnlyNameAddressAndMissingFieldsAndRequestsPageBoundImages() {
        var access = new Access(); var sent = new AtomicInteger();
        try (var adapter = adapter((request, cap) -> {
            sent.incrementAndGet();
            try {
                var body = body(request); assertThat(body.path("query").stringValue()).isEqualTo("합성카페 성수점 서울 성동구 예시로 7 주차");
                assertThat(body.path("search_depth").stringValue()).isEqualTo("basic"); assertThat(body.path("max_results").intValue()).isEqualTo(10);
                assertThat(body.path("include_images").booleanValue()).isTrue(); assertThat(request.timeout()).contains(Duration.ofSeconds(8));
            } catch (Exception error) { throw new IOException(error); }
            return json(Map.of("results", List.of(row("a", TEXT)), "images", List.of("https://images.example.org/UNBOUND.jpg")));
        }, access); var bundle = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
            assertThat(bundle.search().sources()).hasSize(1); assertThat(bundle.pages()).hasSize(1);
            assertThat(bundle.search().sources().getFirst().searchCoverage()).isEqualTo(SourceCoverage.PARTIAL);
            assertThatThrownBy(() -> adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))).isInstanceOf(IllegalArgumentException.class);
            assertThat(sent).hasValue(1); assertThat(access.counts.get(TAVILY_SEARCH)).isOne();
        }
    }
    @Test void basicAndAdvancedAreDistinctSlotsAndOnlyTheCurrentTransientUrlIsRetried() {
        var access = new Access(); var bodies = new ArrayList<tools.jackson.databind.JsonNode>(); var basicAt = new java.util.concurrent.atomic.AtomicLong();
        try (var adapter = adapter((request, cap) -> {
            try { bodies.add(body(request)); } catch (Exception error) { throw new IOException(error); }
            if (request.uri().getPath().equals("/search")) return json(Map.of("results", List.of(row("a", TEXT), row("b", TEXT), row("c", TEXT))));
            if (bodies.getLast().path("extract_depth").stringValue().equals("basic")) { basicAt.set(System.nanoTime()); return json(Map.of("results", List.of(row("a", TEXT)), "failed_results", List.of(
                Map.of("url", "https://blog.example.org/b", "error", "timeout"), Map.of("url", "https://blog.example.org/c", "error", "login required")))); }
            assertThat(Duration.ofNanos(System.nanoTime() - basicAt.get())).isGreaterThanOrEqualTo(MapFirstEvidence.DEFAULT_RETRY_BACKOFF);
            assertThat(bodies.getLast().path("urls")).hasSize(1); assertThat(bodies.getLast().path("urls").get(0).stringValue()).endsWith("/b");
            return json(Map.of("results", List.of(row("b", TEXT)), "failed_results", List.of()));
        }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
             var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
            assertThat(access.counts).containsEntry(TAVILY_SEARCH, 1).containsEntry(TAVILY_EXTRACT_BASIC, 1).containsEntry(TAVILY_EXTRACT_ADVANCED, 1);
            assertThat(acquired.sources().stream().filter(s -> s.outcome().usable())).hasSize(2);
            assertThat(acquired.sources().get(2).evidence()).isNull();
            assertThat(acquired.stamps().values()).allSatisfy(stamp -> assertThat(stamp.method()).isEqualTo(NeutralEnrichmentResult.RetrievalMethod.TAVILY_EXTRACT));
        }
    }
    @Test void insufficientTimeForDefaultBackoffDoesNotDispatchAdvanced() {
        var access = new Access();
        try (var adapter = adapter((request, cap) -> {
            if (request.uri().getPath().equals("/search")) return json(Map.of("results", List.of(row("a", TEXT))));
            access.remainingCap = Duration.ofMillis(900);
            return json(Map.of("results", List.of(), "failed_results", List.of(Map.of("url", "https://blog.example.org/a", "error", "timeout"))));
        }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
            var extracted = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
            assertThat(access.counts).containsEntry(TAVILY_EXTRACT_BASIC, 1).doesNotContainKey(TAVILY_EXTRACT_ADVANCED);
            assertThat(extracted.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
        }
    }
    @Test void searchTimeoutConsumesSlotAndRedeliveryCannotReacquireOrExtractLostInput() {
        var access = new Access(); var sent = new AtomicInteger();
        try (var adapter = adapter((request, cap) -> { sent.incrementAndGet(); throw new HttpTimeoutException("private-url-sentinel"); }, access);
             var result = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
            assertThat(result.search().sources()).isEmpty(); assertThat(result.search().outcome()).isEqualTo(SearchAcquisitionOutcome.SEARCH_FAILED);
        }
        try (var adapter = adapter((request, cap) -> { sent.incrementAndGet(); return json(Map.of()); }, access)) {
            assertThatThrownBy(() -> adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))).isInstanceOf(NeutralEnrichmentCallAccess.Stopped.class);
            assertThatThrownBy(() -> adapter.acquire(TARGET, List.of(), authorization(TAVILY_EXTRACT_BASIC))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(sent).hasValue(1); assertThat(access.counts.get(TAVILY_SEARCH)).isOne();
    }
    @Test void inputAndDestinationRightsFailBeforeNetworkAndRevisionChangeAfterReservationDoesNotSend() {
        for (int scenario = 0; scenario < 3; scenario++) {
            var access = new Access(); if (scenario == 0) access.query = false; if (scenario == 1) access.profiles.remove(Source.TAVILY_WEB); if (scenario == 2) access.revokedAfterReserve = true;
            var sent = new AtomicInteger();
            try (var adapter = adapter((request, cap) -> { sent.incrementAndGet(); return json(Map.of()); }, access)) {
                assertThatThrownBy(() -> adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))).isInstanceOf(NeutralEnrichmentCallAccess.Stopped.class);
            }
            assertThat(sent).hasValue(0); assertThat(access.counts.getOrDefault(TAVILY_SEARCH, 0)).isEqualTo(scenario == 2 ? 1 : 0);
        }
    }
    @Test void buildingNumberPrefixAndOtherStoreCannotPassTargetBinding() {
        var access = new Access();
        try (var adapter = adapter((request, cap) -> json(Map.of("results", List.of(row("wrong", TEXT.replace("예시로 7", "예시로 70")),
            Map.of("url", "https://blog.example.org/other", "title", "다른카페 강남점", "content", TEXT.replace("합성카페 성수점", "다른카페 강남점"))))), access);
             var result = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
            assertThat(result.search().sources()).isEmpty();
        }
    }
    @Test void unselectedOrPhotoUrlCannotBeSentToExtractAndMalformedResponsesDoNotRetry() {
        var access = new Access(); var sent = new AtomicInteger();
        try (var adapter = adapter((request, cap) -> { sent.incrementAndGet(); return json(Map.of("results", List.of(row("a", TEXT)))); }, access);
             var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
            var real = search.search().sources().getFirst();
            var fake = new SearchSource(new SourceDocument(real.document().sourceId(), URI.create("https://images.example.org/photo.jpg"), real.document().title(), real.document().text(), null, 0),
                real.pageKind(), real.tier(), real.searchCoverage(), real.explicitIdentity(), Map.of());
            assertThatThrownBy(() -> adapter.acquire(TARGET, List.of(fake), authorization(TAVILY_EXTRACT_BASIC))).isInstanceOf(IllegalArgumentException.class);
            assertThat(sent).hasValue(1);
        }
    }
    @Test void missingAddressCandidateCanVerifyInExtractWithoutSearchImageVeto() {
        var access = new Access(); String image = "https://images.example.org/restored.jpg";
        try (var adapter = adapter((request, cap) -> {
            var item = new LinkedHashMap<>(row("a", request.uri().getPath().equals("/search")
                ? "합성카페 성수점\n주차 후기\n![실내](" + image + ")" : TEXT + "\n![실내](" + image + ")"));
            item.put("images", List.of(Map.of("url", image, "description", "실내")));
            if (request.uri().getPath().equals("/extract")) item.remove("title");
            return json(Map.of("results", List.of(item), "failed_results", List.of()));
        }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
             var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
            var source = search.search().sources().getFirst();
            assertThat(source.explicitIdentity()).isEqualTo(ExplicitIdentity.none());
            assertThat(source.document().text()).doesNotContain("예시로", image);
            assertThat(acquired.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
            assertThat(acquired.sources().getFirst().evidence().layers().getFirst().title()).isEmpty();
            try (var images = NaverDirectImageCandidates.select(null, List.of(new NaverDirectImageCandidates.AcceptedPage(source.document().url(), 0)),
                Stream.concat(search.pages().stream(), acquired.pages().stream()).toList())) {
                assertThat(images.candidates()).singleElement().satisfies(c -> assertThat(c.url()).isEqualTo(URI.create(image)));
            }
            assertThat(access.counts).containsExactlyInAnyOrderEntriesOf(Map.of(TAVILY_SEARCH, 1, TAVILY_EXTRACT_BASIC, 1));
        }
    }
    @Test void observedRegionAliasDoesNotRequireCopyingTheQueryIntoExplicitIdentity() {
        var target = new TargetProfile(new Target("검토피자 본점", "부산 중구 검토로 31", null, "RESTAURANT", NOW), "본점");
        var access = new Access(); String raw = "검토피자 본점\n부산광역시 중구 검토로31\n주차 불가";
        try (var adapter = adapter((request, cap) -> json(Map.of("results", List.of(Map.of("url", "https://blog.example.org/pizza", "title", "검토피자 본점", "content", raw)))), access);
             var search = adapter.search(target, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
            assertThat(search.search().sources()).singleElement().satisfies(source -> {
                assertThat(source.explicitIdentity()).isEqualTo(ExplicitIdentity.none()); assertThat(source.document().text()).isEqualTo(raw);
                assertThat(NaverNeutralSourceSelection.inspect(target, source).verified()).isTrue();
            });
        }
    }
    @Test void conflictingUnverifiedAndBlockedBodiesNeverRestoreVerifiedSearch() {
        for (String body : List.of(TEXT.replace("성수점", "강남점"), TEXT.replace("예시로 7", "예시로 70"),
                TEXT.replace("서울 성동구", "부산 중구"), "합성카페 성수점\n주차 불가", TEXT + "\naccess denied", "서울 성동구 예시로 7\n주차 불가")) {
            var access = new Access();
            try (var adapter = adapter((request, cap) -> {
                var item = new LinkedHashMap<>(row("a", request.uri().getPath().equals("/search") ? TEXT : body));
                if (request.uri().getPath().equals("/extract")) item.remove("title");
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(acquired.sources()).singleElement().satisfies(s -> {
                    assertThat(s.outcome()).isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID); assertThat(s.evidence()).isNull();
                });
                assertThat(acquired.pages()).isEmpty(); assertThat(acquired.stamps()).isEmpty();
                assertThat(access.counts).doesNotContainKey(TAVILY_EXTRACT_ADVANCED);
            }
        }
    }
    @Test void transportFallbackRequiresVerifiedSearchAndPreservesItsActualRetrievalStamp() {
        for (boolean verified : List.of(false, true)) {
            var access = new Access();
            try (var adapter = adapter((request, cap) -> {
                if (request.uri().getPath().equals("/search")) return json(Map.of("results", List.of(row("a", verified ? TEXT : "합성카페 성수점\n주차 후기"))));
                access.remainingCap = Duration.ofMillis(800); throw new HttpTimeoutException("synthetic-timeout");
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(acquired.sources().getFirst().outcome().usable()).isEqualTo(verified);
                assertThat(acquired.stamps()).hasSize(verified ? 1 : 0);
                acquired.stamps().values().forEach(s -> assertThat(s.method()).isEqualTo(NeutralEnrichmentResult.RetrievalMethod.TAVILY_SEARCH));
                assertThat(access.counts).doesNotContainKey(TAVILY_EXTRACT_ADVANCED);
            }
        }
    }
    @Test void unsolicitedRowImageVariantsAreRedactedEvenWithoutImageGrants() {
        var access = new Access(); access.profiles.put(Source.TAVILY_WEB, withoutImages(full(Source.TAVILY_WEB), "FETCH_IMAGE"));
        String original = "https://images.example.org/original.jpg?signature=synthetic-sentinel", variant = "https://images.example.org/thumb.jpg";
        try (var adapter = adapter((request, cap) -> {
            var item = new LinkedHashMap<>(row("a", TEXT + "\n" + original + "\n" + variant));
            item.put("images", List.of(Map.of("original_url", original, "url", variant, "description", "실내")));
            return json(Map.of("results", List.of(item), "failed_results", List.of()));
        }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
             var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
            assertThat(search.search().sources().getFirst().document().text()).doesNotContain(original, variant, "synthetic-sentinel");
            assertThat(acquired.sources().getFirst().evidence().layers().getFirst().text()).doesNotContain(original, variant, "synthetic-sentinel");
            try (var selection = NaverDirectImageCandidates.select(null, List.of(new NaverDirectImageCandidates.AcceptedPage(URI.create("https://blog.example.org/a"), 0)),
                Stream.concat(search.pages().stream(), acquired.pages().stream()).toList())) { assertThat(selection.candidates()).isEmpty(); }
        }
    }
    @Test void unsafeRawImageOriginalCannotLeakOrDiscardItsSafeThumbnail() {
        for (boolean grant : List.of(false, true)) for (String original : List.of("http://images.example.org/original.jpg?signature=unsafe-sentinel", "https://user:secret@images.example.org/original.jpg?signature=unsafe-sentinel")) {
            var access = new Access(); if (!grant) access.profiles.put(Source.TAVILY_WEB, withoutImages(full(Source.TAVILY_WEB), "FETCH_IMAGE"));
            String thumb = "https://images.example.org/safe-thumb.jpg";
            try (var adapter = adapter((request, cap) -> {
                var item = new LinkedHashMap<>(row("a", TEXT + "\n" + original + "\n" + thumb));
                item.put("images", List.of(Map.of("original_url", original, "url", thumb, "description", "실내")));
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(search.search().sources().getFirst().document().text()).doesNotContain(original, thumb, "unsafe-sentinel", "user:secret");
                assertThat(acquired.sources().getFirst().evidence().layers().getFirst().text()).doesNotContain(original, thumb, "unsafe-sentinel", "user:secret");
                assertThat(MapFirstEvidence.modelDocument(TARGET, acquired.sources().getFirst(), 0).text()).doesNotContain(original, thumb, "unsafe-sentinel", "user:secret");
                try (var photos = NaverDirectImageCandidates.select(null, List.of(new NaverDirectImageCandidates.AcceptedPage(URI.create("https://blog.example.org/a"), 0)),
                    Stream.concat(search.pages().stream(), acquired.pages().stream()).toList())) {
                    assertThat(photos.candidates()).hasSize(grant ? 1 : 0); photos.candidates().forEach(c -> assertThat(c.url()).isEqualTo(URI.create(thumb)));
                }
            }
        }
    }
    @Test void foreignOwnedAddressAndParkingDirectionsCannotSupplyExtractIdentityOrPhotos() {
        for (String body : List.of("합성카페 성수점\n다른카페 강남점: 서울 성동구 예시로 7\n주차 가능",
                "합성카페 성수점\n주차 안내\n서울 성동구 예시로 7\n주차 가능",
                TEXT + "\n다른카페 강남점\n주차 가능", TEXT + "\n다른카페 강남점: 주차 가능",
                TEXT + "\n- 다른카페 강남점\n주차 가능", TEXT + "\n다른카페 강남점 | 주차 가능")) {
            var access = new Access(); String image = "https://images.example.org/foreign.jpg";
            try (var adapter = adapter((request, cap) -> {
                var item = new LinkedHashMap<>(row("a", request.uri().getPath().equals("/search") ? TEXT : body + "\n![실내](" + image + ")"));
                item.put("images", List.of(Map.of("url", image, "description", "실내")));
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(acquired.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID);
                assertThat(acquired.sources().getFirst().evidence()).isNull(); assertThat(acquired.pages()).isEmpty();
                assertThat(access.counts).doesNotContainKey(TAVILY_EXTRACT_ADVANCED);
            }
        }
    }
    @Test void factsAndPhotosShareTheSameArticleScopeBeforeCommentChrome() {
        for (String prefix : List.of("", "# 합성카페 성수점\n")) for (String comment : List.of("# 댓글\n댓글을 작성하려면 로그인이 필요합니다", "## 댓글", "댓글은 로그인 후 이용 가능합니다", "댓글 3개", "댓글3개", "댓글 (3개)", "Comments (3)", "댓글: 3건"))
            for (boolean shared : List.of(false, true)) {
            var access = new Access(); String own = "https://images.example.org/own.jpg", foreign = shared ? own : "https://images.example.org/foreign-comment.jpg";
            String body = prefix + TEXT + "\n![매장 실내](" + own + ")\n" + comment + "\n주차 가능\n![댓글 실내](" + foreign + ")";
            try (var adapter = adapter((request, cap) -> {
                var item = new LinkedHashMap<>(row("a", body));
                item.put("images", List.of(Map.of("url", own, "description", "실내"), Map.of("url", foreign, "description", "실내"), Map.of("url", "https://images.example.org/unbound.jpg", "description", "실내")));
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(acquired.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
                assertThat(acquired.sources().getFirst().evidence().containsQuote("주차 가능")).isFalse();
                try (var photos = NaverDirectImageCandidates.select(null, List.of(new NaverDirectImageCandidates.AcceptedPage(URI.create("https://blog.example.org/a"), 0)),
                    Stream.concat(search.pages().stream(), acquired.pages().stream()).toList())) {
                    assertThat(photos.candidates()).as(prefix + comment + shared).hasSize(shared ? 0 : 1);
                    photos.candidates().forEach(c -> assertThat(c.url()).isEqualTo(URI.create(own)));
                }
            }
        }
    }
    @Test void sameLevelPracticalHeadingsCannotRecutTheVerifiedPhotoSection() {
        for (boolean comments : List.of(false, true)) for (String heading : List.of("# 메뉴", "## 주차", "# 운영시간")) {
            var access = new Access(); String image = "https://images.example.org/own.jpg", foreign = "https://images.example.org/comment.jpg";
            String body = "# 합성카페 성수점\n" + TEXT + "\n" + heading + "\n![메뉴와 실내](" + image + ")"
                + (comments ? "\n댓글\n![댓글 실내](" + foreign + ")" : "");
            try (var adapter = adapter((request, cap) -> {
                var item = new LinkedHashMap<>(row("a", body));
                item.put("images", List.of(Map.of("url", image, "description", "메뉴와 실내")));
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(acquired.sources().getFirst().evidence().containsQuote("주차 불가")).isTrue();
                for (var page : List.of(search.pages().getFirst(), acquired.pages().getFirst())) {
                    try (var photos = NaverDirectImageCandidates.select(null, List.of(new NaverDirectImageCandidates.AcceptedPage(URI.create("https://blog.example.org/a"), 0)), List.of(page))) {
                        assertThat(photos.candidates()).as(heading + comments).singleElement().satisfies(c -> {
                            assertThat(c.url()).isEqualTo(URI.create(image)); assertThat(c.basis()).isEqualTo(MapFirstImageCandidates.Basis.BODY);
                        });
                    }
                }
            }
        }
    }
    @Test void mobileAndDesktopNaverBlogsHaveTheSameEditorialTier() {
        var access = new Access();
        try (var adapter = adapter((request, cap) -> json(Map.of("results", List.of(
            Map.of("url", "https://blog.naver.com/writer/123", "title", "합성카페 성수점", "content", TEXT),
            Map.of("url", "https://m.blog.naver.com/writer/456", "title", "합성카페 성수점", "content", TEXT + "\n후기")))), access);
             var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
            assertThat(search.search().sources()).hasSize(2).allSatisfy(s -> assertThat(s.tier()).isEqualTo(SourceTier.EDITORIAL));
        }
    }
    @Test void mixedPageKeepsOnlyTargetFactsAndBodyBoundPhotosIncludingSharedVariantVeto() {
        for (boolean shared : List.of(false, true)) {
            var access = new Access(); String good = "https://images.example.org/target.jpg", bad = shared ? good : "https://images.example.org/other.jpg";
            String body = "# 합성카페 성수점\n" + TEXT + "\n![실내](" + good + ")\n# 다른카페 강남점\n서울 강남구 검토로 9\n주차 가능\n![실내](" + bad + ")";
            try (var adapter = adapter((request, cap) -> {
                var item = new LinkedHashMap<>(row("a", request.uri().getPath().equals("/search") ? "합성카페 성수점\n주차 후기" : body));
                item.put("images", List.of(Map.of("url", good, "description", "실내"), Map.of("url", bad, "description", "실내"), Map.of("url", "https://images.example.org/unbound.jpg", "description", "실내")));
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                assertThat(acquired.sources().getFirst().evidence().containsQuote("주차 가능")).isFalse();
                try (var selection = NaverDirectImageCandidates.select(null, List.of(new NaverDirectImageCandidates.AcceptedPage(URI.create("https://blog.example.org/a"), 0)),
                    Stream.concat(search.pages().stream(), acquired.pages().stream()).toList())) {
                    assertThat(selection.candidates()).hasSize(shared ? 0 : 1);
                    selection.candidates().forEach(c -> assertThat(c.url()).isEqualTo(URI.create(good)));
                }
            }
        }
    }
    @Test void imageCaptionCannotSupplyAnOtherwiseAbsentVenueAddress() {
        var access = new Access(); String body = "합성카페 성수점\n주차 불가\n![서울 성동구 예시로 7](https://images.example.org/photo.jpg)";
        try (var adapter = adapter((request, cap) -> json(Map.of("results", List.of(row("a", body)), "failed_results", List.of())), access);
             var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
             var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
            assertThat(search.search().sources()).hasSize(1);
            assertThat(acquired.sources().getFirst().evidence()).isNull();
        }
    }
    @Test void extractRetainsTheObservedSearchDateUnlessItReturnsItsOwnDate() {
        for(String extractDate:List.of("absent","","  ","2026-10-02")) {
            boolean explicit=extractDate.equals("2026-10-02"); var access=new Access();
            try(var adapter=adapter((request,cap)->{
                var item=new LinkedHashMap<>(row("a",TEXT));
                if(request.uri().getPath().equals("/search"))item.put("published_date","2026-10-01");
                else if(!extractDate.equals("absent"))item.put("published_date",extractDate);
                return json(Map.of("results",List.of(item),"failed_results",List.of()));
            },access);var search=adapter.search(TARGET,Set.of(Field.PARKING),authorization(TAVILY_SEARCH));
                var acquired=adapter.acquire(TARGET,search.search().sources(),authorization(TAVILY_EXTRACT_BASIC))) {
                String date=explicit?"2026-10-02":"2026-10-01";
                var result=acquired.sources().getFirst();assertThat(result.outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
                assertThat(result.source().document().publishedDate()).isEqualTo(date);
                assertThat(result.evidence().layers().getFirst().publishedDate()).isEqualTo(date);
                assertThat(acquired.stamps().get(result.source().document().sourceId()).publishedAt()).isEqualTo(Instant.parse(date+"T00:00:00Z"));
            }
        }
    }

    @Test void fieldlessVerifiedExtractKeepsSearchEvidenceStampAndActualExtractPhotos() {
        for (String extra : List.of("", "\n방문 후기")) {
            var access = new Access(); String image = "https://images.example.org/actual-extract-interior.jpg";
            try (var adapter = adapter((request, cap) -> {
                boolean search = request.uri().getPath().equals("/search");
                var item = new LinkedHashMap<>(row("a", search ? TEXT : "합성카페 성수점\n서울 성동구 예시로 7" + extra + "\n![실내](" + image + ")"));
                item.put("published_date", search ? "2026-10-15" : "2026-10-16");
                if (!search) item.put("images", List.of(Map.of("url", image, "description", "실내")));
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH));
                 var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                var source = acquired.sources().getFirst();
                assertThat(source.outcome()).isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
                assertThat(source.evidence().containsQuote("주차 불가")).isTrue();
                assertThat(source.evidence().layers()).singleElement().satisfies(layer -> {
                    assertThat(layer.kind()).isEqualTo(MapFirstEvidence.EvidenceLayerKind.SEARCH); assertThat(layer.publishedDate()).isEqualTo("2026-10-15");
                });
                assertThat(acquired.stamps().get(source.source().document().sourceId()).method()).isEqualTo(NeutralEnrichmentResult.RetrievalMethod.TAVILY_SEARCH);
                assertThat(acquired.stamps().get(source.source().document().sourceId()).publishedAt()).isEqualTo(Instant.parse("2026-10-15T00:00:00Z"));
                try (var images = NaverDirectImageCandidates.select(null, List.of(new NaverDirectImageCandidates.AcceptedPage(source.source().document().url(), 0)),
                    Stream.concat(search.pages().stream(), acquired.pages().stream()).toList())) {
                    assertThat(images.candidates()).singleElement().satisfies(candidate -> assertThat(candidate.url()).isEqualTo(URI.create(image)));
                }
                assertThat(access.counts).containsExactlyInAnyOrderEntriesOf(Map.of(TAVILY_SEARCH, 1, TAVILY_EXTRACT_BASIC, 1));
            }
        }
    }
    @Test void titleOnlyBlockCannotEnterSearchOrRestoreEarlierSearchThroughExtract() {
        for (String title : List.of("Access denied", "로그인이 필요합니다")) for (boolean blockSearch : List.of(false, true)) {
            var access = new Access();
            try (var adapter = adapter((request, cap) -> {
                var item = new LinkedHashMap<>(row("a", TEXT));
                if (blockSearch || request.uri().getPath().equals("/extract")) item.put("title", title);
                return json(Map.of("results", List.of(item), "failed_results", List.of()));
            }, access); var search = adapter.search(TARGET, Set.of(Field.PARKING), authorization(TAVILY_SEARCH))) {
                if (blockSearch) assertThat(search.search().sources()).isEmpty();
                else try (var acquired = adapter.acquire(TARGET, search.search().sources(), authorization(TAVILY_EXTRACT_BASIC))) {
                    assertThat(acquired.sources()).singleElement().satisfies(source -> {
                        assertThat(source.outcome()).isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID); assertThat(source.evidence()).isNull();
                    });
                    assertThat(acquired.pages()).isEmpty(); assertThat(acquired.stamps()).isEmpty();
                }
                assertThat(access.counts).doesNotContainKey(TAVILY_EXTRACT_ADVANCED);
            }
        }
    }

    @Test void v4KeepsParkingWithFooterAndSkipsOneMalformedSearchAndExtractMember(){
        var access=new Access();var origin=URI.create("http://127.0.0.1:3456");
        TavilyHttpTransport transport=(request,cap)->{
            if(request.uri().getPath().equals("/search"))return json(Map.of("results",List.of(
                Map.of("url","https://bad.example.org/row","content",42),row("one","건물 뒤 공영주차장 이용. 로그인 이용약관 cookies"),
                row("two","주차는 인근 공영 주차장 이용"),row("three","주차 안내 확인"))));
            return json(Map.of("results",List.of(Map.of("url","https://blog.example.org/one","raw_content","건물 뒤편 공영주차장 이용. 로그인 약관"),
                Map.of("url","https://blog.example.org/two","raw_content",42)),"failed_results",List.of(Map.of("url","https://blog.example.org/three","error","login required"))));
        };
        try(var adapter=new TavilyNeutralSourceAdapter(new TavilyEndpoint(origin,null),transport,access,NaverParserVersion.V4);
            var search=adapter.search(TARGET,Set.of(Field.PARKING),authorization(TAVILY_SEARCH))){
            assertThat(search.search().sources()).hasSize(3);
            var chosen=new SourceSelector().selectForMissing(TARGET,search.search().sources(),Set.of(Field.PARKING),NaverMinimalSourceSelection::eligible).selected();
            assertThat(chosen).hasSize(3);
            try(var acquired=adapter.acquire(TARGET,chosen,authorization(TAVILY_EXTRACT_BASIC))){
                assertThat(acquired.sources().stream().filter(s->s.outcome().usable())).hasSize(2);
                assertThat(acquired.sources()).anySatisfy(s->{assertThat(s.outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);assertThat(s.evidence().layers().getFirst().text()).contains("공영주차장");});
            }
            assertThat(access.counts).containsEntry(TAVILY_SEARCH,1).containsEntry(TAVILY_EXTRACT_BASIC,1).doesNotContainKey(TAVILY_EXTRACT_ADVANCED);
        }
    }
    @Test void v4ExtractGateCannotRestoreSearchEvidenceOrPhotosButKeepsItsNormalSibling(){
        for(String gate:List.of("Access Denied\nReference #18.abc123", "<html><head><title>Place</title></head><body><h1>Access Denied</h1><p>Reference #18</p></body></html>",
                "Please sign in to continue. Forgot your password?", "로그인이 필요합니다.\n아이디/비밀번호 찾기 회원가입 홈으로")){
            var access=new Access();var origin=URI.create("http://127.0.0.1:3456");
            TavilyHttpTransport transport=(request,cap)->{
                boolean search=request.uri().getPath().equals("/search");var rows=new ArrayList<Map<String,Object>>();
                for(String suffix:List.of("gate","normal")){
                    String image="https://images.example.org/"+suffix+".jpg";
                    var item=new LinkedHashMap<String,Object>(row(suffix,search||suffix.equals("normal")?TEXT+"\n![실내]("+image+")":gate));
                    item.put("images",List.of(Map.of("url",image,"description","실내")));rows.add(item);
                }
                return json(Map.of("results",rows,"failed_results",List.of()));
            };
            try(var adapter=new TavilyNeutralSourceAdapter(new TavilyEndpoint(origin,null),transport,access,NaverParserVersion.V4);
                var search=adapter.search(TARGET,Set.of(Field.PARKING),authorization(TAVILY_SEARCH));
                var acquired=adapter.acquire(TARGET,search.search().sources(),authorization(TAVILY_EXTRACT_BASIC))){
                var blocked=acquired.sources().stream().filter(source->source.source().document().url().getPath().equals("/gate")).findFirst().orElseThrow();
                assertThat(blocked.outcome()).isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID);assertThat(blocked.coverage()).isEqualTo(SourceCoverage.BLOCKED);
                assertThat(blocked.evidence()).isNull();assertThat(NaverMinimalSourceSelection.usable(blocked)).isEmpty();
                var accepted=acquired.sources().stream().filter(source->source.outcome().usable()).toList();assertThat(accepted).hasSize(1);
                assertThat(acquired.stamps()).containsOnlyKeys(accepted.getFirst().source().document().sourceId());
                assertThat(acquired.pages()).hasSize(1);
                try(var photos=NaverDirectImageCandidates.select(null,List.of(new NaverDirectImageCandidates.AcceptedPage(URI.create("https://blog.example.org/normal"),0)),
                    Stream.concat(search.pages().stream(),acquired.pages().stream()).toList())){
                    assertThat(photos.candidates()).singleElement().satisfies(photo->assertThat(photo.url()).isEqualTo(URI.create("https://images.example.org/normal.jpg")));
                }
                assertThat(access.counts).containsExactlyInAnyOrderEntriesOf(Map.of(TAVILY_SEARCH,1,TAVILY_EXTRACT_BASIC,1));
            }
        }
    }
    @Test void v4MalformedOrOrdinaryTransportFailureStillUsesTheSearchSnippet(){
        for(String failure:List.of("malformed","transport","fieldless")){
            var access=new Access();var origin=URI.create("http://127.0.0.1:3456");
            TavilyHttpTransport transport=(request,cap)->{
                if(request.uri().getPath().equals("/search"))return json(Map.of("results",List.of(row("one",TEXT))));
                if(failure.equals("transport"))throw new IOException("synthetic transport");
                Object raw=failure.equals("malformed")?7:"...";
                return json(Map.of("results",List.of(Map.of("url","https://blog.example.org/one","title","후기","raw_content",raw)),"failed_results",List.of()));
            };
            try(var adapter=new TavilyNeutralSourceAdapter(new TavilyEndpoint(origin,null),transport,access,NaverParserVersion.V4);
                var search=adapter.search(TARGET,Set.of(Field.PARKING),authorization(TAVILY_SEARCH));
                var acquired=adapter.acquire(TARGET,search.search().sources(),authorization(TAVILY_EXTRACT_BASIC))){
                var source=acquired.sources().getFirst();assertThat(source.outcome()).isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
                assertThat(source.coverage()).isNotEqualTo(SourceCoverage.BLOCKED);assertThat(source.evidence().containsQuote("주차 불가")).isTrue();
                assertThat(acquired.stamps().get(source.source().document().sourceId()).method()).isEqualTo(NeutralEnrichmentResult.RetrievalMethod.TAVILY_SEARCH);
                assertThat(access.counts).containsExactlyInAnyOrderEntriesOf(Map.of(TAVILY_SEARCH,1,TAVILY_EXTRACT_BASIC,1));
            }
        }
    }
    @Test void malformedDuplicateCannotClaimTheUrlBeforeAValidExtractMember(){
        var access=new Access();var origin=URI.create("http://127.0.0.1:3456");
        TavilyHttpTransport transport=(request,cap)->{
            if(request.uri().getPath().equals("/search"))return json(Map.of("results",List.of(row("one","합성카페의 방문 후기"))));
            return json(Map.of("results",List.of(Map.of("url","https://blog.example.org/one","raw_content",7),
                Map.of("url","https://blog.example.org/one","raw_content","건물 뒤편 공영주차장 이용","title","합성카페")),
                "failed_results",List.of(Map.of("url","https://blog.example.org/one","error","late failed duplicate"))));
        };
        try(var adapter=new TavilyNeutralSourceAdapter(new TavilyEndpoint(origin,null),transport,access,NaverParserVersion.V4);
            var search=adapter.search(TARGET,Set.of(Field.PARKING),authorization(TAVILY_SEARCH));
            var acquired=adapter.acquire(TARGET,search.search().sources(),authorization(TAVILY_EXTRACT_BASIC))){
            assertThat(acquired.sources()).singleElement().satisfies(source->{assertThat(source.outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);assertThat(source.evidence().layers().getFirst().text()).isEqualTo("건물 뒤편 공영주차장 이용");});
            assertThat(access.counts).containsExactlyInAnyOrderEntriesOf(Map.of(TAVILY_SEARCH,1,TAVILY_EXTRACT_BASIC,1));
        }
    }

}
