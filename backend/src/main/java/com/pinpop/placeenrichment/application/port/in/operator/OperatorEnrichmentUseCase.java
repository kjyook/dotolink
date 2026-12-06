package com.pinpop.placeenrichment.application.port.in.operator;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Authorized inventory and durable retry. This surface never runs provider work. */
public interface OperatorEnrichmentUseCase {
    int PAGE_LIMIT = 50;
    int SCAN_LIMIT = 200;
    int BATCH_LIMIT = 10;
    int REQUEST_BYTES = 16 * 1024;
    int RESPONSE_BYTES = 64 * 1024;

    /** Before reading a mutation body. The accepting transaction rechecks the same authority. */
    void authorizeSubmission(UUID actor);
    Page list(UUID actor, Filters filters);
    Detail detail(UUID actor, UUID publicPlaceId);
    Batch submit(UUID actor, String key, List<Selection> selections);
    Batch batch(UUID actor, UUID batchId);

    enum Filter { ALL, IMAGE_ONLY_FAILED, TEXT_FAILED, BOTH_FAILED, WAITING, RUNNING, EMPTY, NOT_REQUESTED, COMPLETE }
    enum TextStatus { PENDING, PROCESSING, RETRY_WAIT, READY, PARTIAL, EMPTY, FAILED, SKIPPED }
    enum ImageStatus { PENDING, PROCESSING, READY, EMPTY, FAILED, SKIPPED }
    enum Phase { IDLE, WAITING, RUNNING }
    enum Mode { FULL, PHOTO_REPAIR }
    enum Acceptance { ACCEPTED, ALREADY_QUEUED, SKIPPED }
    enum ProgressState { WAITING, ADMITTED, SATISFIED, FAILED, BLOCKED, CANCELLED, UNKNOWN, UNAVAILABLE }
    enum BlockReason {
        ALREADY_COMPLETE, ALREADY_QUEUED, STALE_SELECTION, SOURCE_NOT_ALLOWED, RIGHTS_REVOKED,
        UNKNOWN_EXECUTION, COOLDOWN, OPERATOR_BACKLOG_FULL, ADMISSION_PAUSED, WORKER_UNAVAILABLE,
        GLOBAL_CAPACITY, GLOBAL_QUOTA, EPOCH_CHANGED, OPERATOR_REVOKED, MISSING
    }
    enum Failure { FORBIDDEN, NOT_FOUND, INVALID_REQUEST, INVALID_CURSOR, INVALID_KEY, KEY_CONFLICT, KEY_EXPIRED, UNAVAILABLE }
    final class Rejected extends RuntimeException {
        private final Failure failure;
        public Rejected(Failure failure) { super(failure.name()); this.failure = failure; }
        public Failure failure() { return failure; }
    }

    record Filters(Filter status, String query, boolean retryableOnly, Instant updatedFrom, Instant updatedTo,
                   int limit, String cursor) {}
    record Selection(UUID publicPlaceId, String selectionVersion) {}
    record Terminal(TextStatus textStatus, ImageStatus imageStatus, String terminalAt, String terminalReason,
                    String retryAfter) {}
    record Row(UUID publicPlaceId, String name, String address, Filter status, TextStatus textStatus,
               ImageStatus imageStatus, int displayableImageCount, Phase currentPhase, BlockReason waitReason,
               String queuedAt, String startedAt, String imagePublishedAt, String terminalAt,
               String terminalReason, String retryAfter, boolean retryEligible, BlockReason retryBlockedReason,
               Mode expectedMode, String selectionVersion, Terminal lastTerminalSummary) {}
    record Page(List<Row> items, String nextCursor) {
        public Page { items = List.copyOf(items); }
    }
    record Detail(Row current, Terminal lastTerminalSummary, boolean traceAvailable) {}
    record Accepted(UUID publicPlaceId, Acceptance status, Mode mode, BlockReason reason, String retryAfter) {}
    record Progress(UUID publicPlaceId, ProgressState state, BlockReason reason, String queuedAt,
                    String startedAt, String terminalAt, String retryAfter, TextStatus textStatus, ImageStatus imageStatus) {}
    record Batch(UUID batchId, List<Accepted> acceptance, List<Progress> currentProgress) {
        public Batch {
            acceptance = List.copyOf(acceptance);
            currentProgress = List.copyOf(currentProgress);
        }
    }
}
