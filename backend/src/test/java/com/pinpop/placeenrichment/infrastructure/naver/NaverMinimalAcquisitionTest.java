package com.pinpop.placeenrichment.infrastructure.naver;

import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import static com.pinpop.placeenrichment.infrastructure.naver.NaverJointAcquisitionTest.*;
import static org.assertj.core.api.Assertions.*;

/** Synthetic, mixed inline-script fixtures through the actual bounded transport. No paid provider. */
class NaverMinimalAcquisitionTest {
    static Set<String> rawFields(){var fields=new HashSet<>(FIELDS);fields.add("htmlDocument");return Set.copyOf(fields);}
    @Test void surroundingWidgetsDoNotRequireAWholeScriptGrammar()throws Exception{
        String mixed=search().replace("window.__APOLLO_STATE__", "widget.load({items:[1,{text:'not a marker'}]}); window.__APOLLO_STATE__")
            .replace(";</script>","; unrelated.finish({nested:[1,2]});</script>");
        try(var s=new Server()){
            s.html("/naver",mixed);s.html("/restaurant/101/home",mobile("101","서울 예시로 7"));s.start();
            try(var result=s.fixture.adapter.collect(TARGET,rawFields(),Duration.ofSeconds(5),new Reservation(),NaverParserVersion.V4)){
                assertThat(result.documents()).hasSize(2);assertThat(result.rawDocuments()).isEmpty();assertThat(result.selectedId()).isEqualTo("101");
            }assertThat(s.gets).hasValue(2);
        }
    }
    @Test void oneMalformedGraphOrOperationCannotDiscardAnotherProjectionOrItsMobileId()throws Exception{
        for(boolean granted:List.of(false,true))for(boolean separateGraph:List.of(false,true)){
            String good=search();String bad="<script>naver.search.ext.loc.salt.__APOLLO_STATE__={\"ROOT_QUERY\":{\"placeList\":{\"businesses\":7}}};</script>";
            String mixed=separateGraph?good.replace("</html>",bad+"</html>"):good.replace("\"ROOT_QUERY\":{","\"ROOT_QUERY\":{\"placeList\":{\"businesses\":7},");
            try(var server=new Server()){
                server.html("/naver",mixed);server.html("/restaurant/101/home",mobile("101","서울 예시로 7"));server.start();
                try(var result=server.fixture.adapter.collect(TARGET,granted?rawFields():FIELDS,Duration.ofSeconds(5),new Reservation(),NaverParserVersion.V4)){
                    assertThat(result.selectedId()).isEqualTo("101");assertThat(result.documents()).hasSize(2);
                    assertThat(result.documents().stream().filter(d->d.sourceId().equals("naver-search")).flatMap(d->d.values().stream())).anyMatch(v->v.field().equals("menus"));
                    assertThat(result.rawDocuments()).hasSize(granted?1:0);
                }
                assertThat(server.gets).hasValue(2);
            }
        }
    }
    @Test void unsupportedMobileUsesSameReceivedBodyAndKeepsTheSearchProjection()throws Exception{
        String raw="<script>window.__APOLLO_STATE__ = loadPlace({menus:['라떼6000']});</script>";
        NaverJointEvidence.RawDocument retained;
        try(var s=new Server()){
            s.html("/naver",search());s.html("/restaurant/101/home",raw);s.start();var reservation=new Reservation();
            try(var result=s.fixture.adapter.collect(TARGET,rawFields(),Duration.ofSeconds(5),reservation,NaverParserVersion.V4)){
                assertThat(result.documents()).extracting(NaverJointEvidence.Document::sourceId).containsExactly("naver-search");
                assertThat(result.rawDocuments()).hasSize(1);retained=result.rawDocuments().getFirst();assertThat(retained.html()).isEqualTo(raw);
                assertThat(result.parserReasons()).containsEntry("naver-mobile",NaverJointEvidence.ParserReason.UNSUPPORTED_SCRIPT);
            }assertThat(retained.html()).isNull();assertThat(s.gets).hasValue(2);assertThat(reservation.result.physicalGets()).isEqualTo(2);
        }
    }
    @Test void blankMobileBodyIsPageLocalAndKeepsTheSearchProjection()throws Exception{
        for(String blank:List.of(""," \r\n\t "))try(var server=new Server()){
            server.html("/naver",search());server.html("/restaurant/101/home",blank);server.start();var reservation=new Reservation();
            try(var result=server.fixture.adapter.collect(TARGET,rawFields(),Duration.ofSeconds(5),reservation,NaverParserVersion.V4)){
                assertThat(result.usable()).isTrue();assertThat(result.selectedId()).isEqualTo("101");
                assertThat(result.documents()).extracting(NaverJointEvidence.Document::sourceId).containsExactly("naver-search");
                assertThat(result.rawDocuments()).isEmpty();assertThat(result.mobileFailure()).isEqualTo(NaverPlaceObservation.Failure.INVALID_RESPONSE);
                assertThat(result.parserReasons()).containsEntry("naver-mobile",NaverJointEvidence.ParserReason.PRIMARY_NOT_FOUND);
            }
            assertThat(server.gets).hasValue(2);assertThat(reservation.result.physicalGets()).isEqualTo(2);
        }
    }
    @Test void blankSearchBodyCannotCreateRawInputOrDispatchMobile()throws Exception{
        for(String blank:List.of(""," \r\n\t "))try(var server=new Server()){
            server.html("/naver",blank);server.start();var reservation=new Reservation();
            try(var result=server.fixture.adapter.collect(TARGET,rawFields(),Duration.ofSeconds(5),reservation,NaverParserVersion.V4)){
                assertThat(result.usable()).isFalse();assertThat(result.failure()).isEqualTo(NaverPlaceObservation.Failure.INVALID_RESPONSE);
                assertThat(result.selectedId()).isNull();assertThat(result.documents()).isEmpty();assertThat(result.rawDocuments()).isEmpty();
                assertThat(result.parserReasons()).containsEntry("naver-search",NaverJointEvidence.ParserReason.PRIMARY_NOT_FOUND);
            }
            assertThat(server.gets).hasValue(1);assertThat(reservation.result.physicalGets()).isEqualTo(1);
        }
    }
    @Test void searchWithoutAnObservedIdDoesNotTryMobileAndRawNeedsAnExplicitGrant()throws Exception{
        for(boolean granted:List.of(false,true))try(var s=new Server()){
            s.html("/naver","<html><p>합성카페 예시로 7 라떼6000</p></html>");s.start();
            try(var result=s.fixture.adapter.collect(TARGET,granted?rawFields():FIELDS,Duration.ofSeconds(5),new Reservation(),NaverParserVersion.V4)){
                assertThat(result.selectedId()).isNull();assertThat(result.documents()).isEmpty();assertThat(result.rawDocuments()).hasSize(granted?1:0);
                assertThat(result.usable()).isEqualTo(granted);
            }assertThat(s.gets).hasValue(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"ID","CORE","BLOCKED"})
    void rawCannotBypassActualMobileConflictsOrChallenges(String failure)throws Exception{
        try(var s=new Server()){
            s.html("/naver",search());s.html("/restaurant/101/home",failure.equals("BLOCKED")?"<html><div id='captcha'>challenge</div></html>":mobile(failure.equals("ID")?"202":"101",failure.equals("CORE")?"서울 예시로 8":"서울 예시로 7"));s.start();
            try(var result=s.fixture.adapter.collect(TARGET,rawFields(),Duration.ofSeconds(5),new Reservation(),NaverParserVersion.V4)){
                assertThat(result.documents()).hasSize(1);assertThat(result.rawDocuments()).isEmpty();assertThat(result.mobileFailure()).isNotEqualTo(NaverPlaceObservation.Failure.NONE);
            }
        }
    }
    @Test void examplesInsideCommentsStringsOrFunctionsAreNotPrimaryData(){
        var result=NaverMinimalState.read("<script>// window.__APOLLO_STATE__={};\nvar s='window.__APOLLO_STATE__={}'; function sample(){window.__APOLLO_STATE__={};}</script>",false);
        assertThat(result.states()).isEmpty();
    }
    @Test void ambiguousOrDuplicatePrimaryWritesLeaveAnotherSafeScriptAvailable(){
        for(String bad:List.of("window.__APOLLO_STATE__=load();","window.__APOLLO_STATE__={}; window.__APOLLO_STATE__={};","const x=`template`; window.__APOLLO_STATE__={};")){
            var result=NaverMinimalState.read("<script>"+bad+"</script><script>var __NEXT_DATA__={\"safe\":true};</script>",false);
            assertThat(result.incomplete()).isTrue();assertThat(result.states()).noneMatch(n->n.toString().equals("{}"));
        }
    }
    @Test void aNewlineDoesNotTerminateAContinuedDynamicAssignment(){
        for(String suffix:List.of(".value=load();", "[\"safe\"]=load();", "();", "+ transform();", "- 1;", "* 2;", "? first : second;", ",other=load();", "in other;", "instanceof Type;", "`template`;", "/ ambiguous/;", "/* comment */ .value=load();")){
            var result=NaverMinimalState.read("<script>window.__APOLLO_STATE__={\"x\":1}\n"+suffix+"</script><script>APOLLO_STATE__={\"safe\":true};</script>",false);
            assertThat(result.incomplete()).as(suffix).isTrue();assertThat(result.reason()).isEqualTo(NaverJointEvidence.ParserReason.UNSUPPORTED_SCRIPT);
            assertThat(result.states()).as(suffix).hasSize(1);
        }
        for(String suffix:List.of("", ";", "\nlet widget={};", "\nunrelated.finish();", "\n/* comment */ ; unrelated.finish();")){
            var result=NaverMinimalState.read("<script>window.__APOLLO_STATE__={\"x\":1}"+suffix+"</script>",false);
            assertThat(result.incomplete()).as(suffix).isFalse();assertThat(result.states()).hasSize(1);
        }
    }


    @Test void v5ProjectsGuideFromTheSameSuccessfulMobileResponseOnlyWithHtmlModelPermission()throws Exception{
        String body=NaverReviewMaterialTest.html(Map.of("introduction","야외석 반려견 동반 가능","visitorReviews",List.of(Map.of("body","평일에는 조용했어요"))),Map.of());
        for(boolean granted:List.of(false,true))try(var server=new Server()){
            server.html("/naver",search());server.html("/restaurant/101/home",body);server.start();var reservation=new Reservation();
            NaverJointEvidence result=server.fixture.adapter.collect(TARGET,granted?rawFields():FIELDS,Duration.ofSeconds(5),reservation,NaverParserVersion.V5);
            try(result){
                assertThat(result.documents()).hasSize(2);assertThat(result.rawDocuments()).isEmpty();
                var material=result.documents().getFirst().reviewMaterial();
                if(granted){assertThat(material.mobilePlaceBody()).contains("야외석 반려견 동반 가능");assertThat(material.visitorReviews()).hasSize(1);}
                else {assertThat(material.present()).isFalse();assertThat(material.mobilePlaceBody()).isNull();}
                assertThat(result.parserReasons()).containsEntry("naver-mobile",NaverJointEvidence.ParserReason.PROJECTED);
            }
            assertThat(result.documents()).isEmpty();assertThat(server.gets).hasValue(2);assertThat(reservation.result.physicalGets()).isEqualTo(2);
        }
    }
}
