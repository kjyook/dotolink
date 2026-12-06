package com.pinpop.placeenrichment.domain.persistence;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class NeutralEnrichmentResultTest {
    static final Instant NOW=Instant.parse("2026-10-17T00:00:00Z");
    static NeutralEnrichmentResult ready() {
        UUID citation=UUID.randomUUID(); var fields=new EnumMap<Field,FieldState>(Field.class);
        var facts=new ArrayList<MapFirstSnapshot.Fact>();
        for(Field field:List.of(Field.MENU,Field.PRICE,Field.PARKING,Field.BUSINESS_HOURS)) {
            UUID id=UUID.randomUUID(); facts.add(new MapFirstSnapshot.Fact(id,field,"검증한 "+field,List.of(citation)));
            fields.put(field,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,List.of(id)));
        }
        return new NeutralEnrichmentResult(Status.READY,POLICY,NOW,null,fields,facts,
            List.of(new Citation(citation,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,
                "https://search.naver.com","ab".repeat(32),NOW.minusSeconds(10),null)),List.of(),List.of(),List.of(),null);
    }
    @Test void completePracticalGraphIsReadyWithoutKeywordsDescriptionOrSameTimeCitations() {
        var result=ready(); assertThat(result.status()).isEqualTo(Status.READY);
        assertThat(result.keywords()).isEmpty(); assertThat(result.description()).isNull();
        assertThat(result.citations().getFirst().observedAt()).isBefore(result.researchedAt());
        result.requireTerminalAt(NOW);
        assertThatThrownBy(()->result.requireTerminalAt(NOW.plusSeconds(1))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void terminalMatrixPreservesEmptyFailureAndSkippedTimeMeanings() {
        for(Status s:List.of(Status.PENDING,Status.PROCESSING,Status.RETRY_WAIT)) {
            assertThat(empty(s,null,null).terminal()).isFalse();
            assertThatThrownBy(()->empty(s,Reason.DEADLINE,null)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->empty(s,null,NOW)).isInstanceOf(IllegalArgumentException.class);
        }
        for(Reason reason:List.of(Reason.STALE_TARGET,Reason.CAPABILITY_EXPIRED,Reason.OWNER_INACTIVE)) {
            empty(Status.SKIPPED,reason,null).requireTerminalAt(NOW);
            assertThatThrownBy(()->empty(Status.SKIPPED,reason,NOW)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->empty(Status.FAILED,reason,NOW)).isInstanceOf(IllegalArgumentException.class);
        }
        for(Reason reason:List.of(Reason.SOURCE_INCOMPLETE,Reason.IDENTITY_UNVERIFIED,Reason.ACCESS_BLOCKED,
            Reason.PROVIDER_UNAVAILABLE,Reason.BUDGET_EXHAUSTED,Reason.ATTEMPT_EXHAUSTED,Reason.DEADLINE,Reason.INTERNAL_FAILURE))
            empty(Status.FAILED,reason,NOW).requireTerminalAt(NOW);
        assertThatThrownBy(()->empty(Status.FAILED,null,NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->empty(Status.PARTIAL,Reason.SOURCE_INCOMPLETE,NOW)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void fieldsMustReferenceTheirOwnFactsAndReadyCannotHideMissingApplicability() {
        var r=ready(); var fields=new EnumMap<>(r.fields());
        fields.put(Field.PRICE,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,r.fields().get(Field.MENU).factIds()));
        assertThatThrownBy(()->copy(r,Status.READY,null,fields,r.facts(),r.citations(),null)).isInstanceOf(IllegalArgumentException.class);
        fields.put(Field.PRICE,FieldState.unknown());
        var facts=r.facts().stream().filter(f->f.field()!=Field.PRICE).toList();
        assertThat(copy(r,Status.PARTIAL,Reason.SOURCE_INCOMPLETE,fields,facts,r.citations(),null).status()).isEqualTo(Status.PARTIAL);
        assertThatThrownBy(()->copy(r,Status.READY,null,fields,facts,r.citations(),null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->copy(r,Status.READY,Reason.SOURCE_INCOMPLETE,r.fields(),r.facts(),r.citations(),null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->copy(r,Status.FAILED,Reason.DEADLINE,r.fields(),r.facts(),r.citations(),null)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void notApplicableFieldsNeedNoInventedFacts() {
        var r=ready(); var fields=new EnumMap<>(r.fields());
        fields.put(Field.PRICE,new FieldState(Applicability.NOT_APPLICABLE,FieldStatus.NOT_APPLICABLE,List.of()));
        var facts=r.facts().stream().filter(f->f.field()!=Field.PRICE).toList();
        assertThat(copy(r,Status.READY,null,fields,facts,r.citations(),null).status()).isEqualTo(Status.READY);
        assertThatThrownBy(()->new FieldState(Applicability.UNKNOWN,FieldStatus.NOT_APPLICABLE,List.of())).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void sourceOriginsCannotRetainDownloadPathsQueriesOrUserInfo() {
        for(String origin:List.of("http://example.com","https://example.com/","https://example.com/photo?signature=sentinel",
            "https://user@example.com","https://example.com#fragment","https://example.com:443","https://EXAMPLE.com"))
            assertThatThrownBy(()->new Citation(UUID.randomUUID(),SourceKind.GENERAL_WEB_PAGE,RetrievalMethod.TAVILY_EXTRACT,
                origin,"ab".repeat(32),NOW,null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new Citation(UUID.randomUUID(),SourceKind.GENERAL_WEB_PAGE,RetrievalMethod.NAVER_DIRECT_HTTP,
            "https://example.com","ab".repeat(32),NOW,null)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void optionalDescriptionAndCitationDatesHaveStrictStorageBoundaries() {
        var r=ready(); UUID id=r.citations().getFirst().id();
        assertThat(copy(r,Status.READY,null,r.fields(),r.facts(),r.citations(),new Description("음료를 제공하는 장소입니다.",List.of(id))).description()).isNotNull();
        assertThat(new Description("가".repeat(500),List.of(id)).text()).hasSize(500);
        assertThatCode(()->new Description("😀".repeat(500),List.of(id))).doesNotThrowAnyException();
        for(String text:List.of("","  ","가".repeat(501),"😀".repeat(501),"https://example.com/image?token=sentinel","\uD800"))
            assertThatThrownBy(()->new Description(text,List.of(id))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->copy(r,Status.READY,null,r.fields(),r.facts(),r.citations(),new Description("설명입니다.",List.of(UUID.randomUUID())))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new Citation(id,SourceKind.GENERAL_WEB_PAGE,RetrievalMethod.TAVILY_SEARCH,"https://example.com",
            "ab".repeat(32),NOW,NOW.plusSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        var future=new Citation(id,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://search.naver.com","ab".repeat(32),NOW.plusSeconds(1),null);
        assertThatThrownBy(()->copy(r,Status.READY,null,r.fields(),r.facts(),List.of(future),null)).isInstanceOf(IllegalArgumentException.class);
    }
    static NeutralEnrichmentResult copy(NeutralEnrichmentResult r,Status status,Reason reason,Map<Field,FieldState> fields,
            List<MapFirstSnapshot.Fact> facts,List<Citation> citations,Description description) {
        return new NeutralEnrichmentResult(status,POLICY,r.researchedAt(),reason,fields,facts,citations,r.keywords(),r.conflicts(),r.warnings(),description);
    }
}
