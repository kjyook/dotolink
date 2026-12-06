package com.pinpop.savedplacecard.application.port.in.enrichmentintent;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface EnrichmentIntentUseCase {
    boolean available();
    List<Status> query(UUID owner, List<UUID> cardIds, long deadlineNanos);
    default List<DeferredStatus> queryDeferred(UUID owner,List<UUID> cardIds,long deadlineNanos) { throw new Rejected(Code.UNAVAILABLE); }
    record DeferredStatus(Status status,String waitState,Instant firstAcceptedAt,Instant jobAdmittedAt,
            Instant executionStartedAt,Instant executionDeadline,Instant terminalAt) { }
    default boolean deferredProductionEnabled() { return false; }
    default void requestRefresh(UUID owner,UUID cardId,String key,long deadlineNanos){throw new Rejected(Code.UNAVAILABLE);}
    Status retry(UUID owner, UUID cardId, long expectedGeneration, String idempotencyKey, long deadlineNanos);
    /** In the existing row-save transaction; never opens a transaction or calls a provider. */
    void recordSaved(UUID owner, UUID epoch, UUID cardId, UUID publicPlaceId, String digest, Instant rightsDeadline);
    /** Called by the automatic-save Worker inside its existing completion transaction. */
    default void recordAutomaticSave(UUID owner, UUID epoch, UUID cardId, UUID publicPlaceId,
            String digest, Instant rightsDeadline) {
        throw new Rejected(Code.UNAVAILABLE);
    }
    /** Called in the existing card soft-delete transaction; admitted shared jobs are not deleted. */
    void cancelPending(UUID owner,UUID cardId);
    enum State { NOT_REQUESTED, WAITING, ADMITTED, SATISFIED, NOT_QUEUED, EXPIRED, BLOCKED, FAILED, CANCELLED }
    enum Reason { BACKLOG_FULL, USER_ACTIVE_LIMIT, USER_HOURLY_LIMIT, USER_DAILY_LIMIT,
        GLOBAL_ACTIVE_LIMIT, GLOBAL_DAILY_LIMIT, READINESS_UNAVAILABLE, NEEDS_PLACE_RECONFIRMATION,
        ACCESS_DENIED, EPOCH_CHANGED, DEADLINE_EXCEEDED, PROVIDER_BLOCKED, JOB_FAILED, JOB_UNKNOWN, CARD_INACTIVE }
    enum JobState { PENDING, RUNNING, SUCCEEDED, PARTIAL, FAILED, UNKNOWN }
    record Status(UUID cardId, String generation, State state, JobState jobState, String textStatus, String imageStatus,
            Reason reason, Instant expiresAt, Instant nextCheckAt, Instant retryAfter, boolean canRetry, Instant evaluatedAt) { }
    enum Code { NOT_FOUND, UNAVAILABLE, ACCESS_DENIED, EPOCH_CHANGED, GENERATION_CONFLICT, IDEMPOTENCY_CONFLICT, RATE_LIMITED, REQUEST_INVALID }
    final class Rejected extends RuntimeException {
        private final Code code; private final int retryAfter;
        public Rejected(Code code) { this(code, 0); }
        public Rejected(Code code, int retryAfter) { super("enrichment intent rejected"); this.code = code; this.retryAfter = retryAfter; }
        public Code code() { return code; } public int retryAfterSeconds() { return retryAfter; }
    }
}
