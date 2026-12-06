package com.pinpop.placeenrichment.application.service.mapfirst;

import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.application.service.mapfirst.NaverDirectEnrichmentServiceTest.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static org.assertj.core.api.Assertions.*;

/** Orchestration unit tests; actual model-adapter/DB/HTTP composition has separate integration tests. */
class NaverJointEnrichmentServiceTest {
    static final String INTRO="야외 좌석이 있고 반려동물은 야외석에서만 동반할 수 있어요.";
    static EnrichmentSourceProfile introProfile(Set<Capability> denied){
        var p=profile(Source.NAVER_PUBLIC_HTML,denied,Set.of("description","keywords"));var fields=new TreeSet<>(p.fieldAllowlist());fields.add("introduction");
        return new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),p.capabilities(),List.copyOf(fields),p.queryInputFieldAllowlist(),p.derivedOutputFieldAllowlist());
    }
    static NaverJointEvidence observed(Set<String> allowed){
        var values=new ArrayList<NaverJointEvidence.Value>();
        for(var field:List.of("menus","prices","parking","businessHours","introduction"))if(allowed.contains(field)){
            String text=field.equals("introduction")?INTRO:String.join("\n",VALUES.values());
            values.add(new NaverJointEvidence.Value(field,"/detail/"+field,field,tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(text),List.of(text)));
        }
        var doc=new NaverJointEvidence.Document("naver-mobile","https://m.place.naver.com","d".repeat(64),NOW,values);
        return new NaverJointEvidence("101",List.of(doc),observation(Set.of(),false),NaverPlaceObservation.Failure.NONE,NaverPlaceObservation.Failure.NONE);
    }
    static List<NaverJointModelOutput.Fact> facts(Set<Field> missing,boolean partialHours){
        var result=new ArrayList<NaverJointModelOutput.Fact>();for(var field:NaverPlaceObservation.FIELDS)if(!missing.contains(field))
            result.add(new NaverJointModelOutput.Fact(field.name(),field,partialHours&&field==Field.BUSINESS_HOURS?FieldStatus.PARTIAL:FieldStatus.PRESENT,VALUES.get(field),field==Field.PRICE?"MENU":null,
                List.of(new NaverJointModelOutput.Ref("naver-mobile",NeutralPracticalCompletion.fieldName(field),VALUES.get(field)))));
        return result;
    }
    static final class JointModel implements NaverJointModelPort {
        Set<Field> absent=Set.of();boolean partialHours,failDescription;int maps,webs,descriptions;NaverJointModelPort.WebInput webInput;
        NaverJointModelOutput.Relation relation=NaverJointModelOutput.Relation.TARGET;
        public NeutralEnrichmentModelPort.Prepared<NaverJointModelOutput> prepareNaver(NaverInput input){return prepared(()->{
            maps++;return new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),facts(absent,partialHours),List.of(),input.introductionAllowed()?List.of(new NaverJointModelOutput.IntroductionObservation("intro",NaverJointModelOutput.ObservationKind.VENUE_FACT,NaverJointModelOutput.ObservationTopic.AMENITY,INTRO,List.of(new NaverJointModelOutput.Ref("naver-mobile","introduction",INTRO)))):List.of());
        });}
        public NeutralEnrichmentModelPort.Prepared<NaverJointModelOutput> prepareWeb(WebInput input){webInput=input;return prepared(()->{
            webs++;var decisions=input.documents().stream().map(d->new NaverJointModelOutput.SourceDecision(d.sourceId(),relation,null,null)).toList();
            var result=new ArrayList<NaverJointModelOutput.Fact>();for(var field:input.missing()){
                String menu=field==Field.PRICE?(input.menus().isEmpty()?"MENU":input.menus().getFirst().ref()):null;
                result.add(new NaverJointModelOutput.Fact("web-"+field.name(),field,FieldStatus.PRESENT,VALUES.get(field),menu,List.of(new NaverJointModelOutput.Ref("web-0","body",VALUES.get(field)))));
            }
            return new NaverJointModelOutput(true,NaverPlaceObservation.MenuApplicability.UNKNOWN,List.of(),result,decisions);
        });}
        public NeutralEnrichmentModelPort.Prepared<List<NaverJointDescription.Sentence>> prepareDescription(NaverJointDescription.Allowed input){return prepared(()->{
            descriptions++;if(failDescription)throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT,false,false);
            var first=input.items().values().iterator().next();return List.of(new NaverJointDescription.Sentence(first.value(),List.of(first.id())));
        });}
        static <T> NeutralEnrichmentModelPort.Prepared<T> prepared(Supplier<T> value){return new NeutralEnrichmentModelPort.Prepared<>(){public int requestBytes(){return 100;}public T invoke(NeutralEnrichmentCallAccess.Reservation reservation){return value.get();}};}
    }
    static NaverJointEnrichmentService service(Access access,Web web,JointModel model){return new NaverJointEnrichmentService((t,f,b,r)->observed(f),web,model,new Model(),access);}
    @Test void partialNaverHoursAreLockedAndDoNotTriggerWebForMissingOptionalScheduleMetadata(){
        var access=new Access();var web=new Web(access);var model=new JointModel();model.partialHours=true;
        try(var result=service(access,web,model).enrich(TARGET)){
            assertThat(result.information().fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PARTIAL);
            assertThat(result.information().status()).isEqualTo(Status.PARTIAL);assertThat(web.searches).isZero();assertThat(model.maps).isOne();assertThat(model.webs).isZero();
        }
    }
    @Test void onlyMissingParkingUsesAddresslessReviewAndOneJointWebDecision(){
        var access=new Access();var web=new Web(access);var model=new JointModel();model.absent=Set.of(Field.PARKING);
        var d=web.source.document();web.source=new MapFirstSourceSelection.SearchSource(new SourceDocument(d.sourceId(),d.url(),TARGET.target().name(),"합성카페 주차 불가",null,0),MapFirstSourceSelection.PageKind.DETAIL,MapFirstSourceSelection.SourceTier.EDITORIAL,MapFirstSourceSelection.SourceCoverage.PARTIAL,MapFirstSourceSelection.ExplicitIdentity.none(),Map.of());
        try(var result=service(access,web,model).enrich(TARGET)){
            assertThat(web.mask).containsExactly(Field.PARKING);assertThat(model.webInput.missing()).containsExactly(Field.PARKING);
            assertThat(model.webs).isOne();assertThat(web.extracts).isOne();assertThat(result.information().status()).isEqualTo(Status.READY);
            assertThat(access.counts).doesNotContainKey(MODEL_SELECTION);assertThat(result.information().facts()).hasSize(4);
        }
    }
    @Test void adoptedMenuContextUsesSameWebCallAndRequiresBothCombinationGrants(){
        for(boolean denied:List.of(false,true)){
            var access=new Access();if(denied)access.profiles.put(Source.NAVER_PUBLIC_HTML,profile(Source.NAVER_PUBLIC_HTML,Set.of(Capability.COMBINE_SOURCES),Set.of("description","keywords")));
            var web=new Web(access);var model=new JointModel();model.absent=Set.of(Field.PRICE);
            try(var result=service(access,web,model).enrich(TARGET)){
                if(denied){assertThat(web.searches).isZero();assertThat(model.webs).isZero();assertThat(result.information().fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.UNKNOWN);}
                else{assertThat(model.webInput.menus()).singleElement().satisfies(menu->assertThat(menu.name()).isEqualTo(VALUES.get(Field.MENU)));assertThat(model.webs).isOne();assertThat(result.information().status()).isEqualTo(Status.READY);}
            }
        }
    }
    @Test void descriptionFailureIsIsolatedAndDoesNotAddSearchOrAnotherWriterCall(){
        for(boolean fail:List.of(false,true)){
            var access=new Access();access.profiles.put(Source.NAVER_PUBLIC_HTML,introProfile(Set.of()));var web=new Web(access);var model=new JointModel();model.failDescription=fail;
            try(var result=service(access,web,model).enrich(TARGET)){
                assertThat(result.information().status()).isEqualTo(Status.READY);assertThat(result.information().facts()).hasSize(4);assertThat(result.images().candidates()).hasSize(1);
                assertThat(web.searches).isZero();assertThat(model.maps).isOne();assertThat(model.descriptions).isOne();
                if(fail)assertThat(result.information().description()).isNull();else assertThat(result.information().description().text()).isEqualTo(INTRO);
                assertThat(access.counts).containsEntry(MODEL_MAP,1).containsEntry(MODEL_DESCRIPTION,1).doesNotContainKey(TAVILY_SEARCH);
            }
        }
    }
    @Test void otherBranchAndUnknownWebRelationshipsCannotPublishPracticalFacts(){
        for(var relation:List.of(NaverJointModelOutput.Relation.SAME_BRAND_OTHER_BRANCH,NaverJointModelOutput.Relation.UNKNOWN,NaverJointModelOutput.Relation.UNRELATED)){
            var access=new Access();var web=new Web(access);var model=new JointModel();model.absent=Set.of(Field.PARKING);model.relation=relation;
            try(var result=service(access,web,model).enrich(TARGET)){assertThat(result.information().fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.UNKNOWN);assertThat(result.information().facts()).hasSize(3);assertThat(model.webs).isOne();}
        }
    }
    @Test void parkingGapSelectsThreeParkingDocumentsBeforeUnneededMenuAndHoursCoverage(){
        var sources=new ArrayList<MapFirstSourceSelection.SearchSource>();
        for(int i=0;i<6;i++){
            String text=i<3?"주차 안내 "+i+" 샘플카페":i==3?"메뉴 소개":"운영시간 09:00-18:00 "+i;
            sources.add(new MapFirstSourceSelection.SearchSource(new SourceDocument("web-"+i,java.net.URI.create("https://source"+i+".example.org/post"),"샘플카페",text,null,i),
                MapFirstSourceSelection.PageKind.DETAIL,MapFirstSourceSelection.SourceTier.EDITORIAL,MapFirstSourceSelection.SourceCoverage.PARTIAL,MapFirstSourceSelection.ExplicitIdentity.none(),Map.of()));
        }
        var selected=new MapFirstSourceSelection.SourceSelector().selectForMissing(TARGET,sources,Set.of(Field.PARKING));
        assertThat(selected.selected()).extracting(s->s.document().sourceId()).containsExactly("web-0","web-1","web-2");
    }

}
