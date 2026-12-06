package com.pinpop.savedplacecard.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.savedplacecard.application.port.in.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class NaverSaveRequestBoundaryTest {
    final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID(),place=UUID.randomUUID();
    final SaveNaverMapPlaceUseCase map=mock(SaveNaverMapPlaceUseCase.class);
    final SaveNaverPlaceBatchUseCase source=mock(SaveNaverPlaceBatchUseCase.class);
    final DefaultListableBeanFactory beans=new DefaultListableBeanFactory();
    NaverSaveRequestBoundaryTest(){beans.registerSingleton("map",map);beans.registerSingleton("source",source);}
    NaverMapPlaceSaveController mapController(){return new NaverMapPlaceSaveController(beans.getBeanProvider(SaveNaverMapPlaceUseCase.class),auth->owner);}
    NaverPlaceBatchController sourceController(){return new NaverPlaceBatchController(beans.getBeanProvider(SaveNaverPlaceBatchUseCase.class),beans.getBeanProvider(SaveMixedPlaceCardBatchUseCase.class),auth->owner);}
    @Test void existingV3AndV7CardsRoundTripThroughMapComparisonAndSourceSave()throws Exception {
        for(String value:List.of("12345678-1234-3234-8234-123456789abc","12345678-1234-7234-8234-123456789abc")) {
            UUID card=UUID.fromString(value);var choice=choice(place.toString(),value);
            doAnswer(call->{SaveNaverMapPlaceUseCase.Command command=call.getArgument(0);assertThat(command.identityChoice().cardId()).isEqualTo(card);assertThat(command.identityChoice().placeId()).isEqualTo(place);return new SaveNaverMapPlaceUseCase.Saved(epoch,card,SavePlaceCardBatchResult.Outcome.ALREADY_SAVED,1);}).when(map).save(any());
            assertThat(status(mapController().save(request(mapBody(choice)),null))).isEqualTo(200);
            doAnswer(call->{SaveNaverPlaceBatchUseCase.Comparison command=call.getArgument(0);assertThat(command.identityChoices().getFirst().identityChoice().cardId()).isEqualTo(card);return new SaveNaverPlaceBatchUseCase.Compared("source-information-comparison.v3",epoch,List.of());}).when(source).compare(any());
            assertThat(status(sourceController().compare(request(comparisonBody(choice)),null))).isEqualTo(200);
            doAnswer(call->{SaveNaverPlaceBatchUseCase.Command command=call.getArgument(0);assertThat(command.selections().getFirst().identityChoice().cardId()).isEqualTo(card);assertThat(command.selections().getFirst().sourceInformationChoice().expectedCardId()).isEqualTo(card);return new SaveNaverPlaceBatchUseCase.Saved("saved-place-batch.v3",epoch,List.of());}).when(source).save(any());
            assertThat(status(sourceController().save(request(sourceBody(choice,value,UUID.randomUUID().toString())),null))).isEqualTo(200);
        }
        verify(map,times(2)).save(any());verify(source,times(2)).compare(any());verify(source,times(2)).save(any());
    }
    @Test void malformedCardIdsAndNonV4PlaceOrIdempotencyRemainRejectedBeforeApplication()throws Exception {
        String card="12345678-1234-7234-8234-123456789abc";
        for(String invalid:List.of(card.toUpperCase(Locale.ROOT),"1-2-3-4-5",card+" ")) {
            assertThat(status(mapController().save(request(mapBody(choice(place.toString(),invalid))),null))).isEqualTo(400);
            assertThat(status(sourceController().save(request(sourceBody(choice(place.toString(),card),invalid,UUID.randomUUID().toString())),null))).isEqualTo(400);
        }
        assertThat(status(mapController().save(request(mapBody(choice(card,card))),null))).isEqualTo(400);
        var invalidKey=request(mapBody(choice(place.toString(),card)));invalidKey.removeHeader("Idempotency-Key");invalidKey.addHeader("Idempotency-Key",card);
        assertThat(status(mapController().save(invalidKey,null))).isEqualTo(400);
        assertThat(status(sourceController().save(request(sourceBody(choice(place.toString(),card),card,card)),null))).isEqualTo(400);
        var draft=Map.of("url","https://www.instagram.com/p/Boundary1/","saveProof","opaque","idempotencyKey",UUID.randomUUID().toString(),"selections",List.of(Map.of("origin","USER_CONFIRMED","draftId",card,"name","카페","address","대구 중구","longitude","128.6","latitude","35.8","note","test")));
        assertThat(status(sourceController().save(request(draft),null))).isEqualTo(400);
        verifyNoInteractions(map,source);
    }
    @Test void nonStringPrivateNotesRejectTheWholeMixedOrPrivateBatchBeforeApplication()throws Exception {
        var privateSave=mock(SaveMixedPlaceCardBatchUseCase.class);beans.registerSingleton("private",privateSave);
        for(Object note:List.of(123,true,List.of("memo"),Map.of("memo","value"))){
            var draft=Map.<String,Object>of("origin","USER_CONFIRMED","draftId",UUID.randomUUID().toString(),"name","카페","address","대구 중구","longitude","128.600000000000000","latitude","35.800000000000000","note",note);
            for(boolean mixed:List.of(false,true)){
                var selections=new ArrayList<Object>();selections.add(draft);
                if(mixed)selections.add(Map.of("origin","NAVER_VERIFIED","candidateId","candidate","sourceInformationChoice",Map.of("expectedCardId",UUID.randomUUID().toString(),"expectedRevision",1,"decision","KEEP_EXISTING")));
                var body=new LinkedHashMap<String,Object>();body.put("url","https://www.instagram.com/p/Boundary1/");body.put("saveProof",mixed?"opaque":null);body.put("idempotencyKey",UUID.randomUUID().toString());body.put("selections",selections);
                assertThat(status(sourceController().save(request(body),null))).isEqualTo(400);
            }
        }
        verifyNoInteractions(map,source,privateSave);
    }
    @Test void malformedContractHeadersNeverReachMapSourceSaveOrComparison()throws Exception {
        String card=UUID.randomUUID().toString(); var selected=choice(place.toString(),card);
        for (List<String> headers : List.of(List.<String>of(), List.of("future-v3"), List.of("neutral-v2", "neutral-v2"),
                List.of("neutral-v2,neutral-v2"), List.of(""), List.of(" neutral-v2"), List.of("neutral-v2 "),
                List.of("neutral-v2,"), List.of(",neutral-v2"), List.of("neutral_v2"))) {
            boolean malformed=headers.size()==1 && List.of("", " neutral-v2", "neutral-v2 ", "neutral-v2,", ",neutral-v2", "neutral_v2").contains(headers.getFirst());
            for (int route=0;route<3;route++) {
                var request=request(route==0?mapBody(selected):route==1?comparisonBody(selected):sourceBody(selected,card,UUID.randomUUID().toString()));
                request.removeHeader("X-PinPop-Place-Contract");for(String header:headers)request.addHeader("X-PinPop-Place-Contract",header);
                var task=route==0?mapController().save(request,null):route==1?sourceController().compare(request,null):sourceController().save(request,null);
                assertThat(status(task)).as("route %s headers %s",route,headers).isEqualTo(malformed?400:409);
            }
        }
        verifyNoInteractions(map,source);
    }
    static int status(org.springframework.web.context.request.async.WebAsyncTask<?> task)throws Exception{return ((ResponseEntity<?>)task.getCallable().call()).getStatusCode().value();}
    Map<String,Object> choice(String place,String card){return Map.of("kind","EXISTING","placeId",place,"cardId",card,"expectedRevision",1);}
    Map<String,Object> mapBody(Map<String,Object> choice){return Map.of("saveProof","opaque","selectedCandidateIds",List.of("candidate"),"identityChoices",List.of(Map.of("candidateId","candidate","identityChoice",choice)));}
    Map<String,Object> comparisonBody(Map<String,Object> choice){return Map.of("url","https://www.instagram.com/p/Boundary1/","saveProof","opaque","selectedCandidateIds",List.of("candidate"),"identityChoices",List.of(Map.of("candidateId","candidate","identityChoice",choice)));}
    Map<String,Object> sourceBody(Map<String,Object> choice,String card,String key){return Map.of("url","https://www.instagram.com/p/Boundary1/","saveProof","opaque","idempotencyKey",key,"selections",List.of(Map.of("origin","NAVER_VERIFIED","candidateId","candidate","identityChoice",choice,"sourceInformationChoice",Map.of("expectedCardId",card,"expectedRevision",1,"decision","KEEP_EXISTING"))));}
    MockHttpServletRequest request(Object body){var request=new MockHttpServletRequest();request.setContentType("application/json");request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.addHeader("Idempotency-Key",UUID.randomUUID().toString());request.setContent(SavedPlaceCardJson.mapper().writeValueAsBytes(body));return request;}
}
