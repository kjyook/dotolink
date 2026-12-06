package com.pinpop.placeenrichment.infrastructure.tavily;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.*;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class TavilyPlaceImagesContractTest {
    private static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, null,
            Instant.parse("2026-10-13T00:00:00Z")), "성수점");
    private static final URI A = URI.create("https://example.org/a"), B = URI.create("https://example.org/b");

    @Test void officialWireShapesBindByResultUrlAndIgnoreUnselectedAndQueryLevelImages() throws Exception {
        Access access = new Access(); List<JsonNode> requests = new ArrayList<>(); List<Page> pages = new ArrayList<>();
        var adapter = adapter(access, (request, cap) -> {
            requests.add(JsonSupport.JSON.readTree(body(request)));
            return json(fixture(request.uri().getPath().equals("/search") ? "search-page-images.json" : "extract-page-images.json"));
        });
        var search = adapter.searchWithImages(TARGET, Set.of(Field.PARKING), () -> {}, pages::add);
        var selected = search.sources().subList(0, 2);
        var acquired = adapter.acquireWithImages(TARGET, selected, () -> {}, pages::add);
        assertThat(acquired.advancedCalls()).isZero();
        assertThat(requests).hasSize(2).allSatisfy(request -> {
            assertThat(request.path("include_images").booleanValue()).isTrue();
            assertThat(request.has("include_image_descriptions")).isFalse();
        });
        try (Selection result = select(List.of(A, B), pages)) {
            assertThat(result.basis()).isEqualTo(Basis.PAGE_IMAGES);
            assertThat(urls(result)).containsExactly("https://images.example.org/a-extract.jpg", "https://images.example.org/a-search.jpg",
                    "https://images.example.org/b-extract.jpg", "https://images.example.org/b-search.jpg");
        }
    }

    @Test void optInOnlyChangesIncludeImagesAndKeepsMapSearchExtractCallCountsAndText() throws Exception {
        List<List<JsonNode>> runs = new ArrayList<>();
        for (boolean enabled : List.of(false, true)) {
            List<JsonNode> sent = new ArrayList<>(); List<Page> pages = new ArrayList<>(); Access access = new Access();
            var adapter = adapter(access, (request, cap) -> {
                JsonNode input = JsonSupport.JSON.readTree(body(request)); sent.add(input);
                if (request.uri().getPath().equals("/search")) return json(fixture("search-page-images.json"));
                String url = input.path("urls").get(0).stringValue();
                return json(JsonSupport.JSON.writeValueAsString(Map.of("results", List.of(Map.of("url", url, "title", "합성카페 성수점",
                        "raw_content", "## 기본정보\n합성카페 성수점 주차 불가", "images", List.of("https://images.example.org/photo.jpg"))), "failed_results", List.of())));
            });
            var map = enabled ? adapter.mapWithImages("123", () -> {}, pages::add) : adapter.map("123", () -> {});
            var search = enabled ? adapter.searchWithImages(TARGET, Set.of(Field.PARKING), () -> {}, pages::add)
                    : adapter.search(TARGET, Set.of(Field.PARKING), () -> {});
            var selected = search.sources().subList(0, 1);
            var acquired = enabled ? adapter.acquireWithImages(TARGET, selected, () -> {}, pages::add) : adapter.acquire(TARGET, selected, () -> {});
            assertThat(KakaoMapEvidence.capture("123", map).usable()).isTrue();
            assertThat(acquired.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
            assertThat(access.sources).allSatisfy(source -> assertThat(source.text()).contains("주차 불가").doesNotContain("images.example.org"));
            assertThat(sent).hasSize(3);
            assertThat(pages.isEmpty()).isEqualTo(!enabled);
            runs.add(sent);
        }
        for (int i = 0; i < 3; i++) {
            var expected = runs.getFirst().get(i).deepCopy();
            ((tools.jackson.databind.node.ObjectNode) expected).put("include_images", true);
            assertThat(runs.getLast().get(i)).isEqualTo(expected);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"inline", "parenthesisReference", "multilineReference", "escapedReference"})
    void imageMarkupAndSignatureNeverReachTextEvidenceOrDiagnosticProjection(String syntax) {
        String sentinel = "https://images.example.org/IMG.jpg?sig=transient-sentinel";
        String markup = switch (syntax) {
            case "escapedReference" -> "![실내][foo\\]]\n\n[foo\\]]: " + sentinel;
            case "parenthesisReference" -> "![실내][photo]\n\n[photo]: " + sentinel + " (창가)";
            case "multilineReference" -> "![실내][photo]\n\n[photo]:\n " + sentinel + "\n \"창가\"";
            default -> "![실내](" + sentinel + ")";
        };
        Access access = new Access(); List<Page> pages = new ArrayList<>(); List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        var adapter = adapter(access, (request, cap) -> json(JsonSupport.JSON.writeValueAsString(Map.of("results", List.of(Map.of(
                "url", A.toString(), "title", "합성카페 성수점 " + sentinel,
                "raw_content", "합성카페 성수점 주차 불가 " + markup, "images", List.of())), "failed_results", List.of()))));
        try (var ignored = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; })) {
            var acquired = adapter.acquireWithImages(TARGET, List.of(source("a")), () -> {}, pages::add);
            assertThat(JsonSupport.JSON.writeValueAsString(acquired)).doesNotContain("transient-sentinel", "images.example.org");
        }
        assertThat(JsonSupport.JSON.writeValueAsString(access.sources)).doesNotContain("transient-sentinel", "images.example.org");
        assertThat(JsonSupport.JSON.writeValueAsString(access.observations)).doesNotContain("transient-sentinel", "images.example.org");
        assertThat(JsonSupport.JSON.writeValueAsString(events)).doesNotContain("transient-sentinel", "images.example.org");
        try (Selection selected = select(List.of(A), pages)) { assertThat(urls(selected)).containsExactly(sentinel); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"title", "raw_content"})
    void imageStrippingCannotBypassOriginalExtractInputCap(String field) {
        String image = "https://images.example.org/IMG.jpg?sig=" + "a".repeat(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.INPUT_BYTE_CAP);
        for (boolean enabled : List.of(false, true)) {
            Access access = new Access(); List<Page> pages = new ArrayList<>();
            var row = new java.util.HashMap<String, Object>(Map.of("url", "https://place.map.kakao.com/123",
                    "title", "합성카페 성수점", "raw_content", "합성카페 성수점 주차 불가", "images", List.of(image)));
            row.put(field, field.equals("title") ? "합성카페 성수점 " + image : "주차 불가 ![실내](" + image + ")");
            var adapter = adapter(access, (request, cap) -> json(JsonSupport.JSON.writeValueAsString(Map.of("results", List.of(row), "failed_results", List.of()))));
            var result = enabled ? adapter.mapWithImages("123", () -> {}, pages::add) : adapter.map("123", () -> {});
            assertThat(result.results()).isEmpty();
            assertThat(result.failedResults()).hasSize(1);
            assertThat(pages).isEmpty();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"markdown", "responsive"})
    void titleOnlyImagesAreRedactedWithoutChangingBodyCandidateOrder(String syntax) {
        String titleImage = "https://images.example.org/title.jpg?sig=title-only-sentinel";
        String bodyImage = "https://images.example.org/body.jpg?sig=body-sentinel";
        String markup = syntax.equals("markdown") ? "![hero](" + titleImage + ")"
                : "<picture><source srcset='" + titleImage + " 1x'></picture>";
        for (boolean search : List.of(true, false)) {
            Access access = new Access(); List<Page> pages = new ArrayList<>();
            var row = Map.of("url", A.toString(), "title", "합성카페 성수점 " + markup,
                    "raw_content", "합성카페 성수점 주차 불가 ![실내](" + bodyImage + ")", "images", List.of());
            var adapter = adapter(access, (request, cap) -> json(JsonSupport.JSON.writeValueAsString(
                    Map.of("results", List.of(row), "failed_results", List.of()))));
            Object result = search ? adapter.searchWithImages(TARGET, Set.of(Field.PARKING), () -> {}, pages::add)
                    : adapter.acquireWithImages(TARGET, List.of(source("a")), () -> {}, pages::add);
            assertThat(JsonSupport.JSON.writeValueAsString(result)).doesNotContain("title-only-sentinel", "body-sentinel", "images.example.org");
            assertThat(JsonSupport.JSON.writeValueAsString(access.sources)).doesNotContain("title-only-sentinel", "body-sentinel", "images.example.org");
            try (Selection selected = select(List.of(A), pages)) { assertThat(urls(selected)).containsExactly(bodyImage); }
        }
    }

    @Test void foreignOrDuplicateExtractRowsCannotSupplyMediaToSelectedPage() {
        for (String returned : List.of("https://example.org/foreign", A.toString())) {
            Access access = new Access(); List<Page> pages = new ArrayList<>();
            var row = Map.of("url", returned, "title", "합성카페 성수점", "raw_content", "합성카페 성수점 주차 불가", "images", List.of("https://images.example.org/leak.jpg"));
            var rows = returned.equals(A.toString()) ? List.of(row, row) : List.of(row);
            var adapter = adapter(access, (request, cap) -> json(JsonSupport.JSON.writeValueAsString(Map.of("results", rows, "failed_results", List.of()))));
            adapter.acquireWithImages(TARGET, List.of(source("a")), () -> {}, pages::add);
            assertThat(pages).isEmpty();
        }
    }

    @Test void existingBasicToAdvancedFallbackUsesSameBoundedCallsAndOnlyValidImagePage() {
        Access access = new Access(); List<JsonNode> requests = new ArrayList<>(); List<Page> pages = new ArrayList<>();
        var adapter = adapter(access, (request, cap) -> {
            requests.add(JsonSupport.JSON.readTree(body(request)));
            return json(requests.size() == 1 ? "{\"results\":[],\"failed_results\":[{\"url\":\"https://example.org/a\",\"error\":\"timeout\"}]}"
                    : "{\"results\":[{\"url\":\"https://example.org/a\",\"title\":\"합성카페 성수점\",\"raw_content\":\"합성카페 성수점 주차 불가\",\"images\":[\"https://images.example.org/advanced.jpg\"]}],\"failed_results\":[]}");
        });
        var result = adapter.acquireWithImages(TARGET, List.of(source("a")), () -> {}, pages::add);
        assertThat(result.advancedCalls()).isOne();
        assertThat(requests).hasSize(2).allSatisfy(request -> assertThat(request.path("include_images").booleanValue()).isTrue());
        assertThat(requests.getLast().path("extract_depth").stringValue()).isEqualTo("advanced");
        try (Selection selected = select(List.of(A), pages)) { assertThat(urls(selected)).containsExactly("https://images.example.org/advanced.jpg"); }
    }

    @Test void malformedImageFieldsCannotFailValidTextOrAddCalls() {
        for (Object images : List.of("wrong-shape", List.of(42, Map.of("unexpected", true), "bad%zz"))) {
            Access access = new Access(); AtomicInteger calls = new AtomicInteger(); List<Page> pages = new ArrayList<>();
            var adapter = adapter(access, (request, cap) -> { calls.incrementAndGet(); return json(JsonSupport.JSON.writeValueAsString(Map.of(
                    "results", List.of(Map.of("url", A.toString(), "title", "합성카페 성수점", "raw_content", "합성카페 성수점 주차 불가", "images", images)), "failed_results", List.of()))); });
            var result = adapter.acquireWithImages(TARGET, List.of(source("a")), () -> {}, pages::add);
            assertThat(result.sources().getFirst().outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
            assertThat(calls).hasValue(1);
            try (Selection selected = select(List.of(A), pages)) { assertThat(selected.candidates()).isEmpty(); }
        }
    }

    private static List<String> urls(Selection result) { return result.candidates().stream().map(image -> image.url().toString()).toList(); }
    private static String fixture(String name) throws IOException {
        try (InputStream input = TavilyPlaceImagesContractTest.class.getResourceAsStream("/placeenrichment/place-images/" + name)) {
            return new String(Objects.requireNonNull(input).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    private static TavilyMapFirstSourceAdapter adapter(Access access, TavilyHttpTransport transport) {
        return new TavilyMapFirstSourceAdapter(new TavilyEndpoint(URI.create("http://127.0.0.1:3456"), null), transport, access);
    }
    private static SearchSource source(String id) { return new SearchSource(new SourceDocument(id, URI.create("https://example.org/" + id), "합성카페 성수점", "합성카페 성수점 주차 불가", null, 0), PageKind.DETAIL, SourceTier.OTHER, SourceCoverage.FULL, new ExplicitIdentity(null, "성수점", null), Map.of()); }
    private static TavilyBoundedResponse json(String body) { return new TavilyBoundedResponse(200, HttpHeaders.of(Map.of(), (a,b) -> true), body.getBytes(StandardCharsets.UTF_8)); }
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
        final List<MapFirstCallObservation> observations = new ArrayList<>(); final List<SourceDocument> sources = new ArrayList<>();
        public void check() { }
        public Duration remaining(Duration maximum) { return maximum; }
        public void failure(MapFirstProviderFailure value) { }
        public void source(SourceDocument source, String method) { sources.add(source); }
        public Call reserve(MapFirstCallObservation.Stage stage) { return new Call() { public void complete(MapFirstCallObservation value) { observations.add(value); } public void close() { } }; }
    }
}
