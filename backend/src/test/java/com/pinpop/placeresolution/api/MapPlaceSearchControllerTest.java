package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeresolution.application.port.in.MapPlaceSearchUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class MapPlaceSearchControllerTest {
    final UUID owner=UUID.randomUUID();
    final MapPlaceSearchUseCase service=mock(MapPlaceSearchUseCase.class);
    final MapPlaceSearchController controller=new MapPlaceSearchController(service,auth->owner,new PlaceResolutionRequestBodyReader());
    MockHttpServletRequest request(String body){var r=new MockHttpServletRequest("POST","/api/v2/map-place-searches");r.setContentType("application/json");r.setContent(body.getBytes(StandardCharsets.UTF_8));return r;}
    @SuppressWarnings("unchecked") org.springframework.http.ResponseEntity<byte[]> send(MockHttpServletRequest request)throws Exception {
        return (org.springframework.http.ResponseEntity<byte[]>)controller.search(request,null).getCallable().call();
    }
    @Test void strictMalformedDuplicateUnknownTrailingAndUnicodeRequestsFailBeforeProvider()throws Exception{
        for(String body:List.of("{", "{\"query\":\"카페\",\"query\":\"주소\"}","{\"query\":\"카페\",\"x\":0}","{\"query\":\"카페\"}{}","{\"query\":\"x\"}","{\"query\":\"가\\n나\"}","{\"query\":\"\\ud800가\"}")) {
            var response=send(request(body));
            assertThat(response.getStatusCode().value()).isEqualTo(400);assertThat(new String(response.getBody(),StandardCharsets.UTF_8)).contains("MAP_SEARCH_REQUEST_INVALID");
        }verifyNoInteractions(service);
    }
    @Test void trimsQueryAndEncodesTheExactClosedSearchResponse()throws Exception{
        UUID search=UUID.randomUUID();
        when(service.search(any())).thenAnswer(call->{var command=call.getArgument(0,MapPlaceSearchUseCase.Command.class);assertThat(command.ownerId()).isEqualTo(owner);assertThat(command.query()).isEqualTo("카페");
            return new MapPlaceSearchUseCase.Response("pinpop-map-place-search.v1",search,"FOUND",List.of(),"opaque",Instant.parse("2026-10-05T00:10:00Z"));});
        var response=send(request("{\"query\":\"  카페  \"}"));
        assertThat(response.getStatusCode().value()).isEqualTo(200);var root=PlaceResolutionJson.mapper().readTree(response.getBody());
        assertThat(root.propertyNames()).containsExactlyInAnyOrder("schemaVersion","searchId","status","results","selectionProof","expiresAt");
        assertThat(root.get("expiresAt").stringValue()).isEqualTo("2026-10-05T00:10:00Z");assertThat(response.getHeaders().getFirst("Cache-Control")).contains("no-store");
    }
    @Test void declaredBodyCapUnsupportedMediaAndQueryParameterAreRejected()throws Exception{
        var huge=request(" ".repeat(4097));assertThat(send(huge).getStatusCode().value()).isEqualTo(413);
        var type=request("{}");type.setContentType("text/plain");assertThat(send(type).getStatusCode().value()).isEqualTo(415);
        var query=request("{}");query.setQueryString("query=카페");assertThat(send(query).getStatusCode().value()).isEqualTo(400);verifyNoInteractions(service);
    }
}
