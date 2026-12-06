package com.pinpop.placeenrichment.application.port.out.persistence;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess.Observation;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.math.BigDecimal;
import java.util.*;
public interface SharedEnrichmentWorkerStore {
    record Call(UUID id,int ordinal,NeutralEnrichmentCall.Operation operation,String state,BigDecimal reserved,BigDecimal actual,Observation observation) {
        public BigDecimal accounted(){return actual==null?reserved:actual;}
    }
    Optional<SharedEnrichmentStore.Job> findJob(UUID id,boolean lock);
    Optional<SharedEnrichmentStore.Job> claim(UUID id);
    boolean owns(SharedEnrichmentStore.Job job);
    default boolean progressive(SharedEnrichmentStore.Job job) { return false; }
    default boolean publishProgress(SharedEnrichmentStore.Job job,
            com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.TextStage stage,
            NeutralEnrichmentResult result, List<SharedEnrichmentSourceProfile> current,
            Map<EnrichmentSourceProfile.Source, Set<String>> descriptionFields) {
        throw new IllegalStateException("progressive publication unavailable");
    }
    List<Call> calls(UUID jobId);
    /** Exact live owner with no attempts, image run or text publication for this job. */
    default boolean retryableBeforeReservation(SharedEnrichmentStore.Job job){return false;}
    Optional<Call> reserve(SharedEnrichmentStore.Job job,NeutralEnrichmentCall.Operation operation);
    boolean dispatch(SharedEnrichmentStore.Job job,UUID callId);
    boolean complete(SharedEnrichmentStore.Job job,UUID callId,Observation observation,BigDecimal actual);
    /** Current-fence CAS only; a dispatched or uncertain call must never become confirmed zero. */
    default boolean cancelUndispatchedPermitTimeout(SharedEnrichmentStore.Job job,UUID callId,long durationMillis){return false;}
    boolean publishText(SharedEnrichmentStore.Job job,NeutralEnrichmentResult result,List<SharedEnrichmentSourceProfile> current);
    default boolean publishText(SharedEnrichmentStore.Job job,NeutralEnrichmentResult result,List<SharedEnrichmentSourceProfile> current,
            Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields){
        if(!descriptionFields.isEmpty())throw new IllegalStateException("description provenance unsupported");
        return publishText(job,result,current);
    }
    boolean finishImages(SharedEnrichmentStore.Job job,String status);
    default boolean finishImages(SharedEnrichmentStore.Job job,String status,NeutralEnrichmentResult.Reason reason){return false;}
    int supervise();
    default int supervise(java.util.function.Consumer<SharedEnrichmentStore.Job> terminal){return supervise();}
}
