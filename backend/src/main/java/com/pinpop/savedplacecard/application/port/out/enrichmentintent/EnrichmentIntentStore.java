package com.pinpop.savedplacecard.application.port.out.enrichmentintent;

import java.time.Instant;
import java.util.*;

/** Every mutation is caller-transactional. Claims and admission must be separate transactions. */
public interface EnrichmentIntentStore {
    enum State { NOT_REQUESTED, WAITING, DEFERRED_CAPACITY, ADMITTED, SATISFIED, NOT_QUEUED, EXPIRED, BLOCKED, FAILED, CANCELLED }
    enum Reason { BACKLOG_FULL, USER_ACTIVE_LIMIT, USER_HOURLY_LIMIT, USER_DAILY_LIMIT,
        GLOBAL_ACTIVE_LIMIT, GLOBAL_DAILY_LIMIT, READINESS_UNAVAILABLE, NEEDS_PLACE_RECONFIRMATION,
        ACCESS_DENIED, EPOCH_CHANGED, DEADLINE_EXCEEDED, PROVIDER_BLOCKED, JOB_FAILED, JOB_UNKNOWN, CARD_INACTIVE }
    enum JobState { PENDING, RUNNING, SUCCEEDED, PARTIAL, FAILED, UNKNOWN }
    record Status(UUID cardId, String generation, State state, JobState jobState, String textStatus, String imageStatus,
            Reason reason, Instant expiresAt, Instant nextCheckAt, Instant retryAfter, boolean canRetry, Instant evaluatedAt) { }
    record Link(UUID epoch,UUID publicPlaceId,UUID jobId,UUID incarnation,long generation) { }
    enum Code { NOT_FOUND, GENERATION_CONFLICT }
    final class Failed extends RuntimeException { private final Code code; public Failed(Code code){super("intent persistence rejected");this.code=code;} public Code code(){return code;} }

