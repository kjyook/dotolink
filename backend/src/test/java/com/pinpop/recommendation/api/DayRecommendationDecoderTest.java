package com.pinpop.recommendation.api;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.assertj.core.api.Assertions.*;

class DayRecommendationDecoderTest {
    private static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID(),SEARCH=UUID.randomUUID();
    private static final String PROOF="ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
    @Test void preferencesOnlyRequestsAndExplicitFollowupKeepDefaultsAndNeverReadOwnerFromInput(){
        var request=decode("{\"query\":\"\",\"scope\":\"MY_PLACES\"}");assertThat(request.owner()).isEqualTo(OWNER);assertThat(request.allowExternal()).isFalse();assertThat(request.intent()).isEqualTo("AUTO");
        assertThat(decode("{\"query\":\"일정\",\"scope\":\"ALL_PLACES\",\"intent\":\"DAY_ITINERARY\",\"plannedForDate\":\"2026-11-14\",\"startTime\":\"10:00\",\"endTime\":\"18:00\"}").intent()).isEqualTo("DAY_ITINERARY");
    }
    @Test void naverConfirmationsRequireTheirInventoryContextConsentAndMatchingEpoch(){
        String json="{\"query\":\"책방\",\"scope\":\"MY_PLACES\",\"allowExternal\":true,\"confirmedPlaces\":[{\"source\":\"NAVER\",\"searchContextId\":\""+SEARCH+"\",\"candidateId\":\"candidate-1\",\"identityChoice\":{\"kind\":\"NEW\"}}],\"confirmedSearchContexts\":[{\"searchId\":\""+SEARCH+"\",\"selectionProof\":\""+PROOF+"\",\"expiresAt\":\"2026-11-14T00:00:00Z\",\"dataEpoch\":\""+EPOCH+"\"}]}";
        assertThat(decode(json).confirmedPlaces()).hasSize(1);assertThatThrownBy(()->decode(json.replace("\"allowExternal\":true","\"allowExternal\":false"))).isInstanceOf(RecommendationDecoder.Invalid.class);
        assertThatThrownBy(()->decode(json.replace("\"searchId\":\""+SEARCH,"\"searchId\":\""+UUID.randomUUID()))).isInstanceOf(RecommendationDecoder.Invalid.class);
    }
    @Test void strictWireRejectsDuplicateMembersUnicodeUnknownFieldsInvalidTimesAndOversizedBodies(){
        for(var json:new String[]{"{\"query\":\"x\",\"scope\":\"MY_PLACES\",\"scope\":\"ALL_PLACES\"}","{\"query\":\"\\uD800\",\"scope\":\"MY_PLACES\"}","{\"query\":\"x\",\"scope\":\"MY_PLACES\",\"ownerId\":\"x\"}","{\"query\":\"x\",\"scope\":\"MY_PLACES\",\"startTime\":\"24:00\"}","{\"query\":\"x\",\"scope\":\"MY_PLACES\",\"confirmedPlaces\":null}"," ".repeat(131073)})assertThatThrownBy(()->decode(json)).isInstanceOf(RecommendationDecoder.Invalid.class);
        var invalid=request("{}");invalid.setContent(new byte[]{(byte)0xff});assertThatThrownBy(()->DayRecommendationDecoder.decode(invalid,OWNER,Long.MAX_VALUE)).isInstanceOf(RecommendationDecoder.Invalid.class);
    }
    private static com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.Request decode(String json){return DayRecommendationDecoder.decode(request(json),OWNER,Long.MAX_VALUE);}
    private static MockHttpServletRequest request(String json){var request=new MockHttpServletRequest("POST","/api/v2/recommendations");request.setContentType("application/json");request.setContent(json.getBytes(StandardCharsets.UTF_8));return request;}
}
