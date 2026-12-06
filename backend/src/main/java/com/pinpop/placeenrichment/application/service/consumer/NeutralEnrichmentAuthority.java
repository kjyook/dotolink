package com.pinpop.placeenrichment.application.service.consumer;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason;

/** Called in a short transaction. Owner/binding locks always precede the job lock. */
public final class NeutralEnrichmentAuthority {
    private final ReadNeutralEnrichmentInputUseCase input;
    private final NeutralEnrichmentConfigurationPort configuration;
    private final NeutralEnrichmentJobPort jobs;
    public NeutralEnrichmentAuthority(ReadNeutralEnrichmentInputUseCase input,
            NeutralEnrichmentConfigurationPort configuration, NeutralEnrichmentJobPort jobs) {
        this.input=Objects.requireNonNull(input);this.configuration=Objects.requireNonNull(configuration);this.jobs=Objects.requireNonNull(jobs);
    }
    public Check check(NeutralEnrichmentJob job, boolean lock) {
        var scope=job.scope();
        var current=input.read(new ReadNeutralEnrichmentInputUseCase.Request(scope.ownerId(),scope.dataEpoch(),
            scope.ownerBindingId(),job.inputObservationId(),lock));
        if(current.state()!=ReadNeutralEnrichmentInputUseCase.State.AVAILABLE)
            return new Check(null,Reason.valueOf(current.state().name()));
        Instant now=jobs.databaseNow();
        if(!now.isBefore(job.pins().inputRightsDeadline()) || !now.isBefore(current.input().rightsDeadline()))
            return new Check(null,Reason.CAPABILITY_EXPIRED);
        for(var used:jobs.sourceUses(job.id())) if(!current(used.profile(),now)
                || !used.profile().capabilities().contains(EnrichmentSourceProfile.Capability.DISPLAY_PROJECTION))
            return new Check(null,Reason.CAPABILITY_EXPIRED);
        return new Check(current.input(),null);
    }
    public boolean current(EnrichmentSourceProfile pin,Instant now) {
        return pin.activeAt(now) && configuration.profiles().stream().anyMatch(value->value.equals(pin));
    }
    public record Check(ReadNeutralEnrichmentInputUseCase.Input input,Reason reason) {
        public Check { if((input==null)==(reason==null)) throw new IllegalArgumentException("invalid neutral authority"); }
        public boolean allowed() { return reason==null; }
        @Override public String toString() { return "NeutralAuthority["+(allowed()?"AVAILABLE":reason)+"]"; }
    }
}
