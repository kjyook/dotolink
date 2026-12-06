package com.pinpop.placeenrichment.application.service.consumer;

import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeidentity.application.port.in.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SharedJointCallControlTest {
    static final Instant NOW=NeutralRuntimeFixture.NOW;
    final SharedEnrichmentStore store=mock(SharedEnrichmentStore.class);
    final SharedEnrichmentWorkerStore worker=mock(SharedEnrichmentWorkerStore.class);
    final SharedEnrichmentConfiguration config=mock(SharedEnrichmentConfiguration.class);
    final ReadSharedPlaceInputUseCase inputs=mock(ReadSharedPlaceInputUseCase.class);
    final NeutralEnrichmentExecutionPort.Session session=mock(NeutralEnrichmentExecutionPort.Session.class);
    final NeutralEnrichmentTransactions tx=new NeutralEnrichmentTransactions(){public <T>T read(Supplier<T> action){return action.get();}public <T>T write(Supplier<T> action){return action.get();}};
    final SharedEnrichmentSourceProfile policy=policy(true);
    static SharedEnrichmentSourceProfile policy(boolean enabled){
        var yes=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,true,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null));
        var no=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.STOPPED,false,null,null);
        return new SharedEnrichmentSourceProfile(Source.NAVER_PUBLIC_HTML,enabled?yes:no,yes);
    }
    SharedEnrichmentStore.Job job(String profile){
        var tuple=NaverPublicPlaceIdentity.fromProjection("합성 매장","서울 성동구 예시로 7",null);
        var input=new ReadSharedPlaceInputUseCase.Input(tuple.publicId().value(),tuple.digest(),tuple.title(),tuple.fullAddress(),"ROAD",
            NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress")),new ReadSharedPlaceInputUseCase.QueryRights("a".repeat(64),NOW,null,null));
        return new SharedEnrichmentStore.Job(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),input,UUID.randomUUID(),1,1,UUID.randomUUID(),"PROCESSING","PENDING",NOW,NOW.plusSeconds(300),null,List.of(policy),NeutralRuntimeFixture.budget(),profile);
    }
    SharedEnrichmentCallControl control(SharedEnrichmentStore.Job job){
        when(store.now()).thenReturn(NOW);when(worker.owns(job)).thenReturn(true);when(worker.findJob(eq(job.id()),anyBoolean())).thenReturn(Optional.of(job));when(worker.calls(job.id())).thenReturn(List.of());
        when(config.profiles()).thenReturn(List.of(policy));when(config.policyApplied()).thenReturn(true);when(config.workerEnabled()).thenReturn(true);when(inputs.current(job.epoch(),job.input())).thenReturn(true);when(session.available(any())).thenReturn(true);
        return new SharedEnrichmentCallControl(job,store,worker,tx,config,inputs,session,NeutralEnrichmentUsageCostPort.unknown(),Duration.ofSeconds(30));
    }
    static NeutralEnrichmentDispatch request(){return new NeutralEnrichmentDispatch(NeutralEnrichmentCall.Operation.MODEL_MAP,
        Map.of(Source.NAVER_PUBLIC_HTML,Set.of("name","address","introduction")),Set.of(),Set.of("name","address"),Set.of(),NeutralEnrichmentDispatch.Purpose.JOINT_NAVER);}
    @Test void onlyTheNewPersistedPinPermitsCurrentPublicNameAddressModelInput(){
        for(String pin:Arrays.asList(null,SharedJointExecution.PROFILE)){
            var job=job(pin);var access=control(job);boolean joint=pin!=null;
            assertThat(access.inputPermitsModel(Set.of("name","roadAddress"))).isEqualTo(joint);
            assertThat(access.inputPermitsModel(Set.of("privateNote"))).isFalse();assertThat(access.inputPermitsModel(Set.of("category"))).isFalse();
            assertThat(access.profile(Source.NAVER_PUBLIC_HTML).orElseThrow().permits(Capability.MODEL_INPUT,Set.of("introduction"),NOW)).isEqualTo(joint);
            when(inputs.current(job.epoch(),job.input())).thenReturn(false);assertThat(access.inputPermitsModel(Set.of("name"))).isFalse();
        }
    }
    @Test void legacyJobCannotUseJointPurposeAndUnsupportedPinsNeverDispatch(){
        var job=job(null);var access=control(job);
        assertThatThrownBy(()->access.reserve(request())).isInstanceOf(IllegalArgumentException.class);verify(worker,never()).reserve(any(),any());verify(session,never()).stage(any());
        assertThatThrownBy(()->job("unknown")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void jointNaverReservationIsSingleUseAndNeverCreatesAnIdentityOrRepairCall(){
        var job=job(SharedJointExecution.PROFILE);var access=control(job);var call=new SharedEnrichmentWorkerStore.Call(UUID.randomUUID(),1,NeutralEnrichmentCall.Operation.MODEL_MAP,"RESERVED",new BigDecimal("0.01"),null,null);
        when(worker.reserve(job,NeutralEnrichmentCall.Operation.MODEL_MAP)).thenReturn(Optional.of(call));
        try(var reservation=access.reserve(request())){verify(session,never()).stage(any());}
        when(worker.calls(job.id())).thenReturn(List.of(call));
        assertThatThrownBy(()->access.reserve(request())).isInstanceOf(NeutralEnrichmentCallAccess.Stopped.class);
        verify(worker,times(1)).reserve(job,NeutralEnrichmentCall.Operation.MODEL_MAP);
    }
    @Test void newAuthorityDoesNotRewriteLegacyPolicyOrGrantStoppedInformation(){
        String digest=policy.revisionDigest();var fields=policy.fieldAllowlist();var authority=new SharedJointSourceAuthority(policy);
        assertThat(fields).doesNotContain("introduction");assertThat(authority.fieldAllowlist()).contains("introduction");
        assertThat(authority.permits(Capability.MODEL_INPUT,Set.of("introduction"),NOW)).isTrue();
        assertThat(authority.permits(Capability.FETCH_IMAGE,Set.of("introduction"),NOW)).isFalse();
        assertThat(policy.revisionDigest()).isEqualTo(digest);assertThat(policy.fieldAllowlist()).isEqualTo(fields);
        assertThat(new SharedJointSourceAuthority(policy(false)).permits(Capability.MODEL_INPUT,Set.of("introduction"),NOW)).isFalse();
    }
}
