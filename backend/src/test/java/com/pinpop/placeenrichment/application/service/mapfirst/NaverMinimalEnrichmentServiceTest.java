package com.pinpop.placeenrichment.application.service.mapfirst;

import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.application.service.mapfirst.NaverDirectEnrichmentServiceTest.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static org.assertj.core.api.Assertions.*;

/** Group reconciliation through the application service; provider/DB composition is tested separately. */
class NaverMinimalEnrichmentServiceTest {
    static EnrichmentSourceProfile profileWithIntroduction(Source source){
        var p=profile(source,Set.of(),Set.of("description","keywords"));var fields=new TreeSet<>(p.fieldAllowlist());fields.add("introduction");
        return new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),p.capabilities(),List.copyOf(fields),p.queryInputFieldAllowlist(),p.derivedOutputFieldAllowlist());
    }
    static final class Sources implements NeutralWebSourcePort {
        final Access access;int searches,extracts; Runnable onSearch = () -> {};
        final List<SearchSource> sources=new ArrayList<>();
        Sources(Access access){this.access=access;for(int i=0;i<2;i++)sources.add(new SearchSource(
            new SourceDocument("web-"+i,URI.create("https://source"+i+".example.org/post"),TARGET.target().name(),TARGET.target().roadAddress()+" 메뉴 가격 주차 안내 "+i,null,i),
            PageKind.DETAIL,SourceTier.EDITORIAL,SourceCoverage.PARTIAL,ExplicitIdentity.none(),Map.of()));}
        Map<String,Stamp> stamps(List<SearchSource> selected){var result=new LinkedHashMap<String,Stamp>();for(var s:selected)result.put(s.document().sourceId(),new Stamp(RetrievalMethod.TAVILY_EXTRACT,"https://"+s.document().url().getHost(),"c".repeat(64),NOW,null));return result;}
        public Bundle search(TargetProfile target,Set<Field> missing,NeutralEnrichmentDispatch auth){
            searches++;onSearch.run();try(var reservation=access.reserve(auth)){reservation.beforeDispatch();}
            return new Bundle(new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_SUCCEEDED,sources,null,2),List.of(),List.of(),stamps(sources));
        }
        public Bundle acquire(TargetProfile target,List<SearchSource> selected,NeutralEnrichmentDispatch auth){
            extracts++;try(var reservation=access.reserve(auth)){reservation.beforeDispatch();}
            assertThat(selected).hasSize(2);return new Bundle(null,selected.stream().map(MapFirstEvidenceSet::snippet).toList(),List.of(),stamps(selected));
        }
        public void close(){}
    }
    static final class Model implements NaverMinimalModelPort {
        final boolean excludeFirst;final String exclusion;String secondFailure;Runnable descriptionAction=()->{};
        final List<String> groups=new ArrayList<>();NaverJointDescription.Allowed description;
        Model(boolean excludeFirst,String exclusion){this.excludeFirst=excludeFirst;this.exclusion=exclusion;}
        public NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareNaver(NaverInput input){return NaverJointEnrichmentServiceTest.JointModel.prepared(()->new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,
            List.of(new NaverMinimalModelOutput.Fact(Field.BUSINESS_HOURS,FieldStatus.PRESENT,"네이버 운영시간",List.of("naver-mobile"))),List.of(),List.of(),List.of(),Map.of()));}
        public NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareWeb(NaverJointModelPort.WebInput input){return NaverJointEnrichmentServiceTest.JointModel.prepared(()->{
            groups.add(input.group());if(input.group().equals("PRIMARY"))throw new NeutralEnrichmentModelPort.OutputLimit();
            boolean first=input.group().equals("MENU_PRICES");
            if(!first&&secondFailure!=null){
                if(secondFailure.equals("PROVIDER"))throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT,false,false);
                throw new NeutralEnrichmentCallAccess.Stopped(Reason.CAPABILITY_EXPIRED,secondFailure.equals("HARD"));
            }
            boolean reject=first==excludeFirst;
            var relation=reject&&!exclusion.equals("CORE")?NaverJointModelOutput.Relation.valueOf(exclusion):NaverJointModelOutput.Relation.TARGET;
            var decisions=List.of(new NaverMinimalModelOutput.SourceDecision("web-0",relation,reject&&exclusion.equals("CORE")?"서울 성동구 예시로 999":null,null),
                new NaverMinimalModelOutput.SourceDecision("web-1",NaverJointModelOutput.Relation.TARGET,null,null));
            var facts=new ArrayList<NaverMinimalModelOutput.Fact>();
            for(var field:input.missing()){
                facts.add(new NaverMinimalModelOutput.Fact(field,FieldStatus.PRESENT,"제외 출처 "+field,List.of("web-0")));
                facts.add(new NaverMinimalModelOutput.Fact(field,FieldStatus.PRESENT,"유효 출처 "+field,List.of("web-0","web-1")));
            }
            facts.add(new NaverMinimalModelOutput.Fact(Field.BUSINESS_HOURS,FieldStatus.PRESENT,"웹이 바꾸려는 시간",List.of("web-1")));
            var observations=List.of(new NaverMinimalModelOutput.Observation(NaverJointModelOutput.ObservationKind.VENUE_FACT,NaverJointModelOutput.ObservationTopic.AMENITY,"제외 출처 소개",List.of("web-0")),
                new NaverMinimalModelOutput.Observation(NaverJointModelOutput.ObservationKind.VENUE_FACT,NaverJointModelOutput.ObservationTopic.SEATING,"유효 출처 야외석",List.of("web-0","web-1")));
            return new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,facts,decisions,observations,List.of(),Map.of());
        });}
        public NeutralEnrichmentModelPort.Prepared<List<NaverJointDescription.Sentence>> prepareDescription(NaverJointDescription.Allowed input){description=input;return NaverJointEnrichmentServiceTest.JointModel.prepared(()->{descriptionAction.run();return List.of();});}
    }
    static NaverMinimalEnrichmentService service(Access access,Sources web,Model model){
        for(var source:Source.values())access.profiles.put(source,profileWithIntroduction(source));
        DirectPlaceEvidencePort direct=new DirectPlaceEvidencePort(){
            public NaverJointEvidence collect(TargetProfile target,Set<String> fields,java.time.Duration remaining,NeutralEnrichmentCallAccess.Reservation reservation){return NaverJointEnrichmentServiceTest.observed(fields);}
            public NaverJointEvidence collect(TargetProfile target,Set<String> fields,java.time.Duration remaining,NeutralEnrichmentCallAccess.Reservation reservation,NaverParserVersion version){assertThat(version).isEqualTo(NaverParserVersion.V4);return collect(target,fields,remaining,reservation);}
        };
        return new NaverMinimalEnrichmentService(direct,web,model,access);
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void progressiveOrderingPublishesNaverBeforeWebAndHandsOffPhotosBeforeDescription(boolean useWeb) {
        var access = new Access();
        var web = new Sources(access);
        var model = new Model(false, "UNRELATED");
        var order = new ArrayList<String>();
        var original = observation(Set.of(), false);
        var photos = new NaverPlaceObservation(original.layout(), original.parseStatus(), original.failure(), List.of(),
            original.fields(), original.menuApplicability(), List.of(), original.photos(), List.of(), NOW,
            "d".repeat(64), "https://m.place.naver.com");
        var direct = new DirectPlaceEvidencePort() {
            public NaverJointEvidence collect(TargetProfile target, Set<String> fields,
                    java.time.Duration remaining, NeutralEnrichmentCallAccess.Reservation reservation) {
                var parsed = NaverJointEnrichmentServiceTest.observed(fields);
                return new NaverJointEvidence("101", parsed.documents(), photos, parsed.failure(), parsed.mobileFailure());
            }
            @Override
            public NaverJointEvidence collect(TargetProfile target, Set<String> fields, java.time.Duration remaining,
                    NeutralEnrichmentCallAccess.Reservation reservation, NaverParserVersion version) {
                assertThat(version).isEqualTo(NaverParserVersion.V4);
                return collect(target, fields, remaining, reservation);
            }
            public List<NaverPlaceObservation> photos(NaverJointEvidence evidence, TargetProfile target) {
                order.add("collect-candidates");
                return evidence.photoSources();
            }
        };
        for (var source : Source.values()) access.profiles.put(source, profileWithIntroduction(source));
        var naverRows = new ArrayList<NaverMinimalModelOutput.Fact>();
        for (Field field : useWeb ? Set.of(Field.BUSINESS_HOURS) : NaverPlaceObservation.FIELDS) {
            naverRows.add(new NaverMinimalModelOutput.Fact(field, FieldStatus.PRESENT, VALUES.get(field), List.of("naver-mobile")));
        }
        var naverSource = new NaverMinimalModelOutput.SourceDecision("naver-mobile", NaverJointModelOutput.Relation.TARGET,
            TARGET.target().roadAddress(), "101");
        var naverObservation = new NaverMinimalModelOutput.Observation(NaverJointModelOutput.ObservationKind.VENUE_FACT,
            NaverJointModelOutput.ObservationTopic.SEATING, "야외석", List.of("naver-mobile"));
        var testModel = new NaverMinimalModelPort() {
            public NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareNaver(NaverInput input) {
                return NaverJointEnrichmentServiceTest.JointModel.prepared(() -> {
                    order.add("naver-model");
                    return new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD, naverRows,
                        List.of(naverSource), List.of(naverObservation), List.of(), Map.of());
                });
            }
            public NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareWeb(NaverJointModelPort.WebInput input) {
                return model.prepareWeb(input);
            }
            public NeutralEnrichmentModelPort.Prepared<List<NaverJointDescription.Sentence>> prepareDescription(
                    NaverJointDescription.Allowed input) {
                return model.prepareDescription(input);
            }
        };
        web.onSearch = () -> order.add("web-search");
        model.descriptionAction = () -> order.add("description-model");
        var progress = new NeutralEnrichmentExecutionPort.Progress() {
            public void textReady(NeutralEnrichmentExecutionPort.TextStage stage, NeutralEnrichmentResult result,
                    Map<Source, Set<String>> descriptionFields) {
                order.add(stage.name());
                assertThat(result.facts()).extracting(MapFirstSnapshot.Fact::value).contains(VALUES.get(Field.BUSINESS_HOURS));
            }
            public void photosReady(NaverDirectImageCandidates.Selection selection) {
                try (selection) {
                    assertThat(selection.candidates()).extracting(NaverDirectImageCandidates.Candidate::url)
                        .containsExactly(URI.create("https://images.example.org/photo.jpg"));
                    order.add("photos");
                }
            }
        };
        try (var result = new NaverMinimalEnrichmentService(direct, web, testModel, access).enrich(TARGET, progress)) {
            assertThat(result.images().candidates()).isEmpty();
            assertThat(result.information().facts()).hasSize(4);
        }
        if (useWeb) {
            assertThat(order).containsExactly("collect-candidates", "naver-model", "NAVER", "web-search",
                "WEB", "photos", "description-model");
        } else {
            assertThat(order).containsExactly("collect-candidates", "naver-model", "NAVER", "photos", "description-model");
        }
    }

    @ParameterizedTest @ValueSource(strings={"DEADLINE","BUDGET","MODEL","HARD"})
    void sharedPhotoFreezeSurvivesOptionalSoftFailureButHardStopDiscardsIt(String mode){
        var access=new Access();access.reliablePhotos=true;var web=new Sources(access);var model=new Model(false,"UNRELATED");
        model.descriptionAction=()->{if(mode.equals("MODEL"))throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT,false,false);access.stopReason=mode.equals("BUDGET")?Reason.BUDGET_EXHAUSTED:mode.equals("HARD")?Reason.CAPABILITY_EXPIRED:Reason.DEADLINE;access.hardStop=mode.equals("HARD");};
        List<NaverDirectImageCandidates.Candidate> held;
        try(var result=service(access,web,model).enrich(TARGET)){
            assertThat(model.description).isNotNull();held=result.images().candidates();
            if(mode.equals("HARD")){assertThat(result.information().status()).isEqualTo(Status.SKIPPED);assertThat(held).isEmpty();assertThat(result.information().facts()).isEmpty();}
            else {assertThat(result.information().facts()).isNotEmpty();assertThat(held).hasSize(1);assertThat(held.getFirst().url()).hasToString("https://images.example.org/photo.jpg");}
        }
        assertThat(held).allSatisfy(photo->{assertThat(photo.url()).isNull();assertThat(photo.variants()).isEmpty();});
    }
    @ParameterizedTest @CsvSource({"false,UNRELATED","true,UNRELATED","false,SAME_BRAND_OTHER_BRANCH","true,SAME_BRAND_OTHER_BRANCH","false,CORE","true,CORE"})
    void exclusionsApplyAcrossBothGroupsWithoutDiscardingGoodRefsOrNaverLocks(boolean excludeFirst,String exclusion){
        var access=new Access();var web=new Sources(access);var model=new Model(excludeFirst,exclusion);
        try(var result=service(access,web,model).enrich(TARGET)){
            assertThat(result.information().facts()).extracting(MapFirstSnapshot.Fact::value).containsExactlyInAnyOrder("네이버 운영시간","유효 출처 MENU","유효 출처 PRICE","유효 출처 PARKING");
            assertThat(result.information().citations()).noneMatch(c->c.sourceOrigin().equals("https://source0.example.org"));
            assertThat(model.description).isNotNull();assertThat(model.description.items().values()).extracting(NaverJointIntroduction.Material::value).containsExactly("유효 출처 야외석");
            assertThat(model.groups).containsExactly("PRIMARY","MENU_PRICES","PARKING_HOURS");
            assertThat(access.counts).containsEntry(MODEL_MAP,1).containsEntry(MODEL_WEB,3).doesNotContainKey(MODEL_SELECTION);
            assertThat(web.searches).isOne();assertThat(web.extracts).isOne();
        }
    }
    @ParameterizedTest @ValueSource(strings={"PROVIDER","SOFT"})
    void aSecondGroupSoftFailureRetainsTheFirstSuccessfulReply(String failure){
        var access=new Access();var web=new Sources(access);var model=new Model(false,"UNRELATED");model.secondFailure=failure;
        try(var result=service(access,web,model).enrich(TARGET)){
            assertThat(result.information().facts()).extracting(MapFirstSnapshot.Fact::value).contains("네이버 운영시간","제외 출처 MENU","유효 출처 PRICE");
            assertThat(result.information().fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.UNKNOWN);
            assertThat(model.groups).containsExactly("PRIMARY","MENU_PRICES","PARKING_HOURS");
        }
    }
    @Test void aHardStopStillPreventsPublication(){
        var access=new Access();var web=new Sources(access);var model=new Model(false,"UNRELATED");model.secondFailure="HARD";
        try(var result=service(access,web,model).enrich(TARGET)){
            assertThat(result.information().status()).isEqualTo(Status.SKIPPED);assertThat(result.information().facts()).isEmpty();
            assertThat(model.groups).containsExactly("PRIMARY","MENU_PRICES","PARKING_HOURS");
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void finalCountsDistinguishKeywordOnlyStateContractFromParsingFailure(boolean hasPractical){
        var base=new Access();base.profiles.remove(Source.TAVILY_WEB);
        base.profiles.put(Source.NAVER_PUBLIC_HTML,profile(Source.NAVER_PUBLIC_HTML,Set.of(),Set.of("keywords")));
        var counts=new LinkedHashMap<NaverMinimalModelOutput.Event,Integer>();
        var observer=new NeutralEnrichmentObserver(){public void minimalEvent(NaverMinimalModelOutput.Event event,int count){counts.merge(event,count,Integer::sum);}};
        var access=org.mockito.Mockito.mock(NeutralEnrichmentCallAccess.class,org.mockito.AdditionalAnswers.delegatesTo(base));
        org.mockito.Mockito.doReturn(NeutralEnrichmentObserver.safe(observer)).when(access).observer();
        var direct=org.mockito.Mockito.mock(DirectPlaceEvidencePort.class);
        org.mockito.Mockito.when(direct.collect(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anySet(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(NaverParserVersion.V5)))
            .thenAnswer(invocation->NaverJointEnrichmentServiceTest.observed(invocation.getArgument(1)));
        var model=org.mockito.Mockito.mock(NaverMinimalModelPort.class);var rows=new ArrayList<NaverMinimalModelOutput.Fact>();
        for(int i=0;i<3;i++)rows.add(new NaverMinimalModelOutput.Fact(Field.FEATURE_REVIEW,FieldStatus.PRESENT,"방문 특징"+i,List.of("naver-mobile")));
        if(hasPractical)rows.add(new NaverMinimalModelOutput.Fact(Field.PARKING,FieldStatus.PRESENT,"주차 불가",List.of("naver-mobile")));
        org.mockito.Mockito.when(model.prepareNaver(org.mockito.ArgumentMatchers.any())).thenReturn(NaverJointEnrichmentServiceTest.JointModel.prepared(()->new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.UNKNOWN,rows,List.of(),List.of(),List.of(),Map.of())));
        var web=org.mockito.Mockito.mock(NeutralWebSourcePort.class);
        try(var result=new NaverMinimalEnrichmentService(direct,web,model,access,NaverParserVersion.V5).enrich(TARGET)){
            assertThat(result.information().keywords()).hasSize(hasPractical?3:0);
            assertThat(counts).containsEntry(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_ADOPTED_COUNT,Field.FEATURE_REVIEW),3)
                .containsEntry(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_COUNT,null),hasPractical?3:0);
            var lost=new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_NO_PRACTICAL,Field.FEATURE_REVIEW);
            if(hasPractical)assertThat(counts).doesNotContainKey(lost);else assertThat(counts).containsEntry(lost,3);
        }
        assertThat(base.counts).containsEntry(MODEL_MAP,1).doesNotContainKey(MODEL_WEB).doesNotContainKey(TAVILY_SEARCH);
        org.mockito.Mockito.verify(model,org.mockito.Mockito.times(1)).prepareNaver(org.mockito.ArgumentMatchers.any());
    }

    @Test void webSourceReconciliationRetainsExplicitSummaryBindingsAndNaverPriority(){
        var access=new Access();for(var source:Source.values())access.profiles.put(source,profileWithIntroduction(source));
        var direct=org.mockito.Mockito.mock(DirectPlaceEvidencePort.class);
        org.mockito.Mockito.when(direct.collect(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anySet(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(NaverParserVersion.V5)))
            .thenAnswer(invocation->NaverJointEnrichmentServiceTest.observed(invocation.getArgument(1)));
        var model=org.mockito.Mockito.mock(NaverMinimalModelPort.class);var rows=new ArrayList<NaverMinimalModelOutput.Fact>();
        for(var field:List.of(Field.MENU,Field.PRICE,Field.BUSINESS_HOURS))rows.add(new NaverMinimalModelOutput.Fact(field,FieldStatus.PRESENT,"네이버 "+field,List.of("naver-mobile")));
        org.mockito.Mockito.when(model.prepareNaver(org.mockito.ArgumentMatchers.any())).thenReturn(NaverJointEnrichmentServiceTest.JointModel.prepared(()->new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,rows,List.of(),List.of(),List.of(),Map.of(),Map.of(Field.PRICE,"네이버 가격"))));
        org.mockito.Mockito.when(model.prepareWeb(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation->{
            var input=(NaverJointModelPort.WebInput)invocation.getArgument(0);assertThat(input.missing()).containsExactly(Field.PARKING);
            return NaverJointEnrichmentServiceTest.JointModel.prepared(()->new NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability.FOOD,
                List.of(new NaverMinimalModelOutput.Fact(Field.PARKING,FieldStatus.PRESENT,"유효 주차 안내",List.of("web-1"))),
                List.of(new NaverMinimalModelOutput.SourceDecision("web-0",NaverJointModelOutput.Relation.UNRELATED,null,null)),List.of(),List.of(),Map.of(),
                Map.of(Field.PARKING,"제외 출처의 주차 요약",Field.PRICE,"웹 가격"),Map.of(Field.PARKING,List.of("web-0"))));
        });
        var web=new Sources(access);
        try(var run=new NaverMinimalEnrichmentService(direct,web,model,access,NaverParserVersion.V5).enrich(TARGET)){
            assertThat(run.information().facts()).extracting(MapFirstSnapshot.Fact::value).contains("유효 주차 안내");
            assertThat(run.information().fieldSummaries()).containsOnlyKeys(Field.PRICE);
            assertThat(run.information().fieldSummaries().get(Field.PRICE).text()).isEqualTo("네이버 가격");
        }
        assertThat(web.searches).isOne();assertThat(web.extracts).isOne();
        assertThat(access.counts).containsEntry(MODEL_MAP,1).containsEntry(MODEL_WEB,1).doesNotContainKey(MODEL_SELECTION);
    }

}
