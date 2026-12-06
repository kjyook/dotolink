package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.function.LongSupplier;
import javax.net.ssl.SSLException;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.*;

/** Mutable only within one acquisition; header callbacks cannot amend a frozen terminal fact. */
final class CreateRequestDiagnostics implements ApifyTransportObservation {
    private final LongSupplier clock;
    private boolean invoked;
    private boolean evaluated;
    private boolean frozen;
    private boolean unavailable;
    private Long started;
    private Integer status;
    private Long timeout;
    private Long connectTimeout;
    private boolean knownId;
    private Failure failure = Failure.NOT_STARTED;
    private ProviderExecutionDetail.Create completed;
    CreateRequestDiagnostics(LongSupplier clock) { this.clock = clock; }
    synchronized void begin() { if (!frozen) evaluated = true; }
    synchronized void requestTimeout(Duration value) { if (!frozen) timeout = millis(value); }
    @Override public synchronized void invoked() {
        if (!frozen && !invoked) { evaluated = true; invoked = true; failure = Failure.NONE;
            try { started = clock.getAsLong(); } catch (RuntimeException ignored) { unavailable = true; } }
    }
    @Override public synchronized void headers(int value) {
        if (!frozen && value >= 100 && value <= 599) status = value;
    }
    @Override public synchronized void connectTimeout(Duration value) { if (!frozen) connectTimeout = millis(value); }
    synchronized void knownId() { if (!frozen) knownId = true; }
    synchronized void failure(Failure value) { if (!frozen) failure = value; }
    synchronized void failed(Throwable value) {
        if (!frozen && (failure == Failure.NONE || failure == Failure.NOT_STARTED)) {
            try { failure = !invoked && !(value instanceof JdkApifyHttpTransport.BeforeSubmissionInterruptedException)
                    ? Failure.NOT_STARTED : classify(value); } catch (RuntimeException ignored) { unavailable = true; }
        }
    }
    synchronized void freeze() {
        if (frozen) return;
        try {
            if (unavailable || !evaluated) { completed = ProviderExecutionDetail.Create.notEvaluated(); return; }
            Long elapsed = started == null ? null : Math.max(0L, (clock.getAsLong() - started) / 1_000_000L);
            completed = new ProviderExecutionDetail.Create(invoked ? Invocation.INVOKED : Invocation.NOT_INVOKED,
                    failure, knownId ? Flag.YES : Flag.NO, status,
                    elapsed == null ? null : Math.min(60000L, elapsed),
                    elapsed != null && elapsed > 60000L ? Flag.YES : Flag.NO, timeout, connectTimeout);
        } catch (RuntimeException unavailable) { completed = ProviderExecutionDetail.Create.notEvaluated(); }
        finally { frozen = true; }
    }
    synchronized ProviderExecutionDetail.Create snapshot() {
        freeze();
        return completed;
    }
    private static Long millis(Duration duration) {
        if (duration == null || duration.isNegative() || duration.isZero()) return null;
        try {
            long value = duration.toMillis();
            if (!duration.equals(Duration.ofMillis(value))) value = Math.addExact(value, 1);
            return value <= 60000 ? value : null;
        } catch (ArithmeticException unavailable) { return null; }
    }
    static Failure classify(Throwable error) {
        // A bounded typed cause walk handles JDK wrappers; no message/class-name matching.
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        Failure best = Failure.UNCLASSIFIED_TRANSPORT;
        int priority = Integer.MAX_VALUE;
        for (int i = 0; error != null && i < 8 && seen.add(error); i++) {
            Failure found = null; int rank = Integer.MAX_VALUE;
            if (error instanceof JdkApifyHttpTransport.BeforeSubmissionInterruptedException) { found = Failure.BEFORE_SUBMISSION_INTERRUPTED; rank = 0; }
            else if (error instanceof HttpConnectTimeoutException) { found = Failure.CONNECT_TIMEOUT; rank = 1; }
            else if (error instanceof HttpTimeoutException) { found = Failure.EXCHANGE_TIMEOUT; rank = 2; }
            else if (error instanceof UnknownHostException) { found = Failure.DNS_ERROR; rank = 3; }
            else if (error instanceof SSLException) { found = Failure.TLS_ERROR; rank = 4; }
            else if (error instanceof ConnectException) { found = Failure.CONNECT_ERROR; rank = 5; }
            else if (error instanceof InterruptedException) { found = Failure.INTERRUPTED; rank = 6; }
            else if (error instanceof ResponseTooLargeException) { found = Failure.RESPONSE_TOO_LARGE; rank = 7; }
            else if (error instanceof ApifyProtocolException) { found = Failure.RESPONSE_FRAMING_INVALID; rank = 8; }
            else if (error instanceof UnclassifiedTransportException) { found = Failure.UNCLASSIFIED_TRANSPORT; rank = 9; }
            else if (error instanceof IOException) { found = Failure.IO_ERROR; rank = 10; }
            if (rank < priority) { best = found; priority = rank; }
            error = error.getCause();
        }
        return best;
    }
}
