package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

class NeutralPracticalCompletionTest {
    static final Instant NOW = Instant.parse("2026-10-17T00:00:00Z");
    static EnrichmentSourceProfile profile(Source source, Collection<Capability> capabilities, List<String> fields, List<String> derived) {
        return new EnrichmentSourceProfile(source, "fixture", "test-account", "test-app", "synthetic-test", "a".repeat(64),
            NOW.minusSeconds(100), NOW.plusSeconds(100), NOW.plusSeconds(200), "owner-purge",
            capabilities.stream().sorted(Comparator.comparing(Enum::name)).toList(), fields.stream().sorted().toList(),
            source == Source.NAVER_PUBLIC_HTML ? List.of("address", "name") : List.of("address", "missingFields", "name", "selectedUrls"), derived.stream().sorted().toList());
    }
    static EnrichmentSourceProfile full(Source source) {
        return profile(source, List.of(Capability.values()), List.of("name", "address", "category", "menus", "prices", "parking", "businessHours", "keywords", "photoCandidates"), List.of("keywords", "description"));
    }
    static TargetProfile target(String category) { return new TargetProfile(new Target("합성식당", "서울 종로구 예시로 1", null, category, NOW), null); }
    static NaverPlaceObservation observed(Map<Field, Evidence> overrides, List<Field> unverified, MenuApplicability category) {
        var fields = new EnumMap<Field, Evidence>(Field.class);
        fields.put(Field.MENU, new Evidence(FieldStatus.PRESENT, List.of("합성 국수")));
        fields.put(Field.PRICE, new Evidence(FieldStatus.PRESENT, List.of("합성 국수 10,000원")));
        fields.put(Field.PARKING, new Evidence(FieldStatus.PRESENT, List.of("주차 불가")));
        fields.put(Field.BUSINESS_HOURS, new Evidence(FieldStatus.PRESENT, List.of("매일 09:00–20:00")));
        fields.putAll(overrides);
        return new NaverPlaceObservation(Layout.LIST_ONLY, unverified.isEmpty() ? ParseStatus.VALID : ParseStatus.PARTIAL,
            Failure.NONE, unverified.stream().sorted(Comparator.comparing(Enum::name)).toList(), fields, category, List.of("조용한 분위기"), List.of(), NOW.minusSeconds(10), "b".repeat(64));
    }
    @Test void completeListIsReadyWithoutPhotoKeywordDescriptionOrFullCoverage() {
        var profile = profile(Source.NAVER_PUBLIC_HTML, List.of(Capability.PERSIST_FACT_PROJECTION, Capability.PARSE_STRUCTURED_FACTS, Capability.DISPLAY_PROJECTION),
            List.of("menus", "prices", "parking", "businessHours"), List.of());
        var state = new NeutralPracticalCompletion(target("CAFE"), observed(Map.of(), List.of(), MenuApplicability.FOOD), profile, NOW);
        assertThat(state.missing()).isEmpty();
        var result = state.finish(NOW, null);
        assertThat(result.status()).isEqualTo(Status.READY); assertThat(result.keywords()).isEmpty(); assertThat(result.description()).isNull();
        assertThat(result.citations().getFirst().observedAt()).isEqualTo(NOW.minusSeconds(10));
        assertThat(result.warnings()).noneMatch(w -> w.code() == WarningCode.NAVER_PARTIAL);
    }
    @Test void categoriesProduceOnlyActuallyApplicableMissingFields() {
        var missingMenus = Map.of(Field.MENU, Evidence.unknown(), Field.PRICE, Evidence.unknown());
        for (String category : List.of("FOOD", "CAFE")) {
            var state = new NeutralPracticalCompletion(target(category), observed(missingMenus, List.of(), MenuApplicability.UNKNOWN), full(Source.NAVER_PUBLIC_HTML), NOW);
            assertThat(state.missing()).containsExactlyInAnyOrder(Field.MENU, Field.PRICE);
        }
        var exhibition = new NeutralPracticalCompletion(target("EXHIBITION"), observed(missingMenus, List.of(), MenuApplicability.UNKNOWN), full(Source.NAVER_PUBLIC_HTML), NOW);
        assertThat(exhibition.missing()).isEmpty(); assertThat(exhibition.finish(NOW, null).status()).isEqualTo(Status.READY);
        for (String category : Arrays.asList("OTHER", "POPUP", null)) {
            var state = new NeutralPracticalCompletion(target(category), observed(missingMenus, List.of(), MenuApplicability.UNKNOWN), full(Source.NAVER_PUBLIC_HTML), NOW);
            assertThat(state.missing()).isEmpty(); assertThat(state.finish(NOW, null).status()).isEqualTo(Status.PARTIAL);
            assertThat(state.fields().get(Field.MENU).applicability()).isEqualTo(Applicability.UNKNOWN);
        }
    }
    @Test void validNaverEvidenceSurvivesProviderAndOptionalModelFailures() {
        var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(Field.PARKING, Evidence.unknown()), List.of(), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
        state.warning(WarningCode.STAGE_FAILURE, null); state.warning(WarningCode.OPTIONAL_MODEL_FAILED, null);
        var result = state.finish(NOW, Reason.PROVIDER_UNAVAILABLE);
        assertThat(result.status()).isEqualTo(Status.PARTIAL); assertThat(result.facts()).hasSize(3);
        assertThat(result.reason()).isEqualTo(Reason.SOURCE_INCOMPLETE);
        var complete = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(), List.of(), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
        complete.warning(WarningCode.OPTIONAL_MODEL_FAILED, null);
        assertThat(complete.finish(NOW, Reason.BUDGET_EXHAUSTED).status()).isEqualTo(Status.READY);
    }
    @Test void supplementCanCompletePartialParserFieldWithoutClaimingSourceRecoveryOrErasingFacts() {
        var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(Field.PARKING, new Evidence(FieldStatus.PARTIAL, List.of("주차 가능"))), List.of(Field.PARKING), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
        assertThat(state.missing()).containsExactly(Field.PARKING);
        var citation = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW.minusSeconds(2), null);
        var fact = new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.PARKING, "주차 가능, 구매 시 1시간 무료", List.of(citation.id()));
        state.supplement(Field.PARKING, FieldStatus.PRESENT, List.of(fact), List.of(citation), List.of());
        var result = state.finish(NOW, null);
        assertThat(result.status()).isEqualTo(Status.READY);
        assertThat(result.facts().stream().filter(f -> f.field() == Field.PARKING).map(MapFirstSnapshot.Fact::value)).containsExactly("주차 가능", "주차 가능, 구매 시 1시간 무료");
        assertThat(result.warnings()).contains(new Warning(WarningCode.NAVER_PARTIAL, Field.PARKING));
    }
    @Test void partialWeekCanBeCompletedWithoutLosingKnownTimesOrNamedGroupConditions() {
        for (var pair : List.of(
            List.of("월 09:00~20:00", "매일 09:00~20:00", "READY"),
            List.of("월~금 09:00~20:00", "월~금 09:00~20:00 토 09:00~18:00 일 휴무", "READY"),
            List.of("1층 매장: 월 09:00~20:00; 휴게 15:00~16:00", "1층 매장: 매일 09:00~20:00; 휴게 15:00~16:00; 라스트오더 19:30", "READY"),
            List.of("월 09:00~22:00", "매일 09:00~20:00", "PARTIAL"),
            List.of("1층 매장: 월 09:00~20:00", "2층 매장: 매일 09:00~20:00", "PARTIAL"),
            List.of("월 09:00~20:00; 휴게 15:00~16:00", "매일 09:00~20:00", "PARTIAL"))) {
            var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(Field.BUSINESS_HOURS,
                new Evidence(FieldStatus.PARTIAL, List.of(pair.get(0)))), List.of(Field.BUSINESS_HOURS), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
            var citation = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW, null);
            state.supplement(Field.BUSINESS_HOURS, FieldStatus.PRESENT, List.of(new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.BUSINESS_HOURS,
                pair.get(1), List.of(citation.id()))), List.of(citation), List.of());
            var result = state.finish(NOW, null);
            assertThat(result.status()).as(pair.toString()).isEqualTo(Status.valueOf(pair.get(2)));
            assertThat(result.facts()).anySatisfy(f -> assertThat(f.value()).isEqualTo(pair.get(0)));
            assertThat(result.citations()).hasSize(2);
        }
    }
    @Test void eachRetainedHoursGroupNeedsItsOwnCompatibleCompletion() {
        for (boolean includeFirstFloor : List.of(false, true)) {
            var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(Field.BUSINESS_HOURS,
                new Evidence(FieldStatus.PARTIAL, List.of("1층 매장: 월 09:00~20:00"))), List.of(Field.BUSINESS_HOURS), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
            var citation = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW, null);
            var values = new ArrayList<>(List.of("2층 매장: 매일 10:00~21:00"));
            if (includeFirstFloor) values.add("1층 매장: 매일 09:00~20:00");
            state.supplement(Field.BUSINESS_HOURS, FieldStatus.PRESENT, values.stream().map(value -> new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.BUSINESS_HOURS,
                value, List.of(citation.id()))).toList(), List.of(citation), List.of());
            var result = state.finish(NOW, null);
            assertThat(result.status()).isEqualTo(includeFirstFloor ? Status.READY : Status.PARTIAL);
            assertThat(result.conflicts()).isEmpty(); assertThat(result.citations()).hasSize(2);
        }
    }
    @Test void knownParkingTermsCannotBeNegatedAndAmountGroupingDoesNotCreateConflict() {
        for (var row : List.of(
            List.of(Field.PARKING.name(), "주차 가능; 무료", "주차 가능; 무료 아님(유료)", "PARTIAL"),
            List.of(Field.PARKING.name(), "주차 가능", "주차 가능; 구매 시 1시간 무료, 이후 유료", "READY"),
            List.of(Field.PRICE.name(), "합성 국수: 10,000원", "합성 국수 10000원", "READY"))) {
            var field = Field.valueOf(row.get(0));
            var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(field,
                new Evidence(FieldStatus.PARTIAL, List.of(row.get(1)))), List.of(field), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
            var citation = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW, null);
            state.supplement(field, FieldStatus.PRESENT, List.of(new MapFirstSnapshot.Fact(UUID.randomUUID(), field,
                row.get(2), List.of(citation.id()))), List.of(citation), List.of());
            assertThat(state.finish(NOW, null).status()).as(row.toString()).isEqualTo(Status.valueOf(row.get(3)));
        }
    }
    @Test void distinctPricedMenusAreNotCompetingValues() {
        var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(Field.PRICE,
            new Evidence(FieldStatus.PARTIAL, List.of("합성 국수: 10,000원"))), List.of(Field.PRICE), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
        var citation = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW, null);
        state.supplement(Field.PRICE, FieldStatus.PRESENT, List.of(new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.PRICE,
            "합성 만두 6,000원", List.of(citation.id()))), List.of(citation), List.of());
        assertThat(state.finish(NOW, null).conflicts()).isEmpty();
    }
    @Test void repeatedPartialValueRetainsBothSourcesWhenWebCompletesIt() {
        var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(Field.PARKING,
            new Evidence(FieldStatus.PARTIAL, List.of("주차 불가"))), List.of(Field.PARKING), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
        var old = state.facts().stream().filter(f -> f.field() == Field.PARKING).findFirst().orElseThrow();
        var citation = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW, null);
        state.supplement(Field.PARKING, FieldStatus.PRESENT, List.of(new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.PARKING,
            "주차 불가", List.of(citation.id()))), List.of(citation), List.of());
        var result = state.finish(NOW, null);
        assertThat(result.status()).isEqualTo(Status.READY);
        assertThat(result.facts().stream().filter(f -> f.field() == Field.PARKING)).singleElement().satisfies(f -> {
            assertThat(f.id()).isEqualTo(old.id()); assertThat(f.citationIds()).containsExactly(old.citationIds().getFirst(), citation.id());
        });
        assertThat(result.citations()).contains(citation); assertThat(result.citations()).hasSize(2);
    }
    @Test void subsequentFieldSupplementPreservesEarlierConflictOnlyCitation() {
        var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(Field.MENU, Evidence.unknown(), Field.PRICE, Evidence.unknown()), List.of(), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
        var selected = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW.minusSeconds(2), null);
        var alternative = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://other.example.org", "d".repeat(64), NOW.minusSeconds(3), null);
        var menu = new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.MENU, "합성 국수", List.of(selected.id()));
        var conflict = new MapFirstSnapshot.Conflict(Field.MENU, List.of(
            new MapFirstSnapshot.Alternative("합성 국수", List.of(selected.id())),
            new MapFirstSnapshot.Alternative("합성 만두", List.of(alternative.id()))), "합성 국수", "LATEST");
        state.supplement(Field.MENU, FieldStatus.PRESENT, List.of(menu), List.of(selected, alternative), List.of(conflict));
        assertThat(state.finish(NOW, null).conflicts()).containsExactly(conflict);
        var price = new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.PRICE, "합성 국수 10,000원", List.of(selected.id()));
        state.supplement(Field.PRICE, FieldStatus.PRESENT, List.of(price), List.of(selected), List.of());
        var result = state.finish(NOW, null);
        assertThat(result.status()).isEqualTo(Status.READY);
        assertThat(result.conflicts()).containsExactly(conflict);
        assertThat(result.citations()).contains(selected, alternative);
    }
    @Test void conflictingSupplementSourcesAreUnresolvedWithoutAnExplicitModelConflict() {
        for (var row : List.of(
            List.of("PARKING", "주차 가능", "주차 불가"),
            List.of("PRICE", "합성 국수 10,000원", "합성 국수 12,000원"),
            List.of("BUSINESS_HOURS", "매일 09:00~20:00", "매일 09:00~22:00"))) {
            var field = Field.valueOf(row.getFirst());
            var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(field, Evidence.unknown()), List.of(), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
            var first = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://first.example.org", "c".repeat(64), NOW, null);
            var second = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://second.example.org", "d".repeat(64), NOW, null);
            state.supplement(field, FieldStatus.PRESENT, List.of(
                new MapFirstSnapshot.Fact(UUID.randomUUID(), field, row.get(1), List.of(first.id())),
                new MapFirstSnapshot.Fact(UUID.randomUUID(), field, row.get(2), List.of(second.id()))), List.of(first, second), List.of());
            var result = state.finish(NOW, null);
            assertThat(result.status()).as(row.toString()).isEqualTo(Status.PARTIAL);
            assertThat(result.fields().get(field).status()).isEqualTo(FieldStatus.PARTIAL);
            assertThat(result.conflicts()).singleElement().satisfies(conflict -> {
                assertThat(conflict.selectedValue()).isNull(); assertThat(conflict.selectionReason()).isEqualTo("UNRESOLVED");
                assertThat(conflict.alternatives().stream().map(MapFirstSnapshot.Alternative::value)).containsExactly(row.get(1), row.get(2));
                assertThat(conflict.alternatives().stream().flatMap(a -> a.citationIds().stream())).containsExactly(first.id(), second.id());
            });
        }
    }
    @Test void compatibleSupplementRefinementsAndDifferentSubjectsDoNotCreateFalseConflicts() {
        for (var row : List.of(
            List.of("PARKING", "주차 가능", "주차 가능; 구매 시 1시간 무료"),
            List.of("PRICE", "합성 국수 10,000원", "합성 국수 10000원"),
            List.of("PRICE", "합성 국수 10,000원", "합성 만두 6,000원"),
            List.of("BUSINESS_HOURS", "1층 매일 09:00~20:00", "2층 매일 10:00~21:00"),
            List.of("BUSINESS_HOURS", "매일 09:00~20:00", "매일 09:00~20:00; 라스트오더 19:30"))) {
            for (boolean reverse : List.of(false, true)) {
                var field = Field.valueOf(row.getFirst());
                var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(field, Evidence.unknown()), List.of(), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
                var citation = new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_EXTRACT, "https://blog.example.org", "c".repeat(64), NOW, null);
                var values = reverse ? List.of(row.get(2), row.get(1)) : List.of(row.get(1), row.get(2));
                state.supplement(field, FieldStatus.PRESENT, values.stream().map(value -> new MapFirstSnapshot.Fact(UUID.randomUUID(), field, value, List.of(citation.id()))).toList(), List.of(citation), List.of());
                var result = state.finish(NOW, null);
                assertThat(result.status()).as(row + " reverse=" + reverse).isEqualTo(Status.READY);
                assertThat(result.conflicts()).isEmpty();
            }
        }
    }
    @Test void completeFieldsCannotBeOverwrittenAndHardStopsWin() {
        var state = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(), List.of(), MenuApplicability.FOOD), full(Source.NAVER_PUBLIC_HTML), NOW);
        state.supplement(Field.PRICE, FieldStatus.PRESENT, List.of(new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.PRICE, "99,000원", List.of(UUID.randomUUID()))), List.of(), List.of());
        assertThat(state.finish(NOW, null).facts().stream().map(MapFirstSnapshot.Fact::value)).doesNotContain("99,000원");
        for (Reason reason : List.of(Reason.CAPABILITY_EXPIRED, Reason.STALE_TARGET, Reason.OWNER_INACTIVE)) {
            var stopped = state.finish(NOW, reason); assertThat(stopped.status()).isEqualTo(Status.SKIPPED); assertThat(stopped.facts()).isEmpty(); assertThat(stopped.researchedAt()).isNull();
        }
    }
    @Test void deniedFactFieldsAndDerivedOutputNeverBecomeFactsOrKeywords() {
        var profile = profile(Source.NAVER_PUBLIC_HTML, List.of(Capability.PERSIST_FACT_PROJECTION, Capability.PARSE_STRUCTURED_FACTS, Capability.DISPLAY_PROJECTION), List.of("parking", "keywords"), List.of("keywords"));
        var result = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(), List.of(), MenuApplicability.FOOD), profile, NOW).finish(NOW, null);
        assertThat(result.facts()).singleElement().satisfies(f -> assertThat(f.field()).isEqualTo(Field.PARKING));
        assertThat(result.keywords()).isEmpty();
        var noFacts = new NeutralPracticalCompletion(target("FOOD"), observed(Map.of(), List.of(), MenuApplicability.FOOD), null, NOW).finish(NOW, Reason.BUDGET_EXHAUSTED);
        assertThat(noFacts.status()).isEqualTo(Status.FAILED); assertThat(noFacts.reason()).isEqualTo(Reason.BUDGET_EXHAUSTED); assertThat(noFacts.citations()).isEmpty();
    }
}
