package com.pinpop.placeenrichment.application.service.scheduling;

import java.util.*;
import java.util.function.BooleanSupplier;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.NeutralEnrichmentDispatch;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** No network, independent transaction or source mutation. Optional unavailability preserves the basic save. */
public final class ScheduleNeutralEnrichmentService implements ScheduleNeutralEnrichmentUseCase {
    private final NeutralEnrichmentConfigurationPort configuration;
    private final ReadNeutralEnrichmentInputUseCase inputs;
    private final NeutralEnrichmentJobPort jobs;
    private final NeutralEnrichmentSchedulingPort schedules;
    private final NeutralEnrichmentAdmissionPort quota;
    private final BooleanSupplier ready;
    private final BooleanSupplier currentParserReady;
    public ScheduleNeutralEnrichmentService(NeutralEnrichmentConfigurationPort configuration,ReadNeutralEnrichmentInputUseCase inputs,
            NeutralEnrichmentJobPort jobs,NeutralEnrichmentSchedulingPort schedules,NeutralEnrichmentAdmissionPort quota,BooleanSupplier ready) {
        this(configuration,inputs,jobs,schedules,quota,ready,ready);
    }
    public ScheduleNeutralEnrichmentService(NeutralEnrichmentConfigurationPort configuration,ReadNeutralEnrichmentInputUseCase inputs,
            NeutralEnrichmentJobPort jobs,NeutralEnrichmentSchedulingPort schedules,NeutralEnrichmentAdmissionPort quota,
            BooleanSupplier ready,BooleanSupplier currentParserReady) {
        this.configuration=Objects.requireNonNull(configuration); this.inputs=Objects.requireNonNull(inputs); this.jobs=Objects.requireNonNull(jobs);
        this.schedules=Objects.requireNonNull(schedules); this.quota=Objects.requireNonNull(quota); this.ready=Objects.requireNonNull(ready);
        this.currentParserReady=Objects.requireNonNull(currentParserReady);
    }
    @Override public Result schedule(Request request) {
        if(!configuration.admissionEnabled() || !request.rootEligible() && !request.newlyAdoptedObservation() || !ready.getAsBoolean()) return Result.NONE;
        var authority=inputs.read(new ReadNeutralEnrichmentInputUseCase.Request(request.ownerId(),request.dataEpoch(),request.ownerBindingId(),request.inputObservationId(),true));
        if(authority.state()!=ReadNeutralEnrichmentInputUseCase.State.AVAILABLE) return Result.NONE;
        var input=authority.input(); String address=input.roadAddress()!=null?"roadAddress":"lotAddress";
        if(!input.permitsQuery(Set.of("name",address))) return Result.NONE;
        var now=jobs.databaseNow(); var budget=configuration.budget().orElse(null);
        if(budget==null || !now.isBefore(budget.validUntil()) || !now.isBefore(input.rightsDeadline())) return Result.NONE;
        var registry=new EnumMap<Source,EnrichmentSourceProfile>(Source.class); configuration.profiles().forEach(p->registry.put(p.source(),p));
        var query=new NeutralEnrichmentDispatch(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,
            Map.of(Source.NAVER_PUBLIC_HTML,Set.of("name","address")),Set.of("name","address"),Set.of(),Set.of());
        if(!query.permits(registry,now)) return Result.NONE;
        var scope=new NeutralEnrichmentScope(request.ownerId(),request.dataEpoch(),request.ownerBindingId());
        var leaf=jobs.latestJob(scope).orElse(null);
        if(leaf==null && !request.rootEligible()) return Result.NONE;
        if(leaf!=null) {
            if(leaf.inputObservationId().equals(request.inputObservationId())) return Result.EXISTING;
            if(!request.newlyAdoptedObservation() || leaf.status()!=NeutralEnrichmentResult.Status.SKIPPED || leaf.terminalReason()!=NeutralEnrichmentResult.Reason.STALE_TARGET) return Result.NONE;
        }
        if(!currentParserReady.getAsBoolean() || !quota.withinQuota(request.ownerId(),now)) return Result.NONE;
        var profiles=new ArrayList<EnrichmentSourceProfile>(); profiles.add(registry.get(Source.NAVER_PUBLIC_HTML));
        var optional=registry.get(Source.TAVILY_WEB);
        if(optional!=null && optional.permitsQuery(List.of("name","address","missingFields"),now)
                && optional.permits(Capability.FETCH_PUBLIC_DOCUMENT,List.of("name","address"),now)
                && optional.capabilities().contains(Capability.DISPLAY_PROJECTION)) profiles.add(optional);
        var pins=new NeutralEnrichmentPins(NeutralEnrichmentResult.POLICY,NeutralEnrichmentPins.CURRENT_PARSER,NeutralEnrichmentPins.CURRENT_IMAGE,
            NeutralEnrichmentPins.CURRENT_DESCRIPTION,input.rightsDeadline(),profiles,budget);
        var result=schedules.schedule(new NeutralEnrichmentSchedulingPort.ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),scope,request.inputObservationId(),pins,request.newlyAdoptedObservation()));
        return switch(result.admission()) { case CREATED -> Result.CREATED; case EXISTING -> Result.EXISTING; case DECLINED -> Result.NONE; };
    }
}
