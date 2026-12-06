package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverJointDescription.Sentence;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

class NaverJointDescriptionTest {
    private static final UUID ID=UUID.randomUUID(),CITATION=UUID.randomUUID();
    private static NaverJointDescription.Allowed allowed(){
        var citation=new Citation(CITATION,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://m.place.naver.com","a".repeat(64),Instant.parse("2026-10-22T00:00:00Z"),null);
        var material=new NaverJointIntroduction.Material(ID,ObservationKind.VENUE_FACT,ObservationTopic.AMENITY,"야외석",List.of(citation),Map.of(Source.NAVER_PUBLIC_HTML,Set.of("introduction")));
        return new NaverJointDescription.Allowed(Map.of(ID,material),material.fields(),List.of("매일 10:00-18:00"));
    }
    @Test void oneToFiveGroundedRowsAndExact500Codepoint2000ByteBoundaryAreSupported(){
        for(int count:List.of(1,3,5)){
            var sentences=new ArrayList<Sentence>();for(int i=0;i<count;i++)sentences.add(new Sentence("근거에 있는 특징 "+i+"예요.",List.of(ID)));
            assertThat(NaverJointDescription.render(sentences,allowed())).isNotNull();
        }
        var text="😀".repeat(500);var result=NaverJointDescription.render(List.of(new Sentence(text,List.of(ID))),allowed());
        assertThat(result.text()).isEqualTo(text);assertThat(result.citationIds()).containsExactly(CITATION);
        assertThatThrownBy(()->MapFirstDescription.requireText("가".repeat(201))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void actualSentenceReferencesKeepOnlyTheirFieldsEvenWhenUnusedMaterialSharesTheCitation(){
        var source=Source.NAVER_PUBLIC_HTML;var original=allowed();var keywordId=UUID.randomUUID();
        var keyword=new NaverJointIntroduction.Material(keywordId,ObservationKind.VENUE_FACT,ObservationTopic.DISTINCTIVE_FEATURE,
            "창가 좌석",original.items().get(ID).contributors(),Map.of(source,Set.of("keywords")));
        var input=new NaverJointDescription.Allowed(Map.of(ID,original.items().get(ID),keywordId,keyword),Map.of(source,Set.of("keywords","introduction")),List.of());
        var selected=NaverJointDescription.renderWithFields(List.of(new Sentence("창가 좌석이 있어요.",List.of(keywordId))),input);
        assertThat(selected.fields()).containsExactlyEntriesOf(Map.of(source,Set.of("keywords")));
        assertThat(selected.description().citationIds()).containsExactly(CITATION);
        var intro=NaverJointDescription.renderWithFields(List.of(new Sentence("야외석이 있어요.",List.of(ID))),input);
        assertThat(intro.fields()).containsExactlyEntriesOf(Map.of(source,Set.of("introduction")));
        assertThatThrownBy(()->selected.fields().get(source).add("introduction")).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void malformedOptionalProseIsIsolatedAndNeverRepaired(){
        for(String text:List.of("a".repeat(501),"😀".repeat(501),"bad\uD800","bad\uDC00","\u1100\u1161","\0","https://example.org"," "))
            assertThat(NaverJointDescription.render(List.of(new Sentence(text,List.of(ID))),allowed())).as(text).isNull();
        assertThat(NaverJointDescription.render(List.of(),allowed())).isNull();
        assertThat(NaverJointDescription.render(Collections.nCopies(6,new Sentence("근거 있는 설명이에요.",List.of(ID))),allowed())).isNull();
        assertThat(NaverJointDescription.render(List.of(new Sentence("설명이에요.",List.of(UUID.randomUUID()))),allowed())).isNull();
        assertThat(NaverJointDescription.render(List.of(new Sentence("설명이에요.",List.of(ID,ID))),allowed())).isNull();
        assertThat(NaverJointDescription.render(List.of(new Sentence("매일 10:00-18:00",List.of(ID))),allowed())).isNull();
    }
}
