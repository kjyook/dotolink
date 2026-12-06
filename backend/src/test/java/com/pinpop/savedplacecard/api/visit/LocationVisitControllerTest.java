package com.pinpop.savedplacecard.api.visit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.visit.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class LocationVisitControllerTest {
    final UUID owner=UUID.randomUUID(),card=UUID.randomUUID();
    final LocationVisitUseCase service=mock(LocationVisitUseCase.class);
    final String valid="{\"completionMethod\":\"LOCATION\",\"location\":{\"latitude\":37,\"longitude\":127,\"accuracyMeters\":1,\"capturedAt\":\"2026-10-05T00:00:00.000Z\"}}";
    LocationVisitController controller(boolean ready){var beans=new DefaultListableBeanFactory();beans.registerSingleton("visit",service);return new LocationVisitController(beans.getBeanProvider(LocationVisitUseCase.class),new SavedPlaceVisitAvailability(){public boolean available(){return ready;}public ReadinessReason reason(){return ready?ReadinessReason.READY:ReadinessReason.DISABLED;}});}
    MockHttpServletRequest request(String body){var r=new MockHttpServletRequest("POST","/api/v2/saved-place-cards/"+card+"/visits");r.setContentType("application/json");r.addHeader("Idempotency-Key",UUID.randomUUID().toString());r.setContent(body.getBytes(StandardCharsets.UTF_8));return r;}
    UsernamePasswordAuthenticationToken auth(){return new UsernamePasswordAuthenticationToken(new VisitRequestPrincipal(owner),null,List.of());}
    @Test void staticInvalidBeforeReadinessIncludesImpossibleCalendarAndHugeExponent(){
        for(String body:List.of("{",valid.replace("2026-10-05","2026-13-01"),valid.replace("37,","91,"),valid.replace("37,","1e-1000000,"),valid.replace("LOCATION","USER_CONFIRMED"),valid.replace("\"latitude\":37","\"latitude\":37,\"latitude\":37"),valid+"{}")) {
            assertThat(controller(false).visit(card.toString(),request(body),auth()).getStatusCode().value()).as(body).isEqualTo(400);
        }assertThat(controller(false).visit(card.toString(),request(valid),auth()).getStatusCode().value()).isEqualTo(503);verifyNoInteractions(service);
    }
    @Test void mapsEveryLocationFailureIncludingInternalToItsClosedProblem(){
        for(var reason:List.of(SavedPlaceVisitMutationResult.Reason.INTERNAL,SavedPlaceVisitMutationResult.Reason.TEMPORARILY_UNAVAILABLE,SavedPlaceVisitMutationResult.Reason.NOT_FOUND,SavedPlaceVisitMutationResult.Reason.IDEMPOTENCY_CONFLICT,SavedPlaceVisitMutationResult.Reason.LOCATION_STALE,SavedPlaceVisitMutationResult.Reason.LOCATION_INACCURATE,SavedPlaceVisitMutationResult.Reason.OUTSIDE_RADIUS,SavedPlaceVisitMutationResult.Reason.ALREADY_RECORDED_TODAY,SavedPlaceVisitMutationResult.Reason.DESTINATION_UNAVAILABLE)) {
            when(service.visit(any())).thenReturn(new LocationVisitUseCase.Failed(reason));var response=controller(true).visit(card.toString(),request(valid),auth());
            var code=reason==SavedPlaceVisitMutationResult.Reason.INTERNAL?SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR:SavedPlaceVisitProblemCode.valueOf("VISIT_"+reason);
            assertThat(response.getStatusCode().value()).isEqualTo(code.status());assertThat(new String(response.getBody(),StandardCharsets.UTF_8)).contains(code.name());
        }
    }
    @Test void v2WireUsesTheFrozenRecordAndSixDigitUtcDayBoundary(){
        when(service.visit(any())).thenReturn(new LocationVisitUseCase.Recorded(new SavedPlaceVisitMutationResult.VisitRecorded(UUID.randomUUID(),2,Instant.parse("2026-10-05T14:59:59.123456Z"),null),LocalDate.parse("2026-10-05"),Instant.parse("2026-10-05T15:00:00Z")));
        var response=controller(true).visit(card.toString(),request(valid),auth());assertThat(response.getStatusCode().value()).isEqualTo(200);var root=SavedPlaceVisitJson.mapper().readTree(response.getBody());
        assertThat(root.get("schemaVersion").stringValue()).isEqualTo("pinpop-saved-place-visit-record.v2");assertThat(root.get("nextEligibleAt").stringValue()).isEqualTo("2026-10-05T15:00:00.000000Z");
    }
}
