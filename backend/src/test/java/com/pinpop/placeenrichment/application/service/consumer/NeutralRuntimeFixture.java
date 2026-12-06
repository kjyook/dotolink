package com.pinpop.placeenrichment.application.service.consumer;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

final class NeutralRuntimeFixture {
    static final Instant NOW=Instant.parse("2026-10-17T00:00:00Z");
    static EnrichmentSourceProfile profile(Source source){
        return new EnrichmentSourceProfile(source,"fixture","account","app","synthetic","a".repeat(64),NOW.minusSeconds(60),NOW.plusSeconds(3600),NOW.plusSeconds(7200),"delete",
            Arrays.stream(Capability.values()).sorted(Comparator.comparing(Enum::name)).toList(),List.of("address","businessHours","category","keywords","menus","name","parking","photoCandidates","prices"),
            source==Source.NAVER_PUBLIC_HTML?List.of("address","name"):List.of("address","missingFields","name","selectedUrls"),List.of("description","keywords"));
    }
    static NeutralEnrichmentBudget budget(){
        var caps=new EnumMap<NeutralEnrichmentCall.Operation,BigDecimal>(NeutralEnrichmentCall.Operation.class);
        for(var op:NeutralEnrichmentCall.Operation.values())if(op.paid())caps.put(op,new BigDecimal("0.01"));
        return new NeutralEnrichmentBudget("budget.v1","fixture",NOW.plusSeconds(3600),new BigDecimal("0.5"),caps,"gemini-3.5-flash-lite",8192,"MINIMAL");
    }
    static final NeutralEnrichmentTransactions TX=new NeutralEnrichmentTransactions(){
        public <T>T read(Supplier<T> work){return work.get();}public <T>T write(Supplier<T> work){return work.get();}
    };
    final NeutralEnrichmentJobPort jobs=mock(NeutralEnrichmentJobPort.class);
    final NeutralEnrichmentResultPort results=mock(NeutralEnrichmentResultPort.class);
    final NeutralEnrichmentConfigurationPort config=mock(NeutralEnrichmentConfigurationPort.class);
    final ReadNeutralEnrichmentInputUseCase inputs=mock(ReadNeutralEnrichmentInputUseCase.class);
    final NeutralEnrichmentExecutionPort execution=mock(NeutralEnrichmentExecutionPort.class);
    final NeutralEnrichmentExecutionPort.Session session=mock(NeutralEnrichmentExecutionPort.Session.class);
    final NeutralEnrichmentExecutionPort.Permit permit=mock(NeutralEnrichmentExecutionPort.Permit.class);
    final UUID id=UUID.randomUUID(),observation=UUID.randomUUID(),token=UUID.randomUUID();
    final NeutralEnrichmentScope scope=new NeutralEnrichmentScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID());
    final NeutralEnrichmentPins pins=new NeutralEnrichmentPins(POLICY,NeutralEnrichmentPins.PARSER,NeutralEnrichmentPins.IMAGE,NeutralEnrichmentPins.DESCRIPTION,NOW.plusSeconds(1800),List.of(profile(Source.NAVER_PUBLIC_HTML),profile(Source.TAVILY_WEB)),budget());
    final NeutralEnrichmentAuthority authority=new NeutralEnrichmentAuthority(inputs,config,jobs);
    NeutralRuntimeFixture(){
        when(config.profiles()).thenReturn(pins.prospectiveAuthorizations());when(jobs.databaseNow()).thenReturn(NOW);when(jobs.sourceUses(id)).thenReturn(List.of());
        when(inputs.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,
            new ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울 종로구 예시로 1",null,"FOOD",NOW.plusSeconds(1800),Set.of("name","roadAddress")),NOW));
        when(execution.open(any())).thenReturn(session);when(execution.ready()).thenReturn(true);when(execution.available(any())).thenReturn(true);
        when(session.available(any())).thenReturn(true);when(session.stage(any())).thenReturn(permit);
        when(jobs.find(eq(id),anyBoolean())).thenReturn(Optional.of(job(Status.PROCESSING,null,List.of())));
    }
    NeutralEnrichmentJob job(Status state,Reason reason,List<NeutralEnrichmentCall> calls){
        boolean terminal=Set.of(Status.READY,Status.PARTIAL,Status.SKIPPED,Status.FAILED).contains(state);
        return new NeutralEnrichmentJob(id,scope,observation,null,0,pins,state,NOW,terminal?null:NOW,state==Status.PENDING?0:1,state==Status.PENDING?0:1,
            state==Status.PROCESSING?token:null,state==Status.PROCESSING?NOW.plusSeconds(180):null,reason,terminal?NOW:null,calls);
    }
    NeutralEnrichmentCallControl control(){return new NeutralEnrichmentCallControl(job(Status.PROCESSING,null,List.of()),jobs,TX,authority,session,Duration.ofSeconds(174));}
    ConsumeNeutralEnrichmentService consumer(){return new ConsumeNeutralEnrichmentService(jobs,results,TX,authority,execution,null);}
}
