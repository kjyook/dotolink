package com.pinpop.savedplacecard.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;

class MapPlaceSaveControllerTest {
    final UUID owner=UUID.randomUUID(), card=UUID.randomUUID();
    final SaveMapPlaceUseCase service=mock(SaveMapPlaceUseCase.class);
    MapPlaceSaveController controller(){var beans=new DefaultListableBeanFactory();beans.registerSingleton("save",service);return new MapPlaceSaveController(beans.getBeanProvider(SaveMapPlaceUseCase.class),auth->owner);}
    MockHttpServletRequest request(String body){var r=new MockHttpServletRequest("POST","/api/v2/saved-place-cards/from-map");r.setContentType("application/json");r.addHeader("Idempotency-Key",UUID.randomUUID().toString());r.setContent(body.getBytes(StandardCharsets.UTF_8));return r;}
    @Test void strictJsonAndHeaderCapsRejectBeforeReceiptsOrProofValidation(){
        for(String body:List.of("{","{\"selectionProof\":\"x\",\"resultId\":\"x\",\"resultId\":\"y\"}","{\"selectionProof\":\"x\",\"resultId\":\"x\",\"x\":0}","{\"selectionProof\":\"x\",\"resultId\":\"x\"}{}"))
            assertThat(controller().save(request(body),null).getStatusCode().value()).isEqualTo(400);
        var huge=request(" ".repeat(36865));assertThat(controller().save(huge,null).getStatusCode().value()).isEqualTo(413);
        var duplicate=request("{}");duplicate.addHeader("Idempotency-Key",UUID.randomUUID().toString());assertThat(controller().save(duplicate,null).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(service);
    }
    @Test void totalSaveOutcomesAndProblemsHaveExactFields(){
        for(var outcome:SavePlaceCardBatchResult.Outcome.values()) {
            when(service.saveMap(any())).thenReturn(new SaveMapPlaceUseCase.Saved(card,outcome));
            var response=controller().save(request("{\"selectionProof\":\"opaque\",\"resultId\":\"map:opaque\"}"),null);
            assertThat(response.getStatusCode().value()).isEqualTo(200);var root=SavedPlaceCardJson.mapper().readTree(response.getBody());
            assertThat(root.propertyNames()).containsExactlyInAnyOrder("schemaVersion","cardId","outcome");assertThat(root.get("outcome").stringValue()).isEqualTo(outcome.name());
        }
        for(var code:SaveMapPlaceUseCase.Code.values()) {
            when(service.saveMap(any())).thenReturn(new SaveMapPlaceUseCase.Failed(code));var response=controller().save(request("{\"selectionProof\":\"opaque\",\"resultId\":\"map:opaque\"}"),null);
            assertThat(response.getStatusCode().value()).isEqualTo(code.status());var root=SavedPlaceCardJson.mapper().readTree(response.getBody());assertThat(root.get("retryable").booleanValue()).isEqualTo(code.retryable());
            assertThat(root.propertyNames()).containsExactlyInAnyOrder("type","title","status","code","retryable");
        }
    }
}
