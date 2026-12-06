package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.net.URI;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.lookup.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;

class ManualPlaceSearchServiceTest {
    static final UUID OWNER=UUID.fromString("00000000-0000-4000-8000-000000000210");
    static final String URL="https://www.instagram.com/p/Daegu123/";
    static final Clock CLOCK=Clock.fixed(Instant.ofEpochSecond(1700000000),ZoneOffset.UTC);
    static PlaceSaveProofKeyring keys(){return PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test");}
    static PlaceObservation observation(String name){return new PlaceObservation("KAKAO","123",name,null,null,null,null,"대구 중구 동성로12길 82",null,new BigDecimal("128.596"),new BigDecimal("35.875"),URI.create("https://place.map.kakao.com/123"),1);}
    static ManualPlaceSearchUseCase.Command command(){return new ManualPlaceSearchUseCase.Command(OWNER,URL,"대구 언덕집",System.nanoTime()+8_000_000_000L,()->false);}
    @Test void searchesOnceAndProducesACompositionAcceptedByTheRealSaveVerifierAtItsTextBoundary(){
        AtomicInteger calls=new AtomicInteger();
        var searchProofs=new ManualPlaceSearchProofService(keys(),CLOCK,new SecureRandom());
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,o->{});
            var dispatcher=new KakaoLookupDispatcher(c->{calls.incrementAndGet();return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(new PlaceLookupDelivery.ReadyDocument(observation("가".repeat(341)+"a"))),false));},coordinator)){
            var service=new ManualPlaceSearchService(()->true,coordinator,dispatcher,searchProofs,CLOCK);
            var searched=service.search(command());assertThat(searched).isInstanceOf(ManualPlaceSearchUseCase.Response.class);
            var response=(ManualPlaceSearchUseCase.Response)searched;
            var v4=new PlaceSaveProofV4Service(keys(),CLOCK,new SecureRandom(),c->{throw new AssertionError();},searchProofs,(q,b)->{throw new AssertionError();},(o,j,r,d,e,b)->{throw new AssertionError();});
            var composed=v4.compose(new PlaceSelectionProofUseCase.Command(OWNER,URL,null,List.of(response.searchProof()),List.of(new PlaceSelectionProofUseCase.Selection("MANUAL",response.candidates().getFirst().candidateId())),System.nanoTime()+3_000_000_000L));
            assertThat(composed).isInstanceOf(PlaceSelectionProofUseCase.Response.class);
            var proof=(PlaceSelectionProofUseCase.Response)composed;
            assertThat(new SavedPlaceCardVerificationService(v4).verify(new SavePlaceCardBatchCommand(OWNER,proof.saveProof(),proof.selectedCandidateIds(),UUID.randomUUID().toString())))
                .isInstanceOf(SavedPlaceCardVerificationService.Verification.Verified.class);
            assertThat(calls).hasValue(1);
        }
    }
    @Test void rejectsWholeUnsavableResultBeforeExposingProofAndDoesNotRetry(){
        AtomicInteger calls=new AtomicInteger();
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,o->{});
            var dispatcher=new KakaoLookupDispatcher(c->{calls.incrementAndGet();return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(new PlaceLookupDelivery.ReadyDocument(observation("a".repeat(1025)))),false));},coordinator)){
            var service=new ManualPlaceSearchService(()->true,coordinator,dispatcher,new ManualPlaceSearchProofService(keys(),CLOCK,new SecureRandom()),CLOCK);
            assertThat(service.search(command())).isEqualTo(new ManualPlaceSearchUseCase.Rejected(ManualPlaceSearchUseCase.Code.SEARCH_RESULT_TOO_LARGE));
            assertThat(calls).hasValue(1);
        }
    }
    @Test void missingSaveCapabilityCostsNoProviderCall(){
        AtomicInteger calls=new AtomicInteger();
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,o->{});
            var dispatcher=new KakaoLookupDispatcher(c->{calls.incrementAndGet();throw new AssertionError();},coordinator)){
            var service=new ManualPlaceSearchService(()->false,coordinator,dispatcher,new ManualPlaceSearchProofService(keys(),CLOCK,new SecureRandom()),CLOCK);
            assertThat(service.available()).isFalse();
            assertThat(service.search(command())).isEqualTo(new ManualPlaceSearchUseCase.Rejected(ManualPlaceSearchUseCase.Code.SEARCH_DISABLED));
            assertThat(calls).hasValue(0);
        }
    }
}