    boolean ready();
    Instant now();
    void lockOwner(UUID owner);
    boolean lockDrainOwner(UUID owner);
    Optional<Intent> find(UUID owner, UUID card, UUID epoch, boolean lock);
    Optional<Intent> claimed(Claim claim);
    record AdmissionEvidence(Instant at, boolean scheduled) { }
    record ClaimedIntent(Intent intent, AdmissionEvidence admission) { }
    default Optional<ClaimedIntent> claimedForDrain(Claim claim) {
        return claimed(claim).map(intent->new ClaimedIntent(intent,null));
    }
    default Optional<ClaimedIntent> findForRetry(UUID owner,UUID card,UUID epoch){
        return find(owner,card,epoch,true).map(intent->new ClaimedIntent(intent,null));
    }
    boolean waitingCapacity(UUID owner);
    record Backlog(long waiting,long oldestMillis,Instant observedAt,long deferred,long oldestActiveMillis,
            long eligible,long oldestEligibleMillis,boolean dispatchReady) {
        public Backlog(long waiting,long oldestMillis,Instant observedAt) {
            this(waiting,oldestMillis,observedAt,0,oldestMillis,0,0,false);
        }
    }
    default Optional<Backlog> backlog() { return Optional.empty(); }
    void insert(Intent intent);
    void replace(Intent expected, Intent replacement);
    Optional<Claim> claim(Lane lane);
    Optional<RetryReceipt> retryReceipt(UUID owner, UUID card, byte[] key);
    Instant retryLimitedUntil(UUID owner, Instant now);
    void recordRetry(UUID owner, UUID epoch, byte[] key, byte[] body, Status response, boolean accepted, Instant now);
    void retainPriorJob(Intent intent);
    int cleanup(Instant now,int maximum);
    void cancelPending(UUID owner,UUID card);
    enum Lane { ADMISSION, OUTCOME, PROMOTION, CLEANUP }
    enum QueuePolicy { V1, DEFERRED_V2 }
    record Claim(UUID id, UUID owner, UUID card, UUID epoch, long generation, UUID token) { }
    record RetryReceipt(byte[] bodyDigest, UUID epoch, Status response, Instant expiresAt) {
        public RetryReceipt { bodyDigest = bodyDigest.clone(); }
        @Override public byte[] bodyDigest() { return bodyDigest.clone(); }
    }
    record Intent(UUID id, UUID owner, UUID card, UUID epoch, UUID publicPlace, long generation,
            UUID requestId, String digest, State state, Reason reason, Instant firstAcceptedAt, Instant expiresAt,
            Instant nextCheckAt, Instant retryAfter, int attempts, Link job, UUID claimToken, Instant leaseUntil,
            String textStatus, String imageStatus, boolean unresolved, Instant terminalConfirmedAt,
            Instant linkReleasedAt, Instant updatedAt, QueuePolicy queuePolicy, Instant jobAdmittedAt,
            Instant executionStartedAt, Instant executionDeadline, Instant terminalAt, String requestKind) {
        public Intent(UUID id, UUID owner, UUID card, UUID epoch, UUID publicPlace, long generation,
            UUID requestId, String digest, State state, Reason reason, Instant firstAcceptedAt, Instant expiresAt,
            Instant nextCheckAt, Instant retryAfter, int attempts, Link job, UUID claimToken, Instant leaseUntil,
            String textStatus, String imageStatus, boolean unresolved, Instant terminalConfirmedAt,
            Instant linkReleasedAt, Instant updatedAt) {
            this(id,owner,card,epoch,publicPlace,generation,requestId,digest,state,reason,firstAcceptedAt,expiresAt,
                nextCheckAt,retryAfter,attempts,job,claimToken,leaseUntil,textStatus,imageStatus,unresolved,
                terminalConfirmedAt,linkReleasedAt,updatedAt,QueuePolicy.V1,null,null,null,null,"SAVE");
        }
        public Intent(UUID id, UUID owner, UUID card, UUID epoch, UUID publicPlace, long generation,
            UUID requestId, String digest, State state, Reason reason, Instant firstAcceptedAt, Instant expiresAt,
            Instant nextCheckAt, Instant retryAfter, int attempts, Link job, UUID claimToken, Instant leaseUntil,
            String textStatus, String imageStatus, boolean unresolved, Instant terminalConfirmedAt,
            Instant linkReleasedAt, Instant updatedAt, QueuePolicy queuePolicy, Instant jobAdmittedAt,
            Instant executionStartedAt, Instant executionDeadline, Instant terminalAt) {
            this(id,owner,card,epoch,publicPlace,generation,requestId,digest,state,reason,firstAcceptedAt,expiresAt,
                nextCheckAt,retryAfter,attempts,job,claimToken,leaseUntil,textStatus,imageStatus,unresolved,
                terminalConfirmedAt,linkReleasedAt,updatedAt,queuePolicy,jobAdmittedAt,executionStartedAt,executionDeadline,terminalAt,"SAVE");
        }
        public Intent withRequestKind(String kind) {
            return new Intent(id,owner,card,epoch,publicPlace,generation,requestId,digest,state,reason,firstAcceptedAt,expiresAt,
                nextCheckAt,retryAfter,attempts,job,claimToken,leaseUntil,textStatus,imageStatus,unresolved,
                terminalConfirmedAt,linkReleasedAt,updatedAt,queuePolicy,jobAdmittedAt,executionStartedAt,executionDeadline,terminalAt,kind);
        }
        public boolean deferredPolicy() { return queuePolicy==QueuePolicy.DEFERRED_V2; }
        public boolean waiting() { return state==State.WAITING||state==State.DEFERRED_CAPACITY; }
        public boolean expired(Instant now) { return expiresAt!=null&&!now.isBefore(expiresAt); }
        public Intent {
            if (id == null || owner == null || card == null || epoch == null || publicPlace == null || generation < 1
                    || requestId == null || digest == null || !digest.matches("[0-9a-f]{64}") || state == null || state == State.NOT_REQUESTED
                    || firstAcceptedAt == null || queuePolicy == null
                    || queuePolicy==QueuePolicy.V1 && (expiresAt==null || expiresAt.isAfter(firstAcceptedAt.plusSeconds(86400)) || state==State.DEFERRED_CAPACITY)
                    || expiresAt!=null && expiresAt.isBefore(firstAcceptedAt)
                    || (executionStartedAt==null)!=(executionDeadline==null)
                    || executionStartedAt!=null && (jobAdmittedAt==null || executionStartedAt.isBefore(jobAdmittedAt) || !executionStartedAt.plusSeconds(1200).equals(executionDeadline))
                    || requestKind==null || !Set.of("SAVE","REFRESH").contains(requestKind)
                    || attempts < 0 || updatedAt == null
                    || (claimToken == null) != (leaseUntil == null)) throw new IllegalArgumentException("invalid enrichment intent");
        }
        @Override public String toString() { return "EnrichmentIntent[redacted]"; }
    }
}
