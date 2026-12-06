package com.pinpop.extraction.infrastructure.observability;

import com.pinpop.extraction.application.port.out.CleanupStatus;

/** Closed, identifier-free facts. Invocation is not proof of remote receipt or billable work. */
public final class ProviderExecutionDetail {
    private ProviderExecutionDetail() { }
    public enum Invocation { NOT_EVALUATED, NOT_INVOKED, INVOKED }
    public enum Flag { YES, NO }
    public enum Failure {
        NONE, NOT_EVALUATED, NOT_STARTED, BEFORE_SUBMISSION_INTERRUPTED,
        CONNECT_TIMEOUT, EXCHANGE_TIMEOUT, CONNECT_ERROR, DNS_ERROR, TLS_ERROR,
        IO_ERROR, INTERRUPTED, UNCLASSIFIED_TRANSPORT, HTTP_NON_2XX,
        RESPONSE_FRAMING_INVALID, RESPONSE_TOO_LARGE, RESPONSE_JSON_INVALID,
        RESPONSE_DATA_INVALID, RESPONSE_RUN_ID_INVALID, KNOWN_ID_INVALID_RUN
    }
    public enum CleanupDisposition {
        NOT_APPLICABLE, NOT_ATTEMPTED_NO_RUN_ID, NOT_ATTEMPTED_UNCONFIRMED,
        ATTEMPTED_SUCCEEDED, ATTEMPTED_FAILED, ATTEMPTED_UNCONFIRMED
    }
    public enum CleanupReason {
        NONE, OTHER, PROVIDER_CLEANUP_FAILED, PROVIDER_CLEANUP_UNCONFIRMED;
        public static CleanupReason from(String code) {
            if (code == null) return NONE;
            if (code.equals("PROVIDER_CLEANUP_FAILED")) return PROVIDER_CLEANUP_FAILED;
            if (code.equals("PROVIDER_CLEANUP_UNCONFIRMED")) return PROVIDER_CLEANUP_UNCONFIRMED;
            return OTHER;
        }
    }
    public record Create(Invocation invocation, Failure failure, Flag runIdKnown,
            Integer httpStatus, Long elapsedMillis, Flag elapsedSaturated,
            Long requestTimeoutMillis, Long connectTimeoutMillis) {
        public Create {
            if (invocation == null || failure == null || runIdKnown == null || elapsedSaturated == null)
                throw new IllegalArgumentException("closed create fields required");
            bounded(elapsedMillis, 60000); bounded(requestTimeoutMillis, 60000); bounded(connectTimeoutMillis, 60000);
            if (httpStatus != null && (httpStatus < 100 || httpStatus > 599))
                throw new IllegalArgumentException("invalid HTTP status");
            if (invocation != Invocation.INVOKED && (httpStatus != null || elapsedMillis != null
                    || elapsedSaturated != Flag.NO || runIdKnown == Flag.YES))
                throw new IllegalArgumentException("non-invoked create cannot carry response facts");
            if (invocation == Invocation.NOT_EVALUATED && (failure != Failure.NOT_EVALUATED
                    || requestTimeoutMillis != null || connectTimeoutMillis != null))
                throw new IllegalArgumentException("unevaluated create cannot carry evaluated facts");
            if (invocation == Invocation.INVOKED && (failure == Failure.NOT_STARTED || failure == Failure.NOT_EVALUATED)
                    || invocation == Invocation.NOT_INVOKED && failure != Failure.NOT_STARTED && failure != Failure.BEFORE_SUBMISSION_INTERRUPTED)
                throw new IllegalArgumentException("create failure must match invocation phase");
            if (failure == Failure.KNOWN_ID_INVALID_RUN && runIdKnown != Flag.YES
                    || failure == Failure.HTTP_NON_2XX && (httpStatus == null || httpStatus >= 200 && httpStatus < 300))
                throw new IllegalArgumentException("create failure and response facts must agree");
            if (elapsedSaturated == Flag.YES && !Long.valueOf(60000).equals(elapsedMillis))
                throw new IllegalArgumentException("saturation requires bounded elapsed");
        }
        public static Create notEvaluated() {
            return new Create(Invocation.NOT_EVALUATED, Failure.NOT_EVALUATED, Flag.NO,
                    null, null, Flag.NO, null, null);
        }
    }
    public record Cleanup(CleanupDisposition disposition, CleanupStatus outcome, CleanupReason reason,
            int controlInvocations, int deleteInvocations, Flag countsSaturated) {
        public Cleanup {
            if (disposition == null || reason == null || countsSaturated == null
                    || controlInvocations < 0 || controlInvocations > 1000
                    || deleteInvocations < 0 || deleteInvocations > 1000)
                throw new IllegalArgumentException("invalid closed cleanup facts");
            boolean invoked = controlInvocations + deleteInvocations > 0;
            boolean attempted = switch (disposition) {
                case ATTEMPTED_SUCCEEDED, ATTEMPTED_FAILED, ATTEMPTED_UNCONFIRMED -> true;
                default -> false;
            };
            if (attempted != invoked) throw new IllegalArgumentException("cleanup disposition must match invocations");
            if (disposition == CleanupDisposition.NOT_APPLICABLE && outcome != CleanupStatus.NOT_APPLICABLE
                    || disposition == CleanupDisposition.ATTEMPTED_SUCCEEDED && outcome != CleanupStatus.SUCCEEDED
                    || disposition == CleanupDisposition.ATTEMPTED_FAILED && outcome != CleanupStatus.FAILED)
                throw new IllegalArgumentException("cleanup disposition must match evaluated outcome");
            if (disposition == CleanupDisposition.NOT_APPLICABLE && reason != CleanupReason.NONE
                    || disposition == CleanupDisposition.ATTEMPTED_SUCCEEDED && reason != CleanupReason.NONE
                    || disposition == CleanupDisposition.NOT_ATTEMPTED_NO_RUN_ID && outcome != CleanupStatus.FAILED
                    || (disposition == CleanupDisposition.NOT_ATTEMPTED_UNCONFIRMED || disposition == CleanupDisposition.ATTEMPTED_UNCONFIRMED)
                            && outcome != null && outcome != CleanupStatus.FAILED)
                throw new IllegalArgumentException("cleanup phase and reason must agree");
            if (countsSaturated == Flag.YES && controlInvocations < 1000 && deleteInvocations < 1000)
                throw new IllegalArgumentException("saturation requires bounded count");
        }
    }
    private static void bounded(Long value, long max) {
        if (value != null && (value < 0 || value > max)) throw new IllegalArgumentException("numeric fact out of range");
    }
}
