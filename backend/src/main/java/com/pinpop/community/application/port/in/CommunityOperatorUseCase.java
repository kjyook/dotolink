package com.pinpop.community.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Operator review of reported community content (existing {@code SUPPORT_MANAGE}). USER targets are addressed by an opaque
 * {@code subjectId} (the oldest open report of that user), never by an owner ID.
 */
public interface CommunityOperatorUseCase {
    enum Action { RESTORE, REMOVE, DISMISS }

    record Item(String targetKind, UUID targetId, String state, int reportCount, Map<String, Integer> reasons, Instant lastReportedAt,
            String snapshot, String authorDisplayName) {
        public Item { reasons = Map.copyOf(reasons); }
        @Override public String toString() { return "CommunityReportItem[redacted]"; }
    }

    record Queue(Instant serverTime, List<Item> items, String nextCursor) { public Queue { items = List.copyOf(items); } }

    /** Throws {@code NOT_FOUND} when the community is closed, before any request decoding. */
    default void requireAvailable() { }

    Queue reports(UUID actor, String cursor);

    /** {@code requestId} is the UUID part of the {@code support-v1} Idempotency-Key; a replay with the same decision is a no-op. */
    void moderate(UUID actor, UUID requestId, String targetKind, UUID targetId, Action action);

    final class Failure extends RuntimeException {
        public enum Code {
            INVALID_REQUEST(400), INVALID_IDEMPOTENCY_KEY(400), OPERATOR_FORBIDDEN(403), NOT_FOUND(404), IDEMPOTENCY_KEY_REUSED(409),
            TEMPORARILY_UNAVAILABLE(503);
            private final int status;
            Code(int status) { this.status = status; }
            public int status() { return status; }
        }
        private final Code code;
        public Failure(Code code) { super(code.name(), null, false, false); this.code = code; }
        public Code code() { return code; }
    }
}
