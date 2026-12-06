package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import static com.pinpop.placeenrichment.infrastructure.naver.NaverJointAcquisitionTest.*;
import static org.assertj.core.api.Assertions.*;

/** Synthetic variants of observed body/argument/ref shapes; these are not live-site quality evidence. */
class NaverReviewMaterialTest {
    static final URI MOBILE=URI.create("https://m.place.naver.com/restaurant/101/home");
    static Set<String> fields(){var f=new HashSet<>(FIELDS);f.add("htmlDocument");return Set.copyOf(f);}
    static String html(Map<String,Object> extras,Map<String,Object> cache){
        var detail=new LinkedHashMap<String,Object>();detail.put("base",base("101","다른 상호 표기","서울 예시로 7"));
        detail.put("menus",List.of("라떼6000"));detail.putAll(extras);
        var state=new LinkedHashMap<String,Object>();state.put("ROOT_QUERY",Map.of("placeDetail({\"input\":{\"id\":\"101\"}})",detail));state.putAll(cache);
        return "<html><script>window.__APOLLO_STATE__="+JSON.writeValueAsString(state)+";</script></html>";
    }
    static NaverJointPlaceDecoder.Capture capture(String html){return NaverJointPlaceDecoder.readReviews(html,TARGET,true,"101",fields(),NOW,MOBILE,NaverMinimalState.read(html,true));}
    @Test void bodyAndUnknownNestedTextKeepConditionsWithoutProfileOrLinkSpans(){
        var rows=List.of(Map.of("id","r1","body","평일은 조용해요 https://example.org/post 주말은 붐벼요","author",Map.of("nickname","PRIVATE_SENTINEL"),"images",List.of("MEDIA_SENTINEL")),
            Map.of("id","r2","unexpectedBody",Map.of("words","유모차도 들어가기 편해요")));
        try(var result=capture(html(Map.of("visitorReviews({\"input\":{}})",Map.of("items",rows)),Map.of()))){
            var material=result.document().reviewMaterial();assertThat(material.visitorReviews()).hasSize(2);
            assertThat(material.visitorReviews().getFirst().body()).contains("평일은 조용해요","주말은 붐벼요").doesNotContain("https://");
            assertThat(material.visitorReviews().toString()).doesNotContain("PRIVATE_SENTINEL","MEDIA_SENTINEL");
            assertThat(material.visitorReviews().getFirst().json()).doesNotContain("PRIVATE_SENTINEL","MEDIA_SENTINEL");
            assertThat(material.visitorReviews().get(1).body()).isEmpty();
            assertThat(material.visitorReviews().get(1).kind()).isEqualTo(NaverReviewMaterial.ReviewKind.TEXT_CANDIDATE);
            assertThat(material.visitorReviews().get(1).json()).contains("유모차");
            assertThat(result.document().values()).anyMatch(v->v.field().equals("menus"));
        }
    }
    @Test void missingAndCyclicBranchesKeepNormalReviewsAndReferencedVisitorStatistics(){
        var refs=Map.<String,Object>of("good",Map.of("body","반려동물과 야외석 이용"),"cycle",Map.of("__ref","cycle"),
            "stats",Map.of("visitorReviewsTotal",12,"analysis",Map.of("votedKeyword",Map.of("details",List.of(Map.of("displayName","좌석이 편해요","count",7))))));
        String input=html(Map.of("visitorReviews",Map.of("items",List.of(Map.of("__ref","missing"),Map.of("__ref","cycle"),Map.of("__ref","good"))),
            "visitorReviewStats",Map.of("__ref","stats"),"informationTab",Map.of("keywordList",List.of("테라스","커피"))),refs);
        try(var result=capture(input)){
            var material=result.document().reviewMaterial();assertThat(material.visitorReviews()).singleElement().satisfies(v->assertThat(v.body()).contains("반려동물"));
            assertThat(material.visitorReviewStats()).isNull();assertThat(material.placeKeywords()).isEmpty();
            assertThat(material.droppedBranches()).isEqualTo(2);assertThat(result.incomplete()).isFalse();
        }
    }
    @Test void unrelatedCacheIsNotScannedAndLegacyProjectionDoesNotAcquireReviews(){
        String input=html(Map.of("visitorReviews",List.of(Map.of("body","선택된 매장의 후기"))),Map.of("other-place",Map.of("visitorReviews",List.of(Map.of("body","OTHER_SENTINEL")))));
        try(var result=capture(input)){
            assertThat(result.document().reviewMaterial().visitorReviews()).singleElement().satisfies(v->assertThat(v.json()).doesNotContain("OTHER_SENTINEL"));
        }
        try(var legacy=NaverJointPlaceDecoder.readMinimal(input,TARGET,true,"101",fields(),NOW,MOBILE,NaverMinimalState.read(input,true))){
            assertThat(legacy.document().reviewMaterial().present()).isFalse();
        }
    }
    @Test void blankIdsAreMissingMetadataAndDoNotHideALaterRealReviewId(){
        var rows=List.of(Map.of("id","","body","평일은 조용해요"),Map.of("id","   ","body","주말은 붐벼요"),Map.of("id","","reviewId","real-id","body","유모차 이용 가능해요"));
        try(var result=capture(html(Map.of("visitorReviews",rows),Map.of()))){
            var reviews=result.document().reviewMaterial().visitorReviews();assertThat(reviews).hasSize(3);
            assertThat(reviews.get(0).id()).isNull();assertThat(reviews.get(1).id()).isNull();assertThat(reviews.get(2).id()).isEqualTo("real-id");
        }
    }
    @Test void failedContainerBranchDoesNotHideNormalSiblingReviews(){
        var containers=Map.of("items",List.of(Map.of("__ref","missing")),"reviews",List.of(Map.of("body","정상 형제 후기")));
        try(var result=capture(html(Map.of("visitorReviews",containers),Map.of()))){
            var material=result.document().reviewMaterial();assertThat(material.visitorReviews()).singleElement().satisfies(v->assertThat(v.body()).contains("정상 형제 후기"));
            assertThat(material.droppedBranches()).isEqualTo(1);assertThat(result.document().values()).isNotEmpty();
        }
    }
    @Test void duplicateIdsAndNormalizedBodiesDoNotConsumeTheTwentyUniqueReviewSlots(){
        String first="카페 공간이 편해요";
        String equivalent=java.text.Normalizer.normalize(first,java.text.Normalizer.Form.NFD).replace(" ","\u00a0\uFEFF");
        var rows=new ArrayList<Map<String,Object>>();rows.add(Map.of("id","same-id","body",first));
        for(int i=0;i<20;i++)rows.add(i%2==0?Map.of("id","same-id","body","같은 후기의 수정 문구 "+i):Map.of("id","duplicate-body-"+i,"body",equivalent));
        for(int i=0;i<19;i++)rows.add(Map.of("id","unique-"+i,"body","새로운 방문 조건 "+i));
        rows.add(Map.of("id","over-limit","body","스무 개 뒤의 후기"));
        try(var result=capture(html(Map.of("visitorReviews",rows),Map.of()))){
            var reviews=result.document().reviewMaterial().visitorReviews();assertThat(reviews).hasSize(20);
            assertThat(result.document().reviewMaterial().duplicateReviews()).isEqualTo(20);
            assertThat(reviews.getFirst().body()).isEqualTo(first);assertThat(reviews.getLast().body()).isEqualTo("새로운 방문 조건 18");
            assertThat(reviews.stream().map(NaverReviewMaterial.Review::id)).contains("unique-0","unique-18").doesNotContain("over-limit","duplicate-body-1");
            assertThat(result.document().values()).isNotEmpty();
        }
    }
    @Test void inputLimitKeepsOriginalTwentyAndEmptyReviewDataIsNotAFailure(){
        var rows=new ArrayList<Map<String,Object>>();for(int i=0;i<25;i++)rows.add(Map.of("body","방문 조건 "+i));
        try(var result=capture(html(Map.of("visitorReviews",rows),Map.of()))){
            assertThat(result.document().reviewMaterial().visitorReviews()).hasSize(20);
            assertThat(result.document().reviewMaterial().visitorReviews().getLast().body()).isEqualTo("방문 조건 19");
        }
        try(var result=capture(html(Map.of(),Map.of()))){assertThat(result.document().reviewMaterial().present()).isFalse();assertThat(result.document().values()).isNotEmpty();}
    }
    @Test void explicitSelectedVisibleReviewSectionUsesTheSameHtmlAndExcludesOtherSections(){
        for(String tag:List.of("div","section")){
            String input=html(Map.of(),Map.of()).replace("</html>","<"+tag+" data-place-id='202' aria-label='방문자 리뷰'>OTHER_SENTINEL</"+tag+"><"+tag+" data-place-id='101' aria-label='방문자 리뷰'>평일은 조용해요 <a href='https://example.org'>자세한 후기</a></"+tag+"></html>");
            try(var result=capture(input)){assertThat(result.document().reviewMaterial().visibleReviewSection()).contains("평일은 조용해요").doesNotContain("OTHER_SENTINEL","https://");}
        }
    }
    @Test void unclosedScriptCannotMasqueradeAsAVisibleReviewSection(){
        String input=html(Map.of(),Map.of()).replace("</html>","<script>const example=\"<div data-place-id='101' aria-label='방문자 리뷰'>SCRIPT_SENTINEL</div>\";");
        try(var result=capture(input)){assertThat(result.document().reviewMaterial().visibleReviewSection()).isNull();}
    }
    @Test void commentedSectionsAreNotVisibleAndClosedCommentsKeepTheNextRealSection(){
        String section="<section data-place-id='101' aria-label='방문자 리뷰'>COMMENT_SENTINEL</section>";
        for(String comment:List.of("<!--"+section+"-->","<!--"+section)){
            String input=html(Map.of(),Map.of()).replace("</html>",comment+"</html>");
            try(var result=capture(input)){assertThat(result.document().reviewMaterial().visibleReviewSection()).isNull();}
        }
        String input=html(Map.of(),Map.of()).replace("</html>","<!--"+section+"--><section data-place-id='101' aria-label='방문자 리뷰'>평일은 조용해요</section></html>");
        try(var result=capture(input)){assertThat(result.document().reviewMaterial().visibleReviewSection()).contains("평일은 조용해요").doesNotContain("COMMENT_SENTINEL");}
    }
    @Test void scriptCommentExamplesCannotHideTheNextRealVisibleSection(){
        String input=html(Map.of(),Map.of()).replace("</html>","<script>const example='<!--';</script><section data-place-id='101' aria-label='방문자 리뷰'>야외석은 반려동물 동반 가능해요</section></html>");
        try(var result=capture(input)){assertThat(result.document().reviewMaterial().visibleReviewSection()).contains("야외석은 반려동물 동반 가능해요");}
    }
    @Test void selectedSearchHtmlAlsoSuppliesItsVisibleReviewSection(){
        String input=page(List.of(base("101","다른 상호 표기","서울 예시로 7"))).replace("</html>","<section data-place-id='202' aria-label='방문자 리뷰'>OTHER_SENTINEL</section><section data-place-id='101' aria-label='방문자 리뷰'>검색의 선택된 장소 후기</section></html>");
        URI search=URI.create("https://search.naver.com/search.naver");
        try(var result=NaverJointPlaceDecoder.readReviews(input,TARGET,false,null,fields(),NOW,search,NaverMinimalState.read(input,false))){
            assertThat(result.selectedId()).isEqualTo("101");assertThat(result.document().sourceId()).isEqualTo("naver-search");
            assertThat(result.document().reviewMaterial().visibleReviewSection()).contains("검색의 선택된 장소 후기").doesNotContain("OTHER_SENTINEL");
        }
    }
    @Test void realTransportUsesOnlyTheObservedSearchAndMobileGets()throws Exception{
        try(var server=new Server()){
            server.html("/naver",search());server.html("/restaurant/101/home",html(Map.of("visitorReviewStats",Map.of("visitorReviewsTotal",7)),Map.of()));server.start();
            try(var evidence=server.fixture.adapter.collect(TARGET,fields(),Duration.ofSeconds(5),new Reservation(),NaverParserVersion.V5)){
                assertThat(evidence.documents().getFirst().reviewMaterial().visitorReviewStats()).isNull();assertThat(evidence.documents().getFirst().reviewMaterial().present()).isFalse();
                assertThat(evidence.rawDocuments()).isEmpty();
            }assertThat(server.gets).hasValue(2);
        }
    }

