package com.pinpop.savedplacecard.application.port.out.enrichmentintent;

import java.time.Instant;

/** Only closed enum outcomes and aggregates cross this boundary. */
public interface EnrichmentIntentTelemetry {
    enum RowOutcome { SAVED, ALREADY_SAVED, REJECTED, NOT_ATTEMPTED, UNKNOWN, ABORTED }
    enum Latency { ADMISSION, COMPLETION }
    enum Timing { INTENT_QUEUE, INTENT_IMAGE_READY, ALREADY_AVAILABLE, INTENT_TERMINAL }
    enum Retry { ACCEPTED, REUSED, REPLAY, REJECTED }
    enum Operation { QUERY, RETRY, DRAIN, BACKLOG }
    enum RetryReason { NOT_FOUND, UNAVAILABLE, ACCESS_DENIED, EPOCH_CHANGED, GENERATION_CONFLICT, IDEMPOTENCY_CONFLICT, RATE_LIMITED, REQUEST_INVALID }
    enum RowReason { REQUEST_INVALID, IDEMPOTENCY_CONFLICT, SOURCE_INFORMATION_CHANGED, IDENTITY_SELECTION_CHANGED, IDENTITY_CONFLICT,
        PLACE_DATA_EPOCH_EXPIRED, PLACE_CAPABILITY_UNAVAILABLE, PROOF_INVALID, PROOF_EXPIRED, CATEGORY_POLICY_CHANGED, PAYLOAD_TOO_LARGE,
        TOKEN_INVALID, SNAPSHOT_EXPIRED, IMPORT_ACCESS_DENIED, EPOCH_CHANGED, DEADLINE_EXCEEDED, UNAVAILABLE }
    default boolean observesBacklog() { return false; }
    default void backlog(long waiting, long oldestMillis, Instant observedAt) { }
    default void backlog(EnrichmentIntentStore.Backlog value) {
        backlog(value.waiting(),value.oldestMillis(),value.observedAt());
    }
    default void backlogUnavailable() { }
    default void transition(EnrichmentIntentStore.State state, EnrichmentIntentStore.Reason reason) { }
    default void latency(Latency stage, long elapsedMillis) { }
    default void timing(Timing stage, java.time.Duration elapsed) { }
    default void retry(Retry outcome, RetryReason reason) { }
    default void failure(Operation operation) { }
    default void row(RowOutcome outcome, RowReason reason, long elapsedNanos) { }
    static EnrichmentIntentTelemetry noop() { return new EnrichmentIntentTelemetry() { }; }
    static EnrichmentIntentTelemetry safe(EnrichmentIntentTelemetry target) {
        return new EnrichmentIntentTelemetry() {
            private void emit(Runnable action) { try { action.run(); } catch (RuntimeException ignored) { } }
            public boolean observesBacklog() { try { return target.observesBacklog(); } catch (RuntimeException ignored) { return false; } }
            public void backlog(long count, long age, Instant at) { emit(() -> target.backlog(count, age, at)); }
            public void backlog(EnrichmentIntentStore.Backlog value) { emit(() -> target.backlog(value)); }
            public void backlogUnavailable() { emit(target::backlogUnavailable); }
            public void transition(EnrichmentIntentStore.State state, EnrichmentIntentStore.Reason reason) { emit(() -> target.transition(state, reason)); }
            public void latency(Latency stage, long millis) { emit(() -> target.latency(stage, millis)); }
            public void timing(Timing stage, java.time.Duration elapsed) { emit(() -> target.timing(stage,elapsed)); }
            public void retry(Retry outcome, RetryReason reason) { emit(() -> target.retry(outcome, reason)); }
            public void failure(Operation operation) { emit(() -> target.failure(operation)); }
            public void row(RowOutcome outcome, RowReason reason, long nanos) { emit(() -> target.row(outcome, reason, nanos)); }
        };
    }
}
