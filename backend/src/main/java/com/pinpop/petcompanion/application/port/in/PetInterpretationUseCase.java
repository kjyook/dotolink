package com.pinpop.petcompanion.application.port.in;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * {@code GET /api/v1/pet/quota} and {@code POST /api/v1/pet/interpretations}. Success bodies are the exact wire JSON
 * ({@code pet-quota.v1}, {@code pet-interpretation.v1}); an interpretation body is also the replayed terminal body.
 */
public interface PetInterpretationUseCase {
    /** The gate opens before {@code precheck} validates the HTTP request, so a closed gate always answers 503. */
    byte[] quota(UUID owner, Precheck precheck);

    /** The gate opens before {@code reader} decodes the body; nothing is read while the gate is closed. */
    byte[] interpret(UUID owner, RequestReader reader);

    @FunctionalInterface
    interface Precheck {
        /** @throws Rejected for an invalid request */
        void check();
    }

    @FunctionalInterface
    interface RequestReader {
        /** @throws Rejected for an invalid or oversized request */
        Request read();
    }

    /** {@code requestId} is a UUIDv4; {@code text} is the raw question, normalized by the service. */
    record Request(UUID requestId, String text) {
        public Request {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(text, "text");
            if (requestId.version() != 4) throw new IllegalArgumentException("requestId must be a UUIDv4");
        }
        @Override public String toString() { return "Request[<redacted>]"; }
    }

    enum Code {
        INVALID_REQUEST(400, false), INSUFFICIENT_ACORNS(402, false), IDEMPOTENCY_KEY_REUSED(409, false),
        QUESTION_IN_PROGRESS(409, true), ACTIVITY_SYNC_PENDING(409, true), BALANCE_LIMIT(409, false),
        REQUEST_TOO_LARGE(413, false), PET_DAILY_LIMIT(429, false), PET_UNAVAILABLE(503, true);

        private final int status;
        private final boolean retryable;

        Code(int status, boolean retryable) { this.status = status; this.retryable = retryable; }

        public int status() { return status; }
        public boolean retryable() { return retryable; }
    }

    final class Rejected extends RuntimeException {
        private final Code code;
        private final long balance;
        private final Instant resetsAt;

        public Rejected(Code code) { this(code, -1, null); }

        public Rejected(Code code, long balance, Instant resetsAt) {
            super(Objects.requireNonNull(code, "code").name(), null, false, false);
            if (code == Code.INSUFFICIENT_ACORNS && (balance < 0 || balance >= 10)) throw new IllegalArgumentException("insufficient balance");
            if (code == Code.PET_DAILY_LIMIT && resetsAt == null) throw new IllegalArgumentException("daily limit needs resetsAt");
            this.code = code;
            this.balance = balance;
            this.resetsAt = resetsAt;
        }

        public Code code() { return code; }
        public long balance() { return balance; }
        public Instant resetsAt() { return resetsAt; }
    }
}
