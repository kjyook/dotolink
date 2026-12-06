package com.pinpop.placeidentity.application.service;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.port.out.SharedPlaceInputStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class SharedPlaceInputServiceTest {
    final Instant now=Instant.parse("2026-10-22T00:00:00Z");final UUID epoch=UUID.randomUUID();
    final NaverPublicPlaceIdentity.Tuple tuple=NaverPublicPlaceIdentity.fromProjection("합성 장소","서울특별시 중구 합성로 34",null);
    final ReadSharedPlaceInputUseCase.Input basic=new ReadSharedPlaceInputUseCase.Input(tuple.publicId().value(),tuple.digest(),tuple.title(),tuple.fullAddress(),"ROAD",NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress")));
    final AtomicBoolean permitted=new AtomicBoolean(true);final AtomicBoolean allowCold=new AtomicBoolean(true);
    final SharedPlaceInputStore store=new SharedPlaceInputStore(){public boolean currentEpoch(UUID e){return epoch.equals(e);}public Optional<ReadSharedPlaceInputUseCase.Input> cold(UUID id){if(!allowCold.get())throw new AssertionError("warm input must not re-read V30");return id.equals(basic.publicPlaceId())?Optional.of(basic):Optional.empty();}public Optional<String> category(UUID id){return id.equals(basic.publicPlaceId())?Optional.of("CAFE"):Optional.empty();}};
    ReadSharedPlaceInputUseCase.QueryPolicy policy(Instant end){return new ReadSharedPlaceInputUseCase.QueryPolicy(){public Optional<ReadSharedPlaceInputUseCase.QueryRights> pin(Instant used){return permitted.get()?Optional.of(new ReadSharedPlaceInputUseCase.QueryRights("e".repeat(64),used,end,null)):Optional.empty();}public boolean current(ReadSharedPlaceInputUseCase.QueryRights p,Instant at){return permitted.get()&&p.active(at);}};}
    @Test void queryOptInIsIndependentAndPinnedTupleSurvivesObservationTtl(){
        assertThat(basic.permitted()).isFalse();var service=new SharedPlaceInputService(store,policy(null),Clock.fixed(now,ZoneOffset.UTC));permitted.set(false);assertThat(service.cold(epoch,basic.publicPlaceId())).isEmpty();permitted.set(true);
        var pin=service.cold(epoch,basic.publicPlaceId()).orElseThrow();allowCold.set(false);assertThat(new SharedPlaceInputService(store,policy(null),Clock.fixed(now.plusSeconds(7776001),ZoneOffset.UTC)).current(epoch,pin)).isTrue();assertThat(service.current(UUID.randomUUID(),pin)).isFalse();permitted.set(false);assertThat(service.current(epoch,pin)).isFalse();
    }
    @Test void finitePinDoesNotSlideOrAcquireAnInfiniteSentinel(){
        var service=new SharedPlaceInputService(store,policy(now.plusSeconds(10)),Clock.fixed(now,ZoneOffset.UTC));var pin=service.cold(epoch,basic.publicPlaceId()).orElseThrow();assertThat(pin.deadline(now.plusSeconds(100))).isEqualTo(now.plusSeconds(10));
        assertThat(new SharedPlaceInputService(store,policy(null),Clock.fixed(now.plusSeconds(10),ZoneOffset.UTC)).current(epoch,pin)).isFalse();
    }
    @Test void categoryChecksCurrentEpochAndPolicyWithoutColdAdmission(){
        var service=new SharedPlaceInputService(store,policy(null),Clock.fixed(now,ZoneOffset.UTC));allowCold.set(false);
        assertThat(service.category(epoch,basic.publicPlaceId())).contains("CAFE");
        assertThat(service.category(UUID.randomUUID(),basic.publicPlaceId())).isEmpty();
        permitted.set(false);assertThat(service.category(epoch,basic.publicPlaceId())).isEmpty();
    }
}
