package com.pinpop.placeenrichment.application.service.scheduling;

import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

class ScheduleNeutralEnrichmentServiceTest {
    static final Instant NOW=Instant.parse("2026-10-17T00:00:00Z");
    static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID(),BINDING=UUID.randomUUID(),INPUT=UUID.randomUUID();
    static EnrichmentSourceProfile profile(boolean query,Source source) {
        var caps=EnumSet.allOf(Capability.class);if(!query)caps.remove(Capability.QUERY_INPUT);
        return new EnrichmentSourceProfile(source,"fixture","fixture-account","fixture-app","synthetic-only","a".repeat(64),NOW.minusSeconds(60),NOW.plusSeconds(3600),NOW.plusSeconds(7200),"fixture-delete",caps.stream().sorted(Comparator.comparing(Enum::name)).toList(),List.of("address","businessHours","category","keywords","menus","name","parking","photoCandidates","prices"),source==Source.NAVER_PUBLIC_HTML?List.of("address","name"):List.of("address","missingFields","name","selectedUrls"),List.of("description","keywords"));
    }
    static NeutralEnrichmentBudget budget() {
        var caps=new EnumMap<NeutralEnrichmentCall.Operation,BigDecimal>(NeutralEnrichmentCall.Operation.class);
        for(var op:NeutralEnrichmentCall.Operation.values())if(op.paid())caps.put(op,new BigDecimal("0.01"));
        return new NeutralEnrichmentBudget("budget.v1","fixture-price",NOW.plusSeconds(3600),new BigDecimal("0.5"),caps,"gemini-3.5-flash-lite",8192,"MINIMAL");
    }
    static NeutralEnrichmentPins pins() { return new NeutralEnrichmentPins(POLICY,NeutralEnrichmentPins.PARSER,NeutralEnrichmentPins.IMAGE,NeutralEnrichmentPins.DESCRIPTION,NOW.plusSeconds(1800),List.of(profile(true,Source.NAVER_PUBLIC_HTML)),budget()); }
    static NeutralEnrichmentJob job(UUID input,Status status,Reason reason) {
        boolean terminal=Set.of(Status.READY,Status.PARTIAL,Status.FAILED,Status.SKIPPED).contains(status);
        return new NeutralEnrichmentJob(UUID.randomUUID(),new NeutralEnrichmentScope(OWNER,EPOCH,BINDING),input,null,0,pins(),status,NOW,terminal?null:NOW,0,0,null,null,reason,terminal?NOW:null,List.of());
    }
    static final class Fixture {
        final NeutralEnrichmentConfigurationPort config=mock(NeutralEnrichmentConfigurationPort.class);
        final ReadNeutralEnrichmentInputUseCase input=mock(ReadNeutralEnrichmentInputUseCase.class);
        final NeutralEnrichmentJobPort jobs=mock(NeutralEnrichmentJobPort.class);
        final NeutralEnrichmentSchedulingPort schedules=mock(NeutralEnrichmentSchedulingPort.class);
        final NeutralEnrichmentAdmissionPort quota=mock(NeutralEnrichmentAdmissionPort.class);
        boolean ready=true,currentReady=true;
        final ScheduleNeutralEnrichmentService service=new ScheduleNeutralEnrichmentService(config,input,jobs,schedules,quota,()->ready,()->currentReady);
        Fixture() {
            when(config.admissionEnabled()).thenReturn(true);when(config.profiles()).thenReturn(List.of(profile(true,Source.NAVER_PUBLIC_HTML),profile(true,Source.TAVILY_WEB)));when(config.budget()).thenReturn(Optional.of(budget()));
            when(input.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,new ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울특별시 종로구 종로 1",null,"FOOD",NOW.plusSeconds(1800),Set.of("name","roadAddress")),NOW));
            when(jobs.databaseNow()).thenReturn(NOW);when(jobs.latestJob(any())).thenReturn(Optional.empty());when(quota.withinQuota(OWNER,NOW)).thenReturn(true);
            when(schedules.schedule(any())).thenAnswer(call->new NeutralEnrichmentSchedulingPort.ScheduleResult(NeutralEnrichmentSchedulingPort.Admission.CREATED,job(INPUT,Status.PENDING,null)));
        }
        ScheduleNeutralEnrichmentUseCase.Request request(boolean root,boolean adopted) { return new ScheduleNeutralEnrichmentUseCase.Request(OWNER,EPOCH,BINDING,INPUT,root,adopted); }
    }
    @Test void newSavePinsOriginalDeadlineAndProspectiveSourcesInsideCaller() {
        var f=new Fixture();assertEquals(ScheduleNeutralEnrichmentUseCase.Result.CREATED,f.service.schedule(f.request(true,true)));
        var captor=org.mockito.ArgumentCaptor.forClass(NeutralEnrichmentSchedulingPort.ScheduleCommand.class);verify(f.schedules).schedule(captor.capture());
        var c=captor.getValue();assertEquals(INPUT,c.inputObservationId());assertEquals(NOW.plusSeconds(1800),c.pins().inputRightsDeadline());assertEquals(2,c.pins().prospectiveAuthorizations().size());assertEquals(NeutralEnrichmentPins.CURRENT_PARSER,c.pins().parserVersion());
        verify(f.quota).withinQuota(OWNER,NOW);assertFalse(c.toString().contains("합성 식당"));
    }
    @Test void replayRestorationAndOrdinaryExistingSaveDoNotCreateRoots() {
        var f=new Fixture();assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(false,false)));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(false,true)));verifyNoInteractions(f.schedules,f.quota);
    }
    @Test void onlyStaleTerminalLeafAllowsAdoptedSuccessorAndItConsumesQuota() {
        var f=new Fixture();when(f.jobs.latestJob(any())).thenReturn(Optional.of(job(UUID.randomUUID(),Status.SKIPPED,Reason.STALE_TARGET)));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.CREATED,f.service.schedule(f.request(false,true)));verify(f.quota).withinQuota(OWNER,NOW);
        var denied=new Fixture();when(denied.jobs.latestJob(any())).thenReturn(Optional.of(job(UUID.randomUUID(),Status.READY,null)));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,denied.service.schedule(denied.request(true,true)));verifyNoInteractions(denied.schedules,denied.quota);
    }
    @Test void sameInputReusesExistingWithoutAnotherAdmission() {
        var f=new Fixture();when(f.jobs.latestJob(any())).thenReturn(Optional.of(job(INPUT,Status.PENDING,null)));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.EXISTING,f.service.schedule(f.request(true,true)));verifyNoInteractions(f.quota,f.schedules);
    }
    @Test void legacyPendingAndTerminalReplaysDoNotRequireCurrentParserAdmission() {
        for(var status:List.of(Status.PENDING,Status.READY,Status.PARTIAL,Status.FAILED,Status.SKIPPED)) {
            var f=new Fixture();f.currentReady=false;
            var reason=status==Status.FAILED||status==Status.PARTIAL?Reason.SOURCE_INCOMPLETE:status==Status.SKIPPED?Reason.STALE_TARGET:null;
            var existing=job(INPUT,status,reason);
            when(f.jobs.latestJob(any())).thenReturn(Optional.of(existing));
            assertEquals(ScheduleNeutralEnrichmentUseCase.Result.EXISTING,f.service.schedule(f.request(true,true)),status.name());
            verifyNoInteractions(f.quota,f.schedules);
        }
    }
    @Test void v31CannotCreateANewV2RootOrStaleSuccessor() {
        for(boolean successor:List.of(false,true)) {
            var f=new Fixture();f.currentReady=false;
            if(successor)when(f.jobs.latestJob(any())).thenReturn(Optional.of(job(UUID.randomUUID(),Status.SKIPPED,Reason.STALE_TARGET)));
            assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(!successor,true)));
            verifyNoInteractions(f.quota,f.schedules);
        }
    }
    @Test void legacyReadinessAndQueryRightsRemainRequiredForExistingJobs() {
        var unready=new Fixture();unready.ready=false;unready.currentReady=false;
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,unready.service.schedule(unready.request(true,true)));
        verifyNoInteractions(unready.input,unready.jobs,unready.quota,unready.schedules);
        var denied=new Fixture();denied.currentReady=false;
        when(denied.input.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.CAPABILITY_EXPIRED,null,NOW));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,denied.service.schedule(denied.request(true,true)));
        verifyNoInteractions(denied.jobs,denied.quota,denied.schedules);
    }
    @Test void absentOriginalQueryPermissionProducesNoJobOrQuotaUse() {
        var f=new Fixture();when(f.input.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,new ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울 종로구 종로 1",null,"FOOD",NOW.plusSeconds(60),Set.of()),NOW));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(true,true)));verifyNoInteractions(f.quota,f.schedules);
    }
    @Test void absentDestinationQueryPermissionProducesNoJob() {
        var f=new Fixture();when(f.config.profiles()).thenReturn(List.of(profile(false,Source.NAVER_PUBLIC_HTML)));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(true,true)));verifyNoInteractions(f.quota,f.schedules);
    }
    @Test void unavailableCapabilityOrBudgetPreservesTheBasicSave() {
        var f=new Fixture();f.ready=false;assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(true,true)));verifyNoInteractions(f.input,f.jobs,f.quota,f.schedules);
        f.ready=true;when(f.config.budget()).thenReturn(Optional.empty());assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(true,true)));verifyNoInteractions(f.schedules,f.quota);
    }
    @Test void exhaustedQuotaDoesNotReserveASuccessor() {
        var f=new Fixture();when(f.jobs.latestJob(any())).thenReturn(Optional.of(job(UUID.randomUUID(),Status.SKIPPED,Reason.STALE_TARGET)));when(f.quota.withinQuota(OWNER,NOW)).thenReturn(false);
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,f.service.schedule(f.request(false,true)));verifyNoInteractions(f.schedules);
    }
    @Test void actualInsertFailureEscapesAndCannotBeReportedAsSuccessfulSave() {
        var f=new Fixture();var failure=new IllegalStateException("synthetic transaction failure");when(f.schedules.schedule(any())).thenThrow(failure);
        assertSame(failure,assertThrows(IllegalStateException.class,()->f.service.schedule(f.request(true,true))));
    }
    @Test void firstSourceAttachmentCanCreateRootButCannotCreateSameValueSuccessor(){
        var f=new Fixture();assertEquals(ScheduleNeutralEnrichmentUseCase.Result.CREATED,f.service.schedule(f.request(true,false)));
        var capture=org.mockito.ArgumentCaptor.forClass(NeutralEnrichmentSchedulingPort.ScheduleCommand.class);verify(f.schedules).schedule(capture.capture());
        assertFalse(capture.getValue().newlyAdoptedObservation());
        var stale=new Fixture();when(stale.jobs.latestJob(any())).thenReturn(Optional.of(job(UUID.randomUUID(),Status.SKIPPED,Reason.STALE_TARGET)));
        assertEquals(ScheduleNeutralEnrichmentUseCase.Result.NONE,stale.service.schedule(stale.request(true,false)));verifyNoInteractions(stale.schedules,stale.quota);
    }
}
