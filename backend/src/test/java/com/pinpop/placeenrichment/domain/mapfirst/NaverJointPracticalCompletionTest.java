package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

class NaverJointPracticalCompletionTest {
    static final Instant NOW=NaverJointIntroductionTest.NOW;
    static Fact fact(String id,Field field,FieldStatus status,String value,String menu,String proof){
        return new Fact(id,field,status,value,menu,List.of(new Ref("naver-mobile","data",proof)));
    }
    static NaverJointEvidence evidence(String value){
        var doc=new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","a".repeat(64),NOW,
            List.of(new NaverJointEvidence.Value("data","/detail/menus","menus",value.startsWith("[")?value:tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(value),List.of(value))));
        return new NaverJointEvidence("123",List.of(doc),NaverPlaceObservation.empty(NaverPlaceObservation.Failure.NOT_FOUND,NOW),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE);
    }
    @ParameterizedTest @ValueSource(strings={"합성라떼6000","합성라떼 6,000","합성라떼 ₩6000","합성라떼 6000원"})
    void compactNumericCurrencyAndNoWonPriceFormatsStayLinkedToTheirMenu(String quote){
        var state=new NaverJointPracticalCompletion();var facts=List.of(fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote),fact("price",Field.PRICE,FieldStatus.PRESENT,"합성라떼: 6000","menu",quote));
        try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.FOOD,List.of(),facts,List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
        assertThat(state.fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.PRESENT);assertThat(state.missing()).doesNotContain(Field.MENU,Field.PRICE);
    }
    @Test void anotherLongerMenuNameCannotSupplyTheAdoptedMenuPrice(){
        var state=new NaverJointPracticalCompletion();String quote="바닐라합성라떼 6000";
        try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.FOOD,List.of(),List.of(
            fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote),fact("price",Field.PRICE,FieldStatus.PRESENT,"합성라떼: 6000","menu",quote)),List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
        assertThat(state.fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.UNKNOWN);assertThat(state.rejections()).containsKey(NaverJointPracticalCompletion.Rejection.PRICE_NOT_LINKED);
    }
    @Test void usefulPartialNaverHoursAreLockedWithoutRequiringAFullWeekBreakOrLastOrder(){
        var state=new NaverJointPracticalCompletion();String source="합성라떼 6000 매일 10:00-18:00 주차 불가";
        var facts=new ArrayList<>(List.of(fact("m",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,source),fact("p",Field.PRICE,FieldStatus.PRESENT,"합성라떼: 6000","m",source),
            fact("h",Field.BUSINESS_HOURS,FieldStatus.PARTIAL,"매일 10:00-18:00",null,source),fact("k",Field.PARKING,FieldStatus.PRESENT,"주차 불가",null,source)));
        try(var evidence=evidence(source)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.FOOD,List.of(),facts,List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
        assertThat(state.missing()).isEmpty();assertThat(state.finish(NOW,null).status()).isEqualTo(Status.PARTIAL);assertThat(state.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PARTIAL);
    }
    @Test void unknownCategoryOrUnprovenNonFoodCannotSuppressMissingMenusAndPrices(){
        for(var type:List.of(NaverPlaceObservation.MenuApplicability.UNKNOWN,NaverPlaceObservation.MenuApplicability.NON_FOOD)){
            var state=new NaverJointPracticalCompletion();try(var evidence=evidence("정보")){
                state.naver(new NaverJointModelOutput(true,type,List.of(),List.of(),List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);
            }
            assertThat(state.missing()).contains(Field.MENU,Field.PRICE);
        }
        var state=new NaverJointPracticalCompletion();try(var evidence=evidence("전시관")){
            state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.NON_FOOD,List.of(new Ref("naver-mobile","data","전시관")),List.of(),List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);
        }
        assertThat(state.fields().get(Field.MENU).status()).isEqualTo(FieldStatus.NOT_APPLICABLE);assertThat(state.missing()).doesNotContain(Field.MENU,Field.PRICE);
    }
    static void web(NaverJointPracticalCompletion state, String text, String address, List<Fact> facts) {
        var source=new MapFirstTypes.SourceDocument("web",java.net.URI.create("https://blog.naver.com/fixture/123"),"합성카페 후기",text,null,0);
        state.web(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),facts,
            List.of(new SourceDecision("web",Relation.TARGET,address,address))),Map.of("web",source),
            Map.of("web",new NeutralWebProjection.SourceStamp(RetrievalMethod.TAVILY_EXTRACT,"https://blog.naver.com","b".repeat(64),NOW,null)),
            "서울 예시로 7",NaverJointIntroductionTest.profile(Source.TAVILY_WEB,true,true),NOW,false);
    }
    static Fact webFact(Field field,String value,String menu,String quote) {
        return new Fact("web-fact",field,FieldStatus.PRESENT,value,menu,List.of(new Ref("web","body",quote)));
    }
    @ParameterizedTest @ValueSource(strings={"주차 문의","문의","주차는 매장에 문의하세요","주차 가능 여부는 문의","주차 정보 없음","미기재","모름"})
    void inquiryOnlyParkingCannotBecomePresentOrBeLocked(String value){
        for(boolean fromWeb:List.of(false,true)){
            var state=new NaverJointPracticalCompletion();
            if(fromWeb)web(state,value,null,List.of(webFact(Field.PARKING,value,null,value)));
            else try(var evidence=evidence(value)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(fact("parking",Field.PARKING,FieldStatus.PRESENT,value,null,value)),List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
            assertThat(state.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.UNKNOWN);assertThat(state.missing()).contains(Field.PARKING);
            assertThat(state.rejections()).containsKey(NaverJointPracticalCompletion.Rejection.PARKING_UNKNOWN);
        }
    }
    @ParameterizedTest @ValueSource(strings={"주차 불가","인근 공영주차장 이용, 할인 여부는 문의","주차 위치: 건물 뒤","방문객은 지하 2층에 세우세요"})
    void usefulParkingIsNotSubjectToANewPositiveFormatWhitelist(String value){
        var state=new NaverJointPracticalCompletion();web(state,value,null,List.of(webFact(Field.PARKING,value,null,value)));
        assertThat(state.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.PRESENT);assertThat(state.missing()).doesNotContain(Field.PARKING);
    }
    @Test void inventedParkingCannotTurnAnInquiryQuoteIntoAnAnswer(){
        var state=new NaverJointPracticalCompletion();web(state,"주차 문의",null,List.of(webFact(Field.PARKING,"주차 가능",null,"주차 문의")));
        assertThat(state.missing()).contains(Field.PARKING);
    }
    @Test void explicitVenueCoreConflictRejectsOnlyThatSourceWhileNearbyParkingAddressDoesNot(){
        var rejected=new NaverJointPracticalCompletion();web(rejected,"합성카페 주소: 서울 예시로 8. 주차 불가","서울 예시로 8",List.of(webFact(Field.PARKING,"주차 불가",null,"주차 불가")));
        assertThat(rejected.missing()).contains(Field.PARKING);assertThat(rejected.rejections()).containsKey(NaverJointPracticalCompletion.Rejection.VENUE_ADDRESS_CONFLICT);
        for(String address:Arrays.asList(null,"전남 광주 예시로 7 2층")){
            var accepted=new NaverJointPracticalCompletion();String text="합성카페 주소: 전남 광주 예시로 7 2층. 인근 공영주차장: 예시로 99. 주차장 이용 가능";
            web(accepted,text,address,List.of(webFact(Field.PARKING,"인근 공영주차장 이용 가능",null,"주차장 이용 가능")));
            assertThat(accepted.missing()).doesNotContain(Field.PARKING);
        }
    }
    @ParameterizedTest @ValueSource(strings={"합성라떼: 999999","합성라떼: 60","합성라떼: 무료"})
    void modelCannotMutateTheQuotedMenuAmountInNaverOrWeb(String value){
        for(boolean fromWeb:List.of(false,true)){
            var state=new NaverJointPracticalCompletion();String quote="합성라떼6000";
            try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),
                fromWeb?List.of(fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote)):List.of(fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote),fact("price",Field.PRICE,FieldStatus.PRESENT,value,"menu",quote)),List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
            if(fromWeb)web(state,quote,null,List.of(webFact(Field.PRICE,value,state.menus().getFirst().ref(),quote)));
            assertThat(state.fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.UNKNOWN);assertThat(state.rejections()).containsKey(NaverJointPracticalCompletion.Rejection.PRICE_NOT_LINKED);
        }
    }
    @ParameterizedTest @ValueSource(strings={"시가","변동","무료","가격 문의"})
    void explicitNonNumericMenuPricesRemainSupported(String value){
        String quote="합성라떼 "+value;var state=new NaverJointPracticalCompletion();
        try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(
            fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote),fact("price",Field.PRICE,FieldStatus.PRESENT,quote,"menu",quote)),List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
        assertThat(state.missing()).doesNotContain(Field.PRICE);
    }

    @ParameterizedTest @ValueSource(strings={"합성라떼6000, 합성케이크7000","[{\"name\":\"합성라떼\",\"price\":{\"displayText\":\"6,000원\"}},{\"name\":\"합성케이크\",\"price\":{\"displayText\":\"7,000원\"}}]"})
    void anotherMenuAmountInsideTheSameQuoteCannotBeReassigned(String quote){
        for(boolean fromWeb:List.of(false,true))for(String wrong:List.of("합성라떼 7000","합성라떼 6000-7000")){
            var state=new NaverJointPracticalCompletion();
            var menus=List.of(fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote));
            var facts=new ArrayList<>(menus);if(!fromWeb)facts.add(fact("price",Field.PRICE,FieldStatus.PRESENT,wrong,"menu",quote));
            try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),facts,List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
            if(fromWeb)web(state,quote,null,List.of(webFact(Field.PRICE,wrong,state.menus().getFirst().ref(),quote)));
            assertThat(state.missing()).contains(Field.PRICE);assertThat(state.rejections()).containsKey(NaverJointPracticalCompletion.Rejection.PRICE_NOT_LINKED);
        }
    }
    @ParameterizedTest @ValueSource(strings={"합성라떼6000~7000","합성라떼 ₩6,000 - 7,000원"})
    void anActuallyQuotedPriceRangeRemainsUsable(String quote){
        var state=new NaverJointPracticalCompletion();
        try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),List.of(
            fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote),fact("price",Field.PRICE,FieldStatus.PRESENT,"합성라떼 6000~7000","menu",quote)),List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
        assertThat(state.missing()).doesNotContain(Field.PRICE);
    }

    @ParameterizedTest @ValueSource(strings={
        "[{\"price\":6000,\"name\":\"합성라떼\"},{\"price\":7000,\"name\":\"합성케이크\"}]",
        "[{\"id\":999,\"price\":{\"displayText\":\"6,000원\"},\"name\":\"합성라떼\"},{\"price\":7000,\"name\":\"합성케이크\"}]",
        "[{\"id\":999,\"name\":\"합성라떼\",\"price\":{\"displayText\":\"6,000원\"}},{\"name\":\"합성케이크\",\"price\":7000}]"})
    void completeJsonMenuItemKeepsTheCorrectAmountAcrossKeyOrder(String quote){
        for(boolean fromWeb:List.of(false,true))for(int amount:List.of(6000,7000)){
            var state=new NaverJointPracticalCompletion();var facts=new ArrayList<>(List.of(fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote)));
            if(!fromWeb)facts.add(fact("price",Field.PRICE,FieldStatus.PRESENT,"합성라떼 "+amount,"menu",quote));
            try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),facts,List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
            if(fromWeb)web(state,quote,null,List.of(webFact(Field.PRICE,"합성라떼 "+amount,state.menus().getFirst().ref(),quote)));
            assertThat(state.fields().get(Field.PRICE).status()).isEqualTo(amount==6000?FieldStatus.PRESENT:FieldStatus.UNKNOWN);
        }
    }

    @ParameterizedTest @ValueSource(strings={
        "[{\"id\":999,\"displayText\":\"6,000원\",\"name\":\"합성라떼\"},{\"displayText\":\"7,000원\",\"name\":\"합성케이크\"}]",
        "[{\"name\":\"합성라떼\",\"id\":999,\"displayText\":\"6,000원\"},{\"name\":\"합성케이크\",\"displayText\":\"7,000원\"}]",
        "[{\"id\":999,\"name\":\"합성라떼\"},{\"id\":7000,\"name\":\"합성케이크\"}]"})
    void normalizedFlatPriceKeysWorkAndMetadataAloneCannotSupplyAPrice(String quote){
        boolean hasPrice=quote.contains("displayText");
        for(boolean fromWeb:List.of(false,true))for(int amount:List.of(6000,7000,999)){
            var state=new NaverJointPracticalCompletion();var facts=new ArrayList<>(List.of(fact("menu",Field.MENU,FieldStatus.PRESENT,"합성라떼",null,quote)));
            if(!fromWeb)facts.add(fact("price",Field.PRICE,FieldStatus.PRESENT,"합성라떼 "+amount,"menu",quote));
            try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),facts,List.of()),evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
            if(fromWeb)web(state,quote,null,List.of(webFact(Field.PRICE,"합성라떼 "+amount,state.menus().getFirst().ref(),quote)));
            assertThat(state.fields().get(Field.PRICE).status()).isEqualTo(hasPrice&&amount==6000?FieldStatus.PRESENT:FieldStatus.UNKNOWN);
        }
    }


    private static NaverJointPracticalCompletion menuPrice(boolean fromWeb,String quote,List<String> names,String price) {
        var state=new NaverJointPracticalCompletion();var facts=new ArrayList<Fact>();
        for(int i=0;i<names.size();i++)facts.add(fact("menu"+i,Field.MENU,FieldStatus.PRESENT,names.get(i),null,quote));
        if(!fromWeb)facts.add(fact("price",Field.PRICE,FieldStatus.PRESENT,price,"menu0",quote));
        try(var evidence=evidence(quote)){state.naver(new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),facts,List.of()),
            evidence,NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true),NOW,false);}
        if(fromWeb)web(state,quote,null,List.of(webFact(Field.PRICE,price,state.menus().getFirst().ref(),quote)));
        return state;
    }
    @ParameterizedTest @ValueSource(strings={"합성라떼, 합성케이크7000","합성라떼; 합성케이크7000","합성라떼 | 합성케이크7000","합성라떼, 합성케이크7000~8000"})
    void anUnpricedMenuCannotBorrowTheNextClausePriceInNaverOrWeb(String quote) {
        for(boolean fromWeb:List.of(false,true)) {
            var state=menuPrice(fromWeb,quote,List.of("합성라떼"),quote.contains("~")?"합성라떼 7000~8000":"합성라떼 7000");
            assertThat(state.missing()).contains(Field.PRICE);
            assertThat(state.rejections()).containsKey(NaverJointPracticalCompletion.Rejection.PRICE_NOT_LINKED);
        }
    }
    @Test void theNextAdoptedMenuAlsoBoundsAnUnpricedMenuWithoutPunctuation() {
        for(boolean fromWeb:List.of(false,true)) {
            var state=menuPrice(fromWeb,"합성라떼 합성케이크7000",List.of("합성라떼","합성케이크"),"합성라떼 7000");
            assertThat(state.missing()).contains(Field.PRICE);
        }
    }
    @ParameterizedTest @ValueSource(strings={"합성라떼6000, 합성케이크7000","합성라떼6,000, 합성케이크7000","합성라떼6,000~7,000; 합성케이크8000"})
    void clauseBoundsKeepCompactThousandsAndRangePricesInNaverOrWeb(String quote) {
        for(boolean fromWeb:List.of(false,true)) {
            var state=menuPrice(fromWeb,quote,List.of("합성라떼","합성케이크"),quote.contains("~")?"합성라떼 6000~7000":"합성라떼 6000");
            assertThat(state.missing()).doesNotContain(Field.PRICE);
        }
    }
    @ParameterizedTest @ValueSource(strings={"[{\"name\":\"세트1\"},{\"name\":\"세트10\",\"price\":7000}]","세트1, 세트10 7000"})
    void aNumberedMenuCannotUseTheLongerNumberedMenuQuote(String quote) {
        for(boolean fromWeb:List.of(false,true))
            assertThat(menuPrice(fromWeb,quote,List.of("세트1"),"세트1 7000").missing()).contains(Field.PRICE);
    }
    @Test void aNumberedMenuCannotUseALongerNameInTheFactValueEither() {
        for(boolean fromWeb:List.of(false,true))
            assertThat(menuPrice(fromWeb,"세트10 7000",List.of("세트1"),"세트10 7000").missing()).contains(Field.PRICE);
    }
    @ParameterizedTest @ValueSource(strings={"세트1 7000","[{\"name\":\"세트1\",\"price\":7000},{\"name\":\"세트10\",\"price\":8000}]"})
    void theExactNumberedMenuRemainsUsableWithASeparatedPrice(String quote) {
        for(boolean fromWeb:List.of(false,true))
            assertThat(menuPrice(fromWeb,quote,List.of("세트1"),"세트1 7000").missing()).doesNotContain(Field.PRICE);
    }


    @ParameterizedTest @ValueSource(strings={"라떼 케이크7000","라떼 케이크 7000","라떼 케이크 가격7000"})
    void anUnadoptedUnpunctuatedMenuCannotSupplyTheOnlyAdoptedMenuPrice(String quote) {
        for(boolean fromWeb:List.of(false,true)) {
            var state=menuPrice(fromWeb,quote,List.of("라떼"),"라떼 7000");
            assertThat(state.missing()).contains(Field.PRICE);
            assertThat(state.rejections()).containsKey(NaverJointPracticalCompletion.Rejection.PRICE_NOT_LINKED);
        }
    }
    @ParameterizedTest @ValueSource(strings={"합성라떼 가격은 6000","합성라떼 금액: ₩6,000","합성라떼 단가6000","합성라떼 ₩6,000~7,000"})
    void anExplicitPlainPriceLinkPreservesLabelsCurrencyThousandsAndRanges(String quote) {
        for(boolean fromWeb:List.of(false,true))
            assertThat(menuPrice(fromWeb,quote,List.of("합성라떼"),quote.contains("~")?"합성라떼 6000~7000":"합성라떼 6000").missing()).doesNotContain(Field.PRICE);
    }
    @ParameterizedTest @ValueSource(strings={"시가","변동","무료","가격 문의"})
    void nonNumericExplicitPricesStayLinkedInBothNaverAndWeb(String term) {
        for(boolean fromWeb:List.of(false,true))
            assertThat(menuPrice(fromWeb,"합성라떼 "+term,List.of("합성라떼"),"합성라떼 "+term).missing()).doesNotContain(Field.PRICE);
    }
    @ParameterizedTest @ValueSource(strings={"합성라떼(ICE)","합성라떼 L"})
    void anExplicitAdoptedMenuOptionKeepsItsOwnPlainPrice(String name) {
        for(boolean fromWeb:List.of(false,true))
            assertThat(menuPrice(fromWeb,name+" 6000",List.of(name),name+" 6000").missing()).doesNotContain(Field.PRICE);
    }
}
