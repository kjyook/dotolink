package com.pinpop.placeenrichment.application.service.mapfirst;

import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static org.assertj.core.api.Assertions.*;

class NaverDirectEnrichmentServiceTest {
    static final Instant NOW = Instant.parse("2026-10-17T00:00:00Z");
    static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, "CAFE", NOW), "성수점");
    static final Map<Field, String> VALUES = Map.of(Field.MENU, "합성 라떼", Field.PRICE, "합성 라떼 6,000원", Field.PARKING, "주차 불가", Field.BUSINESS_HOURS, "매일 09:00~20:00");
    static EnrichmentSourceProfile profile(Source source, Set<Capability> denied, Set<String> derived) {
        return new EnrichmentSourceProfile(source, "fixture", "account", "app", "synthetic", "a".repeat(64), NOW.minusSeconds(1), NOW.plusSeconds(100), NOW.plusSeconds(200), "owner-purge",
            Arrays.stream(Capability.values()).filter(c -> !denied.contains(c)).sorted(Comparator.comparing(Enum::name)).toList(),
            List.of("address", "businessHours", "category", "keywords", "menus", "name", "parking", "photoCandidates", "prices"),
            source == Source.NAVER_PUBLIC_HTML ? List.of("address", "name") : List.of("address", "missingFields", "name", "selectedUrls"), derived.stream().sorted().toList());
    }
    static NaverPlaceObservation observation(Set<Field> missing, boolean keyword) {
        var fields = new EnumMap<Field, Evidence>(Field.class);
        VALUES.forEach((f,v) -> fields.put(f, missing.contains(f) ? Evidence.unknown() : new Evidence(FieldStatus.PRESENT, List.of(v))));
        return new NaverPlaceObservation(Layout.LIST_ONLY, ParseStatus.VALID, Failure.NONE, List.of(), fields, MenuApplicability.FOOD,
            keyword ? List.of("조용한 분위기") : List.of(), List.of(new Photo(List.of(new Variant(URI.create("https://images.example.org/photo.jpg"), true, 1200, 800)), "실내", 0)), NOW, "b".repeat(64));
    }
    static final class Access implements NeutralEnrichmentCallAccess {
        final Map<NeutralEnrichmentCall.Operation, Integer> counts = new EnumMap<>(NeutralEnrichmentCall.Operation.class);
        final Map<Source, EnrichmentSourceProfile> profiles = new EnumMap<>(Source.class);
        final List<NeutralEnrichmentDispatch> requests = new ArrayList<>();
        boolean reliablePhotos; Reason stopReason; boolean hardStop;
        public boolean reliablePhotos(){return reliablePhotos;}
        boolean query = true, model = true, modelBudgetDenied, searchBudgetDenied, basicBudgetDenied;
        Access() { for (Source s : Source.values()) profiles.put(s, NaverDirectEnrichmentServiceTest.profile(s, Set.of(), Set.of("description", "keywords"))); }
        public Instant now() { return NOW; } public void check() { if(stopReason!=null)throw new NeutralEnrichmentCallAccess.Stopped(stopReason,hardStop); }
        public Duration remaining(Duration maximum) { return maximum; }
        public Optional<EnrichmentSourceProfile> profile(Source source) { return Optional.ofNullable(profiles.get(source)); }
        public boolean inputPermitsQuery(Set<String> fields) { assertThat(fields).containsExactlyInAnyOrder("name", "roadAddress"); return query; }
        public boolean inputPermitsModel(Set<String> fields) { return model; }
        public boolean available(NeutralEnrichmentCall.Operation op) { return !(basicBudgetDenied && op == TAVILY_EXTRACT_BASIC) && !(searchBudgetDenied && op == TAVILY_SEARCH) && !(modelBudgetDenied && op == MODEL_WEB) && counts.getOrDefault(op, 0) < op.maxDispatch() && counts.values().stream().mapToInt(i->i).sum() < 16; }
        public Reason unavailableReason(NeutralEnrichmentCall.Operation op) { return (modelBudgetDenied && op == MODEL_WEB || searchBudgetDenied && op == TAVILY_SEARCH) ? Reason.BUDGET_EXHAUSTED : Reason.INTERNAL_FAILURE; }
        public Reservation reserve(NeutralEnrichmentDispatch request) {
            assertThat(available(request.operation())).isTrue(); counts.merge(request.operation(), 1, Integer::sum); requests.add(request);
            return new Reservation() { public void beforeDispatch() { } public void complete(Observation observation) { } public void close() { } };
        }
    }
    static final class Web implements NeutralWebSourcePort {
        final Access access; int searches, extracts; Set<Field> mask; boolean closed, fail, empty;
        SearchSource source; List<MapFirstEvidence.SourceAcquisition> returned;
        Web(Access access) {
            this.access = access;
            String text = TARGET.target().name() + "\n" + TARGET.target().roadAddress() + "\n" + String.join("\n", VALUES.values());
            source = new SearchSource(new SourceDocument("web-0", URI.create("https://blog.example.org/fixture"), TARGET.target().name(), text, null, 0),
                PageKind.DETAIL, SourceTier.EDITORIAL, SourceCoverage.PARTIAL, new ExplicitIdentity(TARGET.target().name(), "성수점", TARGET.target().roadAddress()), Map.of());
        }
        Map<String, Stamp> stamps() { return Map.of("web-0", new Stamp(RetrievalMethod.TAVILY_SEARCH, "https://blog.example.org", "c".repeat(64), NOW, null)); }
        public Bundle search(TargetProfile target, Set<Field> missing, NeutralEnrichmentDispatch auth) {
            searches++; mask = missing; try (var reservation = access.reserve(auth)) { reservation.beforeDispatch(); }
            return new Bundle(new SearchAcquisition(fail ? SearchAcquisitionOutcome.SEARCH_FAILED : SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
                fail || empty ? List.of() : List.of(source), fail ? SearchFailureReason.TIMEOUT : null, fail || empty ? 0 : 1), List.of(), List.of(), fail ? Map.of() : stamps());
        }
        public Bundle acquire(TargetProfile target, List<SearchSource> selected, NeutralEnrichmentDispatch auth) {
            extracts++; try (var reservation = access.reserve(auth)) { reservation.beforeDispatch(); }
            return new Bundle(null, returned == null ? selected.stream().map(MapFirstEvidenceSet::snippet).toList() : returned, List.of(), stamps());
        }
        public void close() { closed = true; }
    }
    static final class Model implements NeutralEnrichmentModelPort {
        int generations, selections, descriptions; boolean split, fail; String parkingOverride;
        final List<Generation> inputs = new ArrayList<>();
        Function<Description, List<Sentence>> description = input -> List.of();
        public Prepared<ModelOutput> prepare(Generation input) {
            inputs.add(input); return prepared(() -> {
                generations++;
                if (split && input.group().equals("PRIMARY")) throw new OutputLimit();
                if (fail) throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT, false, false);
                var facts = new ArrayList<CandidateFact>();
                for (Field field : input.requestedFields().stream().sorted().toList()) if (VALUES.containsKey(field)) {
                    String value = field == Field.PARKING && parkingOverride != null ? parkingOverride : VALUES.get(field); facts.add(new CandidateFact("fact-" + field.name(), field, value,
                        List.of(new EvidenceLocator("web-0", value))));
                }
                return new ModelOutput(new Candidate(facts.isEmpty() ? CandidateOutcome.NO_FACTS : CandidateOutcome.SUCCESS, facts), List.of(), List.of(), List.of());
            });
        }
        public Prepared<MapFirstSelectionRecovery.Reply> prepare(Selection input) { selections++; throw new AssertionError("exact target needs no selection model"); }
        public Prepared<List<Sentence>> prepare(Description input) { return prepared(() -> { descriptions++; return description.apply(input); }); }
        private static <T> Prepared<T> prepared(java.util.function.Supplier<T> value) {
            return new Prepared<>() { public int requestBytes() { return 100; } public T invoke(NeutralEnrichmentCallAccess.Reservation reservation) { return value.get(); } };
        }
    }
    static NaverDirectEnrichmentService service(Access access, NaverPlaceObservation observation, Web web, Model model) {
        return new NaverDirectEnrichmentService((target, fields, remaining, reservation) -> observation, web, model, access);
    }
    @Test void sufficientListOnlyReturnsReadyWithoutSearchAndReleasesOriginalCandidates() {
        var access = new Access(); var web = new Web(access); var model = new Model(); var observed = observation(Set.of(), true);
        try (var result = service(access, observed, web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.READY); assertThat(web.searches).isZero();
            assertThat(result.images().candidates()).hasSize(1); assertThat(result.information().description()).isNull();
            assertThat(model.generations).isZero(); assertThat(model.descriptions).isOne();
        }
        assertThat(observed.photos()).isEmpty(); assertThat(web.closed).isTrue();
    }
    @Test void supplementsOnlyMissingParkingAndKeepsAllDirectPracticalValues() {
        var access = new Access(); var web = new Web(access); var model = new Model();
        try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
            assertThat(web.mask).containsExactly(Field.PARKING); assertThat(web.searches).isOne(); assertThat(web.extracts).isOne();
            assertThat(model.generations).isOne(); assertThat(result.information().status()).isEqualTo(Status.READY);
            assertThat(result.information().facts()).hasSize(4); assertThat(result.information().citations()).hasSize(2);
            assertThat(model.inputs.getFirst().missing()).containsExactly(Field.PARKING);
        }
    }
    @Test void contradictoryWebCompletionKeepsPartialAndBothSourceCitations() {
        var retained = Map.of(Field.PRICE, "합성 라떼 7,000원", Field.PARKING, "주차 가능", Field.BUSINESS_HOURS, "월 09:00~22:00");
        retained.forEach((field, value) -> {
            var access = new Access(); var web = new Web(access); var model = new Model(); var initial = observation(Set.of(), true);
            var fields = new EnumMap<Field, Evidence>(initial.fields()); fields.put(field, new Evidence(FieldStatus.PARTIAL, List.of(value)));
            var observed = new NaverPlaceObservation(Layout.LIST_ONLY, ParseStatus.PARTIAL, Failure.NONE, List.of(field), fields,
                MenuApplicability.FOOD, initial.keywords(), List.of(), NOW, "b".repeat(64));
            try (var result = service(access, observed, web, model).enrich(TARGET)) {
                assertThat(result.information().status()).as(field.name()).isEqualTo(Status.PARTIAL);
                assertThat(result.information().fields().get(field).status()).isEqualTo(FieldStatus.PARTIAL);
                assertThat(result.information().facts()).anySatisfy(f -> assertThat(f.value()).isEqualTo(value));
                assertThat(result.information().conflicts()).singleElement().satisfies(conflict -> {
                    assertThat(conflict.selectedValue()).isNull(); assertThat(conflict.selectionReason()).isEqualTo("UNRESOLVED");
                    assertThat(conflict.alternatives()).hasSize(2);
                });
                assertThat(result.information().citations()).hasSize(2); assertThat(web.searches).isOne(); assertThat(model.generations).isOne();
            }
        });
    }
    @Test void searchTimeoutNeverExtractsAndPreservesDirectEvidence() {
        var access = new Access(); var web = new Web(access); web.fail = true; var model = new Model();
        try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.PARTIAL); assertThat(result.information().facts()).hasSize(3);
            assertThat(web.extracts).isZero(); assertThat(model.generations).isZero();
        }
    }
    @Test void missingCombinePermissionStopsSearchButNoNaverMaterialAllowsIndependentFallback() {
        for (boolean noNaver : List.of(false, true)) {
            var access = new Access(); access.profiles.put(Source.NAVER_PUBLIC_HTML, profile(Source.NAVER_PUBLIC_HTML, Set.of(Capability.COMBINE_SOURCES), Set.of("description", "keywords")));
            var web = new Web(access); var model = new Model();
            var observed = noNaver ? NaverPlaceObservation.empty(Failure.UNAVAILABLE, NOW) : observation(Set.of(Field.PARKING), true);
            try (var result = service(access, observed, web, model).enrich(TARGET)) {
                assertThat(web.searches).isEqualTo(noNaver ? 1 : 0);
                assertThat(result.information().status()).isEqualTo(noNaver ? Status.READY : Status.PARTIAL);
            }
        }
    }
    @Test void naverCategoryOnlyContributionRequiresCombinationRightsOnBothSources() {
        var target = new TargetProfile(new Target(TARGET.target().name(), TARGET.target().roadAddress(), null, "OTHER", NOW), TARGET.branchName());
        for (String denied : List.of("NONE", "NAVER_PUBLIC_HTML", "TAVILY_WEB")) {
            var access = new Access();
            if (!denied.equals("NONE")) {
                var source = Source.valueOf(denied);
                access.profiles.put(source, profile(source, Set.of(Capability.COMBINE_SOURCES), Set.of("description", "keywords")));
            }
            var fields = new EnumMap<Field, Evidence>(Field.class); NaverPlaceObservation.FIELDS.forEach(f -> fields.put(f, Evidence.unknown()));
            var observed = new NaverPlaceObservation(Layout.LIST_ONLY, ParseStatus.VALID, Failure.NONE, List.of(), fields,
                MenuApplicability.NON_FOOD, List.of(), List.of(), NOW, "b".repeat(64));
            var web = new Web(access); var model = new Model();
            try (var result = service(access, observed, web, model).enrich(target)) {
                assertThat(web.searches).as(denied).isEqualTo(denied.equals("NONE") ? 1 : 0);
                if (denied.equals("NONE")) {
                    assertThat(result.information().status()).isEqualTo(Status.READY);
                    assertThat(result.information().fields().get(Field.MENU).applicability()).isEqualTo(Applicability.NOT_APPLICABLE);
                    assertThat(access.requests.stream().filter(r -> r.operation() == TAVILY_SEARCH)).singleElement()
                        .satisfies(r -> assertThat(r.materialFields().get(Source.NAVER_PUBLIC_HTML)).containsExactly("category"));
                } else {
                    assertThat(access.counts).containsOnlyKeys(NAVER_DIRECT_HTTP);
                    assertThat(model.generations).isZero();
                    assertThat(result.information().warnings()).contains(new Warning(WarningCode.SUPPLEMENT_SKIPPED, null));
                }
            }
        }
    }
    @Test void storedNonFoodCategoryDoesNotInventANaverCombinationDependency() {
        var access = new Access(); access.profiles.put(Source.NAVER_PUBLIC_HTML, profile(Source.NAVER_PUBLIC_HTML, Set.of(Capability.COMBINE_SOURCES), Set.of()));
        var target = new TargetProfile(new Target(TARGET.target().name(), TARGET.target().roadAddress(), null, "EXHIBITION", NOW), TARGET.branchName());
        var fields = new EnumMap<Field, Evidence>(Field.class); NaverPlaceObservation.FIELDS.forEach(f -> fields.put(f, Evidence.unknown()));
        var observed = new NaverPlaceObservation(Layout.LIST_ONLY, ParseStatus.VALID, Failure.NONE, List.of(), fields,
            MenuApplicability.NON_FOOD, List.of(), List.of(), NOW, "b".repeat(64));
        var web = new Web(access); var model = new Model();
        try (var result = service(access, observed, web, model).enrich(target)) {
            assertThat(result.information().status()).isEqualTo(Status.READY); assertThat(web.searches).isOne();
            assertThat(access.requests.stream().filter(r -> r.operation() == TAVILY_SEARCH)).singleElement()
                .satisfies(r -> assertThat(r.materialFields()).containsOnlyKeys(Source.TAVILY_WEB));
        }
    }
    @Test void redeliveryWithLostInputsDoesNotReacquireConsumedStages() {
        var access = new Access(); access.counts.put(NAVER_DIRECT_HTTP, 1); access.counts.put(TAVILY_SEARCH, 1);
        var web = new Web(access); var model = new Model();
        try (var result = service(access, NaverPlaceObservation.empty(Failure.UNAVAILABLE, NOW), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.FAILED); assertThat(web.searches).isZero(); assertThat(web.extracts).isZero();
            assertThat(model.generations).isZero(); assertThat(model.descriptions).isZero();
        }
    }
    @Test void optionalOutputPermissionIsCheckedBeforePrepareAndPracticalReadyDoesNotDependOnIt() {
        var access = new Access(); access.profiles.put(Source.NAVER_PUBLIC_HTML, profile(Source.NAVER_PUBLIC_HTML, Set.of(Capability.PERSIST_DERIVED_PROJECTION), Set.of()));
        var web = new Web(access); var model = new Model();
        try (var result = service(access, observation(Set.of(), false), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.READY); assertThat(result.information().keywords()).isEmpty();
            assertThat(model.inputs).isEmpty(); assertThat(model.descriptions).isZero(); assertThat(web.searches).isZero();
        }
    }
    @Test void invalidOptionalSentencesAreNullWithoutRepairCallOrPracticalFailure() {
        for (String mode : List.of("empty", "blank", "unknown-ref", "too-long", "three", "valid-one", "valid-two")) {
            var access = new Access(); var web = new Web(access); var model = new Model();
            model.description = input -> {
                UUID ref = input.materials().keySet().iterator().next();
                var sentence = new NeutralEnrichmentModelPort.Sentence("주차는 불가합니다.", List.of(ref));
                return switch (mode) {
                    case "empty" -> List.of(); case "blank" -> List.of(new NeutralEnrichmentModelPort.Sentence("  ", List.of(ref)));
                    case "unknown-ref" -> List.of(new NeutralEnrichmentModelPort.Sentence("문장.", List.of(UUID.randomUUID())));
                    case "too-long" -> List.of(new NeutralEnrichmentModelPort.Sentence("가".repeat(201), List.of(ref)));
                    case "three" -> List.of(sentence, sentence, sentence); case "valid-two" -> List.of(sentence, sentence); default -> List.of(sentence);
                };
            };
            try (var result = service(access, observation(Set.of(), true), web, model).enrich(TARGET)) {
                assertThat(result.information().status()).isEqualTo(Status.READY); assertThat(model.descriptions).isOne();
                if (mode.startsWith("valid")) assertThat(result.information().description()).isNotNull(); else assertThat(result.information().description()).isNull();
            }
        }
    }
    @Test void outputLimitSplitsOnlyExistingThreeGroupsAndStopsAtFourModelCalls() {
        var access = new Access(); var web = new Web(access); var model = new Model(); model.split = true;
        try (var result = service(access, NaverPlaceObservation.empty(Failure.UNAVAILABLE, NOW), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.READY); assertThat(model.generations).isEqualTo(4);
            assertThat(access.counts.get(MODEL_WEB)).isEqualTo(4); assertThat(web.searches).isOne(); assertThat(web.extracts).isOne();
            assertThat(model.inputs.stream().map(NeutralEnrichmentModelPort.Generation::group)).containsExactly("PRIMARY", "FEATURES_REVIEWS", "MENU_PRICES", "PARKING_HOURS");
        }
    }
    @Test void modelFailurePreservesDirectFactsAndDoesNotRetryOrRequestOptionalMissingData() {
        var access = new Access(); var web = new Web(access); var model = new Model(); model.fail = true;
        try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.PARTIAL); assertThat(result.information().facts()).hasSize(3); assertThat(model.generations).isOne();
        }
    }
    @Test void noFactsFailureReasonDistinguishesEmptyProviderFailureSpentInputAndActualModelBudget() {
        for (String mode : List.of("empty", "transport", "lost-input", "model-budget")) {
            var access = new Access(); var web = new Web(access); var model = new Model();
            web.empty = mode.equals("empty"); web.fail = mode.equals("transport"); access.modelBudgetDenied = mode.equals("model-budget");
            if (mode.equals("lost-input")) { access.counts.put(NAVER_DIRECT_HTTP, 1); access.counts.put(TAVILY_SEARCH, 1); }
            try (var result = service(access, NaverPlaceObservation.empty(mode.equals("empty") ? Failure.NOT_FOUND : Failure.UNAVAILABLE, NOW), web, model).enrich(TARGET)) {
                assertThat(result.information().status()).isEqualTo(Status.FAILED);
                assertThat(result.information().reason()).isEqualTo(switch (mode) {
                    case "empty" -> Reason.SOURCE_INCOMPLETE; case "transport" -> Reason.PROVIDER_UNAVAILABLE;
                    case "lost-input" -> Reason.INTERNAL_FAILURE; default -> Reason.BUDGET_EXHAUSTED;
                });
            }
        }
    }
    @Test void searchBudgetRefusalPreservesPartialFactsAndItsClosedWarningWithoutCalls() {
        var access = new Access(); access.searchBudgetDenied = true; var web = new Web(access); var model = new Model();
        try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.PARTIAL);
            assertThat(result.information().reason()).isEqualTo(Reason.SOURCE_INCOMPLETE);
            assertThat(result.information().warnings()).contains(new Warning(WarningCode.BUDGET_EXHAUSTED, null));
            assertThat(result.information().facts()).hasSize(3); assertThat(web.searches).isZero(); assertThat(web.extracts).isZero();
        }
    }
    @Test void missingOriginalInputGrantSendsNothing() {
        var access = new Access(); access.query = false; var web = new Web(access); var model = new Model();
        try (var result = service(access, observation(Set.of(), true), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.SKIPPED); assertThat(access.counts).isEmpty(); assertThat(web.searches).isZero();
        }
    }
    private static SearchSource searchSource(String text) {
        return new SearchSource(new SourceDocument("web-0", URI.create("https://blog.example.org/fixture"), TARGET.target().name(), text, null, 0),
            PageKind.DETAIL, SourceTier.EDITORIAL, SourceCoverage.PARTIAL, ExplicitIdentity.none());
    }
    private static MapFirstEvidence.SourceAcquisition extracted(SearchSource source, String body) {
        return new MapFirstEvidence.SourceAcquisition(source, SourceAcquisitionOutcome.EXTRACT_USABLE, SourceCoverage.PARTIAL, "test-port-extract", List.of(new MapFirstEvidence.Attempt(MapFirstEvidence.ExtractDepth.BASIC, MapFirstEvidence.AttemptOutcome.SUCCESS, null, Duration.ZERO)),
            new MapFirstEvidence.LayeredEvidence(source.document().sourceId(), source.document().url(), List.of(
                new MapFirstEvidence.EvidenceLayer(MapFirstEvidence.EvidenceLayerKind.EXTRACT, "", body, null, SourceCoverage.PARTIAL)), false));
    }
    private static String webBody() { return TARGET.target().name() + "\n" + TARGET.target().roadAddress() + "\n" + String.join("\n", VALUES.values()); }
    @Test void addressUnverifiedSearchOnlyCannotFillParkingWhenBasicIsUnavailableOrUnusable() {
        for (boolean unavailable : List.of(false, true)) {
            var access = new Access(); access.basicBudgetDenied = unavailable;
            var web = new Web(access); web.source = searchSource(TARGET.target().name() + "\n주차 불가"); var model = new Model();
            try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
                assertThat(web.searches).isOne(); assertThat(web.extracts).isEqualTo(unavailable ? 0 : 1);
                assertThat(model.generations).isZero(); assertThat(model.selections).isZero();
                assertThat(result.information().status()).isEqualTo(Status.PARTIAL);
                assertThat(result.information().facts()).hasSize(3).noneMatch(f -> f.field() == Field.PARKING);
                assertThat(result.images().candidates()).hasSize(1).allSatisfy(c -> assertThat(c.source()).isEqualTo(NaverDirectImageCandidates.Source.NAVER));
            }
        }
    }
    @Test void onlyReturnedBodyVerificationMakesTheAddressMissingCandidateUsable() {
        var access = new Access(); var web = new Web(access); web.source = searchSource(TARGET.target().name() + "\n주차 후기");
        web.returned = List.of(extracted(web.source, webBody())); var model = new Model();
        try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
            assertThat(result.information().status()).isEqualTo(Status.READY); assertThat(web.extracts).isOne(); assertThat(model.generations).isOne();
            assertThat(model.inputs.getFirst().missing()).containsExactly(Field.PARKING);
            for (Field field : Set.of(Field.MENU, Field.PRICE, Field.BUSINESS_HOURS))
                assertThat(result.information().facts()).anySatisfy(f -> { assertThat(f.field()).isEqualTo(field); assertThat(f.value()).isEqualTo(VALUES.get(field)); });
        }
    }
    @Test void invalidBodyClaimingExtractUsableDoesNotResurrectAnOlderValidSearch() {
        for (String body : List.of(webBody().replace("성수점", "강남점"), webBody().replace("서울 성동구", "부산 중구"),
                webBody().replace("예시로 7", "예시로 70"), TARGET.target().name() + "\n주차 불가", webBody() + "\naccess denied")) {
            var access = new Access(); var web = new Web(access); web.returned = List.of(extracted(web.source, body)); var model = new Model();
            try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
                assertThat(model.generations).isZero(); assertThat(result.information().status()).isEqualTo(Status.PARTIAL);
                assertThat(result.information().facts()).noneMatch(f -> f.field() == Field.PARKING);
                assertThat(web.extracts).isOne();
            }
        }
    }
    @Test void ownedSectionIsTheActualModelAndQuoteValidationBoundary() {
        for (boolean unsupportedQuote : List.of(false, true)) {
            var access = new Access(); var web = new Web(access);
            web.returned = List.of(extracted(web.source, "# " + TARGET.target().name() + "\n" + webBody() + "\n# 다른카페 강남점\n서울 강남구 검토로 9\n주차 가능"));
            var model = new Model(); if (unsupportedQuote) model.parkingOverride = "주차 가능";
            try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
                assertThat(model.generations).isOne();
                assertThat(model.inputs.getFirst().documents()).allSatisfy(d -> assertThat(d.text()).doesNotContain("다른카페", "주차 가능", "검토로"));
                assertThat(result.information().status()).isEqualTo(unsupportedQuote ? Status.PARTIAL : Status.READY);
                assertThat(result.information().facts()).noneMatch(f -> f.value().equals("주차 가능"));
            }
        }
    }
    @Test void unselectedAcquisitionCannotEnterTheEvidenceSet() {
        var access = new Access(); var web = new Web(access);
        var unselected = new SearchSource(new SourceDocument("web-1", URI.create("https://other.example.org/unselected"), TARGET.target().name(), webBody(), null, 1),
            PageKind.DETAIL, SourceTier.EDITORIAL, SourceCoverage.PARTIAL, ExplicitIdentity.none());
        web.returned = List.of(extracted(unselected, webBody())); var model = new Model();
        try (var result = service(access, observation(Set.of(Field.PARKING), true), web, model).enrich(TARGET)) {
            assertThat(model.generations).isZero(); assertThat(result.information().status()).isEqualTo(Status.PARTIAL);
        }
    }
    @Test void fieldFilteredOrIdentityRejectedSearchCannotSpendAnIneffectiveSelectionModelCall() {
        for(String body:List.of(TARGET.target().name()+"\n"+TARGET.target().roadAddress()+"\n실내 후기",webBody().replace("예시로 7","예시로 70"))) {
            var access=new Access();var web=new Web(access);web.source=searchSource(body);var model=new Model();
            try(var result=service(access,observation(Set.of(Field.PARKING),true),web,model).enrich(TARGET)) {
                assertThat(web.searches).isOne();assertThat(web.extracts).isZero();assertThat(model.selections).isZero();
                assertThat(access.counts).doesNotContainKey(MODEL_SELECTION);assertThat(model.generations).isZero();
                assertThat(result.information().status()).isEqualTo(Status.PARTIAL);assertThat(result.information().facts()).noneMatch(f->f.field()==Field.PARKING);
            }
        }
    }

}