    @Test void selectedOnlyReviewsAndStatisticsCannotBecomeProseOrUseTheTwentySlots(){
        var rows=new ArrayList<Map<String,Object>>();
        for(int i=0;i<30;i++)rows.add(Map.of("id","vote-"+i,"selectedKeywords",List.of(Map.of("displayName","SELECTED_LABEL_SENTINEL","count",50))));
        rows.add(Map.of("id","metadata-only","visitedAt","2026-10-25","rating",5));
        for(int i=0;i<21;i++)rows.add(Map.of("id","written-"+i,"body","실제 방문 조건 "+i));
        var extras=Map.<String,Object>of("visitorReviews",Map.of("items",rows),"visitorReviewStats",Map.of("votedKeyword",List.of("STAT_SENTINEL")),"informationTab",Map.of("keywordList",List.of("MERCHANT_SENTINEL")));
        try(var result=capture(html(extras,Map.of()))){
            var material=result.document().reviewMaterial();assertThat(material.visitorReviews()).hasSize(20);
            assertThat(material.visitorReviews().getFirst().body()).isEqualTo("실제 방문 조건 0");
            assertThat(material.visitorReviews().getLast().body()).isEqualTo("실제 방문 조건 19");
            assertThat(material.visitorReviewStats()).isNull();assertThat(material.placeKeywords()).isEmpty();
            assertThat(material.visitorReviews()).allSatisfy(v->assertThat(v.json()).doesNotContain("SELECTED_LABEL_SENTINEL","MERCHANT_SENTINEL"));
        }
        try(var result=capture(html(Map.of("visitorReviews",rows.subList(0,31),"visitorReviewStats",Map.of("count",20)),Map.of()))){
            assertThat(result.document().reviewMaterial().present()).isFalse();
        }
    }
    @Test void writtenWordsMatchingASelectedPhraseRemainWhileNestedLabelsAndProfilesAreRemoved(){
        var row=Map.of("body","음식이 맛있어요. 평일에는 창가에서 조용히 쉬었어요","selectedKeywords",List.of(Map.of("displayName","SELECTED_LABEL_SENTINEL")),
            "votedKeyword",Map.of("text","VOTED_SENTINEL"),"authorId","PRIVATE_SENTINEL","images",List.of("MEDIA_SENTINEL"));
        try(var result=capture(html(Map.of("visitorReviews",List.of(row)),Map.of()))){
            var review=result.document().reviewMaterial().visitorReviews().getFirst();
            assertThat(review.body()).contains("음식이 맛있어요","평일");
            assertThat(review.kind()).isEqualTo(NaverReviewMaterial.ReviewKind.WRITTEN_REVIEW);
            assertThat(review.json()).doesNotContain("SELECTED_LABEL_SENTINEL","VOTED_SENTINEL","PRIVATE_SENTINEL","MEDIA_SENTINEL");
        }
    }
    @Test void unfamiliarObjectsAndBareTextStayCandidatesWithoutAnInventedFlattenedBody(){
        var rows=List.of(Map.of("id","unknown-1","unexpectedBody",Map.of("words","주말에는 기다렸어요")),
            Map.of("id","unknown-2","anotherShape",List.of("평일에는 대기가 없었어요")),"유모차가 들어갈 수 있었어요",Map.of("recommendations",Map.of("words","두 명이 앉기 좋은 좌석을 추천해요")));
        try(var result=capture(html(Map.of("visitorReviews",rows),Map.of()))){
            assertThat(result.document().reviewMaterial().visitorReviews()).hasSize(4).allSatisfy(review->{
                assertThat(review.kind()).isEqualTo(NaverReviewMaterial.ReviewKind.TEXT_CANDIDATE);
                assertThat(review.body()).isEmpty();assertThat(review.bodyKey()).isNull();
            });
            assertThat(result.document().reviewMaterial().visitorReviews().getFirst().json()).contains("주말");
        }
    }
    @Test void sameMobileHtmlSuppliesVenueGuidanceEvenWhenStructuredReviewsArePresent(){
        String input=html(Map.of("visitorReviews",List.of(Map.of("body","평일에는 조용했어요")),
            "introduction","야외 좌석이 있습니다<script>SCRIPT_SENTINEL</script>",
            "informationTab",Map.of("facilities",List.of("유아용 의자 제공"),"keywordList",List.of("MERCHANT_SENTINEL"),"recommendations",List.of("OTHER_SENTINEL"))),Map.of());
        input=input.replace("<script>SCRIPT_SENTINEL</script>","\\u003cscript>SCRIPT_SENTINEL\\u003c/script>");
        input=input.replace("</html>","<section data-place-id='202' aria-label='이용 안내'>OTHER_SENTINEL</section><section data-place-id='101' aria-label='이용 안내'>반려견은 야외석만 가능<section class='selected-keywords'>SELECTED_LABEL_SENTINEL</section><div class='profile'>PRIVATE_SENTINEL</div></section></html>");
        try(var result=capture(input)){
            var material=result.document().reviewMaterial();assertThat(material.visitorReviews()).hasSize(1);
            assertThat(material.mobilePlaceBody()).contains("야외 좌석","유아용 의자","반려견은 야외석만 가능").doesNotContain("SCRIPT_SENTINEL","OTHER_SENTINEL","MERCHANT_SENTINEL","SELECTED_LABEL_SENTINEL","PRIVATE_SENTINEL");
        }
    }
    @Test void visibleReviewLabelsDoNotBecomeAReviewAndUnknownSectionDoesNotDiscardPracticalFields(){
        String input=html(Map.of(),Map.of()).replace("</html>","<section data-place-id='101' aria-label='방문자 리뷰'><section class='selected-keywords'>SELECTED_LABEL_SENTINEL</section><div>평일에는 조용했어요</div></section></html>");
        try(var result=capture(input)){
            assertThat(result.document().reviewMaterial().visibleReviewSection()).contains("평일에는 조용했어요").doesNotContain("SELECTED_LABEL_SENTINEL");
        }
        String other=html(Map.of(),Map.of()).replace("</html>","<section data-place-id='202' aria-label='소개'>OTHER_SENTINEL</section></html>");
        try(var result=capture(other)){
            assertThat(result.document().reviewMaterial().mobilePlaceBody()).isNull();assertThat(result.document().values()).isNotEmpty();
        }
    }
}
