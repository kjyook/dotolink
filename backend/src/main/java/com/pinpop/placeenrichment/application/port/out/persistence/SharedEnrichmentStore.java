package com.pinpop.placeenrichment.application.port.out.persistence;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.Input;
import java.time.Instant;
import java.util.*;
/** Every mutation requires a caller-owned short transaction. No provider I/O belongs here. */
public interface SharedEnrichmentStore {
    record Root(UUID id,UUID epoch,UUID publicPlaceId,String tupleDigest,Input input,UUID incarnation,long generation,long revision,UUID activeJob,
                UUID snapshot,UUID imageRun,Instant retryAfter,Instant suppressedAt) {}
    record Job(UUID id,UUID rootId,UUID epoch,Input input,UUID incarnation,long generation,long fence,UUID token,
               String textStatus,String imageStatus,Instant requestedAt,Instant deadline,Instant terminalAt,
               List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,String executionProfile,String photoExecutionPolicy,String jobKind,UUID reusedSnapshotId,
               String originTraceparent,String terminalReason,Instant retryAfter,Instant currentImagePublishedAt) {
        public Job(UUID id,UUID rootId,UUID epoch,Input input,UUID incarnation,long generation,long fence,UUID token,
                String textStatus,String imageStatus,Instant requestedAt,Instant deadline,Instant terminalAt,
                List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,String executionProfile,
                String photoExecutionPolicy,String jobKind,UUID reusedSnapshotId) {
            this(id,rootId,epoch,input,incarnation,generation,fence,token,textStatus,imageStatus,requestedAt,deadline,
                terminalAt,profiles,budget,executionProfile,photoExecutionPolicy,jobKind,reusedSnapshotId,null,null,null,null);
        }
        /** Historical fixtures and NULL persisted rows retain V2; new admission supplies an explicit pin. */
        public Job(UUID id,UUID rootId,UUID epoch,Input input,UUID incarnation,long generation,long fence,UUID token,
                String textStatus,String imageStatus,Instant requestedAt,Instant deadline,Instant terminalAt,
                List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget) {
            this(id,rootId,epoch,input,incarnation,generation,fence,token,textStatus,imageStatus,requestedAt,deadline,terminalAt,profiles,budget,null);
        }
        public Job(UUID id,UUID rootId,UUID epoch,Input input,UUID incarnation,long generation,long fence,UUID token,
                String textStatus,String imageStatus,Instant requestedAt,Instant deadline,Instant terminalAt,
                List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,String executionProfile) {
            this(id,rootId,epoch,input,incarnation,generation,fence,token,textStatus,imageStatus,requestedAt,deadline,terminalAt,profiles,budget,executionProfile,null,null,null);
        }
        public boolean reliablePhotos(){return SharedPhotoExecution.reliable(photoExecutionPolicy);}
        public boolean scopedPhotoRecovery(){return SharedPhotoExecution.SCOPED_POLICY.equals(photoExecutionPolicy)||deferredExecution();}
        public boolean deferredExecution(){return SharedPhotoExecution.DEFERRED_POLICY.equals(photoExecutionPolicy);}
        public Instant executionStartedAt(){return deferredExecution()&&deadline!=null?deadline.minus(SharedPhotoExecution.TOTAL):null;}
        public boolean photoRepair(){return "PHOTO_REPAIR".equals(jobKind);}
        public Job { SharedPhotoExecution.validate(photoExecutionPolicy,jobKind,reusedSnapshotId,terminalAt,requestedAt,deadline,textStatus); profiles=List.copyOf(profiles); SharedJointExecution.joint(executionProfile); }
        @Override public String toString(){return "SharedEnrichmentJob[redacted]";}
    }
    record StoredReceipt(UUID cardId,String digest,Receipt value) {}
    default com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.ReadLease beginRead(){return ()->{};}
    Instant now();
    boolean ready();
    default boolean jointReady(){return false;}
    default boolean minimalReady(){return false;}
    default boolean reviewReady(){return false;}
    default boolean photoReady(){return false;}
    default boolean scopedPhotoReady(){return false;}
    default boolean photoWorkerReady(){return false;}
    /** Usable current graph and no usable current image, evaluated under the admission lock. */
    default boolean photoRepairEligible(Root root,List<SharedEnrichmentSourceProfile> current,Instant now){return false;}
    default boolean repairTextCurrent(Root root, List<SharedEnrichmentSourceProfile> current, Instant now,
            boolean requireDescription) { return false; }
    default int displayablePhotoCount(Root root, List<SharedEnrichmentSourceProfile> current, Instant now) { return 0; }
    default Optional<Instant> photoRetryAfter(Root root){return Optional.ofNullable(root.retryAfter());}
    default Job scheduleReliable(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,boolean repair){throw new IllegalStateException("shared photo execution unavailable");}
    default boolean deferredReady(){return false;}
    default boolean readyCapacity(){return false;}
    default Job scheduleDeferred(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,boolean repair){throw new IllegalStateException("deferred execution unavailable");}
    enum OperatorJob { LEGACY_PHOTO, PHOTO_REPAIR, FULL }
    default boolean operatorReadyCapacity() { return false; }
    default int operatorOutstanding() { return operatorOutstandingExcept(null); }
    /** Exclude an untracked operator-origin job only when this transaction is attaching its replacement tracking row. */
    default int operatorOutstandingExcept(UUID joiningJob) { throw new IllegalStateException("operator admission unavailable"); }
    default Job scheduleOperator(Root root, List<SharedEnrichmentSourceProfile> profiles,
            NeutralEnrichmentBudget budget, OperatorJob mode) {
        throw new IllegalStateException("operator admission unavailable");
    }
    default boolean unresolvedExecution(Root root){return false;}
    boolean maintenanceHealthy();
    void lockAdmission(UUID publicPlaceId);
    /** The same transaction already acquired the policy, global and epoch locks. */
    default void lockPlaceAfterAdmission(UUID publicPlaceId) { lockAdmission(publicPlaceId); }
    Optional<StoredReceipt> receipt(Request request);
    Optional<Root> root(UUID epoch,UUID publicPlaceId,boolean lock);
    default Map<UUID,Root> roots(UUID epoch,List<UUID> ids){
        var result=new HashMap<UUID,Root>();for(var id:ids)root(epoch,id,false).ifPresent(value->result.put(id,value));return result;
    }
    record InventoryState(boolean freshText,int displayableImages,boolean unresolved) {}
    default Map<UUID,InventoryState> inventoryStates(List<Root> roots,List<SharedEnrichmentSourceProfile> profiles,Instant now){
        var result=new HashMap<UUID,InventoryState>();
        for(var root:roots)result.put(root.id(),new InventoryState(repairTextCurrent(root,profiles,now,false),displayablePhotoCount(root,profiles,now),unresolvedExecution(root)));
        return result;
    }
    Root createRoot(UUID epoch,Input input);
    Root reconfirmInput(Root root,Input input);
    Optional<Job> active(UUID publicPlaceId);
    Job schedule(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget);
    void removePrivateCardReceipts(UUID owner,UUID card);
    void recordReceipt(Request request,Receipt receipt,UUID jobId,boolean charged);
    Optional<Instant> freshUntil(Root root,List<SharedEnrichmentSourceProfile> current,Instant now);
}
