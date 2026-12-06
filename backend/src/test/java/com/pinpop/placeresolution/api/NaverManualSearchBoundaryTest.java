package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionSourcePolicyAdapter;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class NaverManualSearchBoundaryTest {
    final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID();
    final NaverManualPlaceSearchUseCase searches=mock(NaverManualPlaceSearchUseCase.class);
    final ValidatePlaceResolutionUrlUseCase urls=raw->switch(new NormalizeInstagramUrlService().normalize(raw)){
        case NormalizeInstagramUrlUseCase.Accepted value -> new ValidatePlaceResolutionUrlUseCase.Accepted(value.target().normalizedUrl());
        case NormalizeInstagramUrlUseCase.Rejected value -> new ValidatePlaceResolutionUrlUseCase.Rejected(ValidatePlaceResolutionUrlUseCase.Failure.valueOf(value.problemCode().name()));
    };
    final NaverManualPlaceSearchController controller=new NaverManualPlaceSearchController(searches,ignored->owner,new PlaceResolutionRequestBodyReader(),urls,new PlaceResolutionSourcePolicyAdapter());
    @Test void invalidSourceAndPaddedShortQueryAreRejectedBeforeSearch()throws Exception{
        for(boolean address:List.of(false,true)){
            for(String url:List.of("https://example.com/x","https://www.instagram.com/","https://www.instagram.com/p/"))
                assertThat(call(address,url,"대구 카페").getStatusCode().value()).isEqualTo(400);
            for(String query:List.of(" 가 "," 😀 ","   "))
                assertThat(call(address,"https://www.instagram.com/p/Boundary1/",query).getStatusCode().value()).isEqualTo(400);
        }
        verifyNoInteractions(searches);
    }
    @Test void youtubeLinksCannotRequestSourceBoundManualSearch() throws Exception {
        for (boolean address : List.of(false, true)) {
            for (String url : List.of("https://www.youtube.com/watch?v=Democ1eed20", "https://youtu.be/Democ1eed20")) {
                var request = new MockHttpServletRequest("POST",
                        address ? "/api/v3/place-address-searches" : "/api/v3/place-searches");
                request.setContentType("application/json");
                request.addHeader("X-PinPop-Place-Contract", "neutral-v2");
                request.addHeader("X-PinPop-Source-Contract", "social-v2");
                request.setContent(PlaceResolutionJson.mapper().writeValueAsBytes(Map.of(
                        "url", url, address ? "address" : "query", "대구 카페",
                        "sourceContext", Map.of("jobId", UUID.randomUUID(), "resultRevision", 1))));

                var response = (ResponseEntity<?>) controller.search(request, null).getCallable().call();
                assertThat(response.getStatusCode().value()).isEqualTo(400);
            }
        }
        verifyNoInteractions(searches);
    }
    @Test void bothManualRoutesPassTheCanonicalSourceAndTrimmedQuery()throws Exception{
        when(searches.search(any())).thenAnswer(invocation->{
            NaverManualPlaceSearchUseCase.Command command=invocation.getArgument(0);
            assertThat(command.url()).isEqualTo("https://instagram.com/p/Boundary1/");assertThat(command.query()).isEqualTo("대구 카페");
            return new NaverMapPlaceSearchUseCase.Response("map-search.v3","NAVER_V1",epoch,UUID.randomUUID(),"NO_RESULTS",List.of(),null,null);
        });
        for(boolean address:List.of(false,true))assertThat(call(address,"https://instagram.com/p/Boundary1/?igsh=example","  대구 카페  ").getStatusCode().value()).isEqualTo(200);
        verify(searches,times(2)).search(any());
    }
    @Test void bothServletTimeoutsReturnTheTypedDeadlineAndCancelProviderWork()throws Exception{
        for(boolean address:List.of(false,true)){
            var request=new MockHttpServletRequest("POST",address?"/api/v3/place-address-searches":"/api/v3/place-searches");request.setContentType("application/json");request.addHeader("X-PinPop-Place-Contract","neutral-v2");
            request.setContent(PlaceResolutionJson.mapper().writeValueAsBytes(Map.of("url","https://www.instagram.com/p/Boundary1/",address?"address":"query","대구 카페")));
            var task=controller.search(request,null);
            org.springframework.web.context.request.async.CallableProcessingInterceptor interceptor=org.springframework.test.util.ReflectionTestUtils.invokeMethod(task,"getInterceptor");
            var response=(ResponseEntity<?>)interceptor.handleTimeout(mock(org.springframework.web.context.request.NativeWebRequest.class),task.getCallable());
            assertThat(response.getStatusCode().value()).isEqualTo(504);
            var body=PlaceResolutionJson.mapper().readTree((byte[])response.getBody());assertThat(body.path("code").asString()).isEqualTo("SEARCH_TIMED_OUT");assertThat(body.path("retryable").asBoolean()).isTrue();assertThat(body.path("diagnostic").isNull()).isTrue();
            doAnswer(invocation->{NaverManualPlaceSearchUseCase.Command c=invocation.getArgument(0);assertThat(c.cancelled().getAsBoolean()).isTrue();return new NaverMapPlaceSearchUseCase.Rejected(NaverMapPlaceSearchUseCase.Code.SEARCH_TIMED_OUT);}).when(searches).search(any());
            assertThat(((ResponseEntity<?>)task.getCallable().call()).getStatusCode().value()).isEqualTo(504);
        }
        verify(searches,times(2)).search(any());
    }
    @Test void malformedContractHeadersReturn400WhileMissingUnknownAndDuplicatesReturn409()throws Exception {
        for (List<String> headers : List.of(List.<String>of(), List.of("future-v3"), List.of("neutral-v2", "neutral-v2"),
                List.of("neutral-v2,neutral-v2"), List.of(""), List.of(" neutral-v2"), List.of("neutral-v2 "),
                List.of("neutral-v2,"), List.of(",neutral-v2"), List.of("neutral_v2"))) {
            boolean malformed = headers.size()==1 && List.of("", " neutral-v2", "neutral-v2 ", "neutral-v2,", ",neutral-v2", "neutral_v2").contains(headers.getFirst());
            for (boolean address : List.of(false,true)) {
                var request=new MockHttpServletRequest("POST",address?"/api/v3/place-address-searches":"/api/v3/place-searches");
                request.setContentType("application/json"); request.setContent("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                for (String header:headers) request.addHeader("X-PinPop-Place-Contract",header);
                var response=(ResponseEntity<?>)controller.search(request,null).getCallable().call();
                assertThat(response.getStatusCode().value()).as(headers.toString()).isEqualTo(malformed?400:409);
            }
        }
        verifyNoInteractions(searches);
    }
    ResponseEntity<?> call(boolean address,String url,String query)throws Exception{
        var request=new MockHttpServletRequest("POST",address?"/api/v3/place-address-searches":"/api/v3/place-searches");request.setContentType("application/json");request.addHeader("X-PinPop-Place-Contract","neutral-v2");
        request.setContent(PlaceResolutionJson.mapper().writeValueAsBytes(Map.of("url",url,address?"address":"query",query)));
        return (ResponseEntity<?>)controller.search(request,null).getCallable().call();
    }
}
