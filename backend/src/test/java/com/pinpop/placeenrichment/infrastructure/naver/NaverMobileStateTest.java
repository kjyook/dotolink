package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.infrastructure.naver.NaverJointAcquisitionTest.*;

/** Closed mobile data grammar, including rejection through the actual acquisition adapter. */
class NaverMobileStateTest {
    static final String PREFIX="var naver = typeof naver === 'object' ? naver : {};naver.place=naver.place||{};naver.place.salt=naver.place.salt||{};";
    static String primary(){String html=mobile("101","서울 예시로 7");return html.substring(html.indexOf(" = ")+3,html.indexOf(";</script>"));}
    static String envelope(String statements){return "<html><script>"+PREFIX+statements+"</script></html>";}
    static String assignment(){return "window.__APOLLO_STATE__="+primary()+";";}
    static NaverJointPlaceDecoder.Capture decode(String html){return NaverJointPlaceDecoder.read(html,TARGET,true,"101",FIELDS,NOW,URI.create("https://m.place.naver.com/restaurant/101/home"));}
    @Test void multipleKnownAuxiliariesAreCheckedButCannotSupplyFacts(){
        String html=envelope("window.__PLACE_STATE__={\"parking\":\"AUXILIARY_SENTINEL\"};window.__PROFILE_STATE__={};"+assignment()+"window.__LOCATION_STATE__={};naver.place.salt.config={};");
        try(var capture=decode(html)){
            assertThat(capture.selectedId()).isEqualTo("101");
            assertThat(capture.document().values().stream().map(v->v.json())).noneMatch(s->s.contains("AUXILIARY_SENTINEL"));
        }
    }
    @Test void unknownSuffixDynamicRhsAndDuplicateAssignmentsNeverLeavePartialAuthority()throws Exception{
        for(String body:List.of(assignment()+"run();",assignment()+"window.__LOCATION_STATE__=load();",assignment()+assignment(),
                "window.__PLACE_STATE__={};"+assignment()+"window.__PLACE_STATE__={};")){
            String html=envelope(body);assertThatThrownBy(()->decode(html)).isInstanceOf(RuntimeException.class);
            try(var server=new Server()){
                server.html("/naver",search());server.html("/restaurant/101/home",html);server.start();var reservation=new Reservation();
                try(var evidence=server.fixture.adapter.collect(TARGET,FIELDS,Duration.ofSeconds(5),reservation)){
                    assertThat(evidence.usable()).isTrue();assertThat(evidence.documents()).extracting(d->d.sourceId()).containsExactly("naver-search");
                    assertThat(evidence.mobileFailure()).isNotEqualTo(com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.Failure.NONE);
                }
                assertThat(server.gets).hasValue(2);assertThat(reservation.result.physicalGets()).isEqualTo(2);
            }
        }
    }
    @Test void depthBoundaryIncludesAuxiliaryObjects(){
        String accepted="{\"x\":".repeat(31)+"{}"+"}".repeat(31);
        try(var capture=decode(envelope(assignment()+"window.__PLACE_STATE__="+accepted+";"))){assertThat(capture.selectedId()).isEqualTo("101");}
        String rejected="{\"x\":".repeat(32)+"{}"+"}".repeat(32);
        assertThatThrownBy(()->decode(envelope(assignment()+"window.__PLACE_STATE__="+rejected+";"))).isInstanceOf(RuntimeException.class);
    }
    @Test void nodeBudgetIsCumulativeAcrossPrimaryAndAllAuxiliaries(){
        int remaining=20_000-NaverApolloState.literal(primary()).nodeCount();
        String exact="{\"items\":["+String.join(",",Collections.nCopies(remaining-2,"0"))+"]}";
        assertThat(NaverApolloState.literal(exact).nodeCount()).isEqualTo(remaining);
        try(var capture=decode(envelope("window.__PLACE_STATE__="+exact+";"+assignment()))){assertThat(capture.selectedId()).isEqualTo("101");}
        assertThatThrownBy(()->decode(envelope("window.__PLACE_STATE__="+exact+";"+assignment()+"window.__PROFILE_STATE__={};"))).isInstanceOf(RuntimeException.class);
    }
}
