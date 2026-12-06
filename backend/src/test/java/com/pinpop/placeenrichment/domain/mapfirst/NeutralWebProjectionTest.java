package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

class NeutralWebProjectionTest {
    @ParameterizedTest @ValueSource(strings = {"매일 09:00~20:00", "매일 24시간", "연중무휴 24시간", "월 09:00~20:00 화 09:00~20:00 수 09:00~20:00 목 09:00~20:00 금 09:00~20:00 토 09:00~20:00 일 휴무", "월~금 09:00~20:00 토 09:00~18:00 일 휴무"})
    void completeDailyOrWeeklyScheduleCanCompleteThePracticalGraph(String hours) {
        var result = evaluate(hours);
        assertThat(result.status()).isEqualTo(Status.READY);
        assertThat(result.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PRESENT);
        assertThat(result.facts()).hasSize(4);
    }
    @ParameterizedTest @ValueSource(strings = {"매일 20:00 마감", "매일 09:00 오픈", "월 09:00~20:00 화 20:00 마감 수 20:00 마감 목 20:00 마감 금 20:00 마감 토 20:00 마감 일 휴무"})
    void openOrClosingTimeAlonePreservesFactsButCannotCompleteHours(String hours) {
        var result = evaluate(hours);
        assertThat(result.status()).isEqualTo(Status.PARTIAL);
        assertThat(result.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PARTIAL);
        assertThat(result.facts()).hasSize(4);
        assertThat(result.facts()).anySatisfy(fact -> assertThat(fact.value()).isEqualTo(hours));
    }
    @Test void shortMenuNamesCannotAdoptAnotherItemsPrice() {
        for (String menu : List.of("차", "라떼", "국수")) {
            String other = Map.of("차", "녹차", "라떼", "말차라떼", "국수", "비빔국수").get(menu);
            assertThat(evaluate("매일 09:00~20:00", menu, other + " 5,000원").fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.UNKNOWN);
            for (String price : List.of(menu + " 5,000원", menu + ": 5,000원 (큰 잔)"))
                assertThat(evaluate("매일 09:00~20:00", menu, price).fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.PRESENT);
        }
    }
    @Test void allAcceptedHoursGroupsMustBeCompleteBeforeReady() {
        for (String second : List.of("2층 매일 20:00 마감", "2층 매일 10:00~21:00")) {
            var extra = new CandidateFact("second-floor", Field.BUSINESS_HOURS, second, List.of(new EvidenceLocator("web-1", second)));
            var result = evaluate("1층 매일 09:00~20:00", "합성 국수", "합성 국수 10,000원", List.of(extra), false);
            assertThat(result.status()).as(second).isEqualTo(second.contains("마감") ? Status.PARTIAL : Status.READY);
            assertThat(result.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(second.contains("마감") ? FieldStatus.PARTIAL : FieldStatus.PRESENT);
            assertThat(result.facts().stream().filter(f -> f.field() == Field.BUSINESS_HOURS).map(MapFirstSnapshot.Fact::value))
                .containsExactly("1층 매일 09:00~20:00", second);
            assertThat(result.citations()).hasSize(2);
            assertThat(result.conflicts()).isEmpty();
        }
    }
    @Test void keywordOnlySourceKeepsItsOwnCitationAfterPracticalFactsAreAdopted() {
        String phrase = "조용한 분위기";
        var extra = new CandidateFact("keyword-only", Field.FEATURE_REVIEW, phrase, List.of(new EvidenceLocator("web-1", phrase)));
        for (boolean allowed : List.of(false, true)) {
            var result = evaluate("매일 09:00~20:00", "합성 국수", "합성 국수 10,000원", List.of(extra), allowed);
            assertThat(result.status()).isEqualTo(Status.READY);
            assertThat(result.keywords()).hasSize(allowed ? 1 : 0);
            assertThat(result.citations()).hasSize(allowed ? 2 : 1);
            if (allowed) {
                assertThat(result.keywords().getFirst().text()).isEqualTo(phrase);
                var practicalRefs = result.facts().stream().flatMap(f -> f.citationIds().stream()).collect(java.util.stream.Collectors.toSet());
                assertThat(result.keywords().getFirst().citationIds()).doesNotContainAnyElementsOf(practicalRefs);
                assertThat(result.citations().stream().map(Citation::id)).containsAll(result.keywords().getFirst().citationIds());
            }
        }
    }
    private static NeutralEnrichmentResult evaluate(String hours) { return evaluate(hours, "합성 국수", "합성 국수 10,000원"); }
    private static NeutralEnrichmentResult evaluate(String hours, String menu, String price) {
        return evaluate(hours, menu, price, List.of(), false);
    }
    private static NeutralEnrichmentResult evaluate(String hours, String menu, String price, List<CandidateFact> extras, boolean keywordsAllowed) {
        var now = NeutralPracticalCompletionTest.NOW;
        var target = NeutralPracticalCompletionTest.target("FOOD");
        var state = new NeutralPracticalCompletion(target, NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND, now), null, now);
        var values = new LinkedHashMap<Field, String>();
        values.put(Field.MENU, menu); values.put(Field.PRICE, price); values.put(Field.PARKING, "주차 불가"); values.put(Field.BUSINESS_HOURS, hours);
        var document = new SourceDocument("web-0", URI.create("https://synthetic.example.org/place"), target.target().name(),
            target.target().name() + "\n" + target.target().roadAddress() + "\n" + String.join("\n", values.values()), null, 0);
        var source = new SearchSource(document, PageKind.DETAIL, SourceTier.EDITORIAL, SourceCoverage.PARTIAL,
            new ExplicitIdentity(target.target().name(), null, target.target().roadAddress()), Map.of());
        var sources = new ArrayList<SearchSource>(List.of(source));
        if (!extras.isEmpty()) {
            var extraDocument = new SourceDocument("web-1", URI.create("https://other.example.org/place"), target.target().name(),
                target.target().name() + "\n" + target.target().roadAddress() + "\n" + String.join("\n", extras.stream().map(CandidateFact::value).toList()), null, 1);
            sources.add(new SearchSource(extraDocument, PageKind.DETAIL, SourceTier.EDITORIAL, SourceCoverage.PARTIAL,
                new ExplicitIdentity(target.target().name(), null, target.target().roadAddress()), Map.of()));
        }
        var evidence = MapFirstEvidenceSet.webOnly(target, sources.stream().map(MapFirstEvidenceSet::snippet).toList());
        var facts = new ArrayList<CandidateFact>();
        values.forEach((field, value) -> facts.add(new CandidateFact("f-" + field.name(), field, value, List.of(new EvidenceLocator("web-0", value)))));
        facts.addAll(extras);
        var assessment = MapFirstCompletionPolicy.assess(evidence,
            new ModelOutput(new Candidate(CandidateOutcome.SUCCESS, facts), List.of(), List.of(), List.of()), NaverPlaceObservation.FIELDS);
        assertThat(assessment.rejections()).isEmpty();
        var stamps = new LinkedHashMap<String, NeutralWebProjection.SourceStamp>();
        stamps.put("web-0", new NeutralWebProjection.SourceStamp(RetrievalMethod.TAVILY_SEARCH, "https://synthetic.example.org", "a".repeat(64), now, null));
        if (!extras.isEmpty()) stamps.put("web-1", new NeutralWebProjection.SourceStamp(RetrievalMethod.TAVILY_SEARCH, "https://other.example.org", "b".repeat(64), now, null));
        NeutralWebProjection.apply(state, assessment, stamps,
            NeutralPracticalCompletionTest.full(EnrichmentSourceProfile.Source.TAVILY_WEB), now, keywordsAllowed);
        return state.finish(now, null);
    }
}
