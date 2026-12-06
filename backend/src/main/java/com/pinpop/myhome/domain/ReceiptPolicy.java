package com.pinpop.myhome.domain;

import java.util.Objects;
import java.util.UUID;

/** No clock-based eviction: receipts and dedup tombstones live until owner cascade deletion.
 * This policy consumes a FRESH lookup made AFTER acquiring the common owner transaction lock.
 * An earlier miss is never execution authority. W3/W4 implement the lock and atomic commit.
 */
public final class ReceiptPolicy {
    public static final String RETENTION = "ACCOUNT_LIFETIME";
    public enum Action { EXECUTE_NEW, REPLAY, KEY_REUSED }
    public record Request(UUID ownerId, UUID requestId, AcornPolicy.Operation operation, String canonicalBodyDigest) {
        public Request {
            Objects.requireNonNull(ownerId); Objects.requireNonNull(requestId); Objects.requireNonNull(operation);
            if (requestId.version() != 4 || requestId.variant() != 2
                    || canonicalBodyDigest == null || !canonicalBodyDigest.matches("[a-f0-9]{64}"))
                throw new HomeRuleViolation(HomeRuleViolation.Reason.INVALID_REQUEST);
        }
    }
    /** T is the immutable stored terminal snapshot; replay must not rebuild it from current state. */
    public record Receipt<T>(Request request, T terminalSnapshot) {
        public Receipt { Objects.requireNonNull(request); Objects.requireNonNull(terminalSnapshot); }
    }
    public record Decision<T>(Action action, T terminalSnapshot) {}
    private ReceiptPolicy() {}
    public static <T> Decision<T> afterOwnerLock(Request request, Receipt<T> freshlyRead) {
        Objects.requireNonNull(request);
        if (freshlyRead == null) return new Decision<>(Action.EXECUTE_NEW, null);
        if (!freshlyRead.request().ownerId().equals(request.ownerId()) || !freshlyRead.request().requestId().equals(request.requestId()))
            throw new IllegalArgumentException("Receipt lookup identity mismatch");
        return freshlyRead.request().operation() == request.operation()
                && freshlyRead.request().canonicalBodyDigest().equals(request.canonicalBodyDigest())
                ? new Decision<>(Action.REPLAY, freshlyRead.terminalSnapshot()) : new Decision<>(Action.KEY_REUSED, null);
    }
}
