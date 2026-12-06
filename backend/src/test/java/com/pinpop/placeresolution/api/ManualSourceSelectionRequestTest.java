package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.pinpop.placeresolution.application.port.in.*;

class ManualSourceSelectionRequestTest {
    @Test void proofProblemsSeparateTypedUserRejectionFromServerCapacity() {
        for (boolean capacity : new boolean[]{false, true}) {
            var controller = new PlaceSelectionProofController(null, owner -> {
                throw new PlaceSelectionProofAdmission.Rejected(capacity);
            }, null, null);
            org.springframework.http.ResponseEntity<?> response = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                controller, "process", new org.springframework.mock.web.MockHttpServletRequest(), UUID.randomUUID(), Long.MAX_VALUE,
                new java.util.concurrent.atomic.AtomicBoolean());
            assertThat(response.getStatusCode().value()).isEqualTo(capacity ? 503 : 429);
            assertThat(((HttpOutcome) response).httpOutcome()).isEqualTo(capacity ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);
        }
    }
    @Test void acceptsOnlyCompleteManualContextAndLegacyTwoKeySelection() throws Exception {
        var controller=new PlaceSelectionProofController(null,null,raw->new ValidatePlaceResolutionUrlUseCase.Accepted(raw),null);
        var decode=PlaceSelectionProofController.class.getDeclaredMethod("decode",tools.jackson.databind.JsonNode.class,UUID.class,long.class);decode.setAccessible(true);
        String c="{\"jobId\":\"00000000-0000-4000-8000-000000000001\",\"resultRevision\":1,\"placeContextId\":\"pc-1\"}";
        java.util.function.Function<String,Object> read=selection->{
            String body="{\"url\":\"https://www.instagram.com/p/Test123/\",\"baseSaveProof\":null,\"manualSearchProofs\":[],\"selections\":["+selection+"]}";
            try{return decode.invoke(controller,PlaceResolutionJson.mapper().readTree(body),UUID.randomUUID(),Long.MAX_VALUE);}
            catch(Exception e){throw new IllegalArgumentException("invalid",e);}
        };
        var accepted=(PlaceSelectionProofUseCase.Command)read.apply("{\"origin\":\"MANUAL\",\"candidateId\":\"manual\",\"sourceContext\":"+c+"}");
        assertThat(accepted.selections().getFirst().sourceContext().resultRevision()).isEqualTo(1);
        assertThat(((PlaceSelectionProofUseCase.Command)read.apply("{\"origin\":\"MANUAL\",\"candidateId\":\"manual\"}")).selections().getFirst().sourceContext()).isNull();
        for(String context:new String[]{"null","{}",c.replace("1,\"placeContextId", "0,\"placeContextId"),c.replace("1,\"placeContextId", "1.0,\"placeContextId"),c.replace("1,\"placeContextId", "9007199254740992,\"placeContextId"),c.replace("pc-1","manual-1"),c.substring(0,c.length()-1)+",\"owner\":1}",c.replace("\"resultRevision\":1,",""),c.substring(0,c.length()-1)+",\"resultRevision\":1}"})
            assertThatThrownBy(()->read.apply("{\"origin\":\"MANUAL\",\"candidateId\":\"manual\",\"sourceContext\":"+context+"}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->read.apply("{\"origin\":\"AUTO\",\"candidateId\":\"automatic\",\"sourceContext\":"+c+"}")).isInstanceOf(IllegalArgumentException.class);
    }
}
