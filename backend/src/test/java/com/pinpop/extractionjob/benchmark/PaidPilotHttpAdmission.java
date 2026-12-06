package com.pinpop.extractionjob.benchmark;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.BooleanSupplier;

import tools.jackson.databind.JsonNode;

/** Per-send authority. Endpoint and captured-credential checks precede this seam. */
final class PaidPilotHttpAdmission {
    enum Operation {
        CREATE("apify", "create", "POST", "actor-create", false),
        OBSERVE("apify", "observe", "GET", "actor-run", false),
        RESULT("apify", "result", "GET", "actor-result", false),
        ABORT("apify", "abort", "POST", "actor-abort", true),
        CLEANUP_OBSERVE("apify", "cleanupObserve", "GET", "actor-run", true),
        DELETE_RUN("apify", "deleteRun", "DELETE", "actor-run", true),
        DELETE_DATASET("apify", "deleteDataset", "DELETE", "actor-dataset", true),
        DELETE_STORE("apify", "deleteStore", "DELETE", "actor-store", true),
        DELETE_QUEUE("apify", "deleteQueue", "DELETE", "actor-queue", true),
        GENERATE("gemini", "generate", "POST", "gemini-generate", false),
        KEYWORD("kakao", "keyword", "GET", "kakao-keyword", false);
        final String provider, wireName, method, endpoint;
        final boolean cleanup;
        Operation(String provider, String wireName, String method, String endpoint, boolean cleanup) {
            this.provider = provider; this.wireName = wireName; this.method = method;
            this.endpoint = endpoint; this.cleanup = cleanup;
        }
    }
    @FunctionalInterface interface Grant {
        JsonNode request(String type, Map<String, ?> fields, String key, Duration timeout, boolean cleanup)
                throws IOException, InterruptedException;
    }
    private final Grant grants;
    private final PaidPilotJobSignals.Sink sink;
    private final IntSupplier activeJob, nextOperation;
    private final BooleanSupplier stopping;
    private final PaidPilotInvocation invocations;
    // Order allocation and request publication together. Release before the actual
    // transport, so two Kakao exchanges remain concurrent inside the same Job.
    private final ReentrantLock ordering = new ReentrantLock(true);

    PaidPilotHttpAdmission(PaidPilotChannel channel, PaidPilotJobSignals jobs) {
        this(channel::request, channel::send, jobs::activeSequence, jobs::nextOperation, channel::stopping);
    }
    PaidPilotHttpAdmission(Grant grants, PaidPilotJobSignals.Sink sink, IntSupplier activeJob, IntSupplier nextOperation,
            BooleanSupplier stopping) {
        this(grants, sink, activeJob, nextOperation, stopping, null);
    }
    PaidPilotHttpAdmission(Grant grants, PaidPilotJobSignals.Sink sink, IntSupplier activeJob, IntSupplier nextOperation,
            BooleanSupplier stopping, PaidPilotInvocation invocations) {
        this.grants = grants; this.sink = sink; this.activeJob = activeJob; this.nextOperation = nextOperation;
        this.stopping = stopping; this.invocations = invocations;
    }

    Lease acquire(Operation operation, HttpRequest request) throws IOException, InterruptedException {
        long now = System.nanoTime();
        return acquire(operation, request, now + timeout(request), System::nanoTime);
    }

    /** Retains the original Kakao absolute deadline and its supplied clock. */
    Lease acquire(Operation operation, HttpRequest request, long deadlineNanos, LongSupplier clock)
            throws IOException, InterruptedException {
        PaidPilotInvocation.Token invocation = invocations == null ? null : invocations.httpIntent();
        if (!operation.method.equals(request.method())) throw new IOException("pilot HTTP method differs");
        long entered = clock.getAsLong();
        long duration = Math.min(timeout(request), deadlineNanos - entered);
        if (duration <= 0) throw new HttpTimeoutException("pilot HTTP deadline elapsed");
        long deadline = entered + duration;
        if (!ordering.tryLock(duration, TimeUnit.NANOSECONDS)) throw new HttpTimeoutException("pilot HTTP grant deadline elapsed");
        try {
            long remaining = deadline - clock.getAsLong();
            if (remaining <= 0) throw new HttpTimeoutException("pilot HTTP grant deadline elapsed");
            int job = activeJob.getAsInt(), sequence = nextOperation.getAsInt();
            if (invocations != null) invocations.httpOperation(invocation, job, sequence, operation.provider);
            JsonNode grant = grants.request("HTTP_REQUEST", Map.of("jobSeq", job, "opSeq", sequence,
                    "provider", operation.provider, "operation", operation.wireName, "method", operation.method,
                    "endpointClass", operation.endpoint), "http/" + job + "/" + sequence,
                    Duration.ofNanos(remaining), operation.cleanup);
            if (!grant.path("opId").isString() || grant.path("opId").asText().isBlank()
                    || !grant.path("remainingMs").isIntegralNumber() || grant.path("remainingMs").asLong() <= 0
                    || grant.path("remainingMs").asLong() > 900000)
                throw new IOException("pilot HTTP grant invalid");
            long received = clock.getAsLong();
            return new Lease(invocation, operation, request, grant.path("opId").asText(), grant.path("holdId").asText(),
                    received + Math.min(deadline - received, TimeUnit.MILLISECONDS.toNanos(grant.path("remainingMs").asLong())), clock);
        } finally { ordering.unlock(); }
    }

    private static long timeout(HttpRequest request) throws IOException {
        Duration timeout = request.timeout().orElseThrow(() -> new IOException("pilot request timeout missing"));
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofMinutes(15)) > 0)
            throw new IOException("pilot request timeout invalid");
        return timeout.toNanos();
    }

    final class Lease implements AutoCloseable {
        private final PaidPilotInvocation.Token invocation;
        private final Operation operation;
        private final HttpRequest request;
        private final String id, hold;
        private final long deadline;
        private final LongSupplier clock;
        private boolean sent, settled;
        private long started;
        private Double transportMillis;
        private Lease(PaidPilotInvocation.Token invocation, Operation operation, HttpRequest request,
                String id, String hold, long deadline, LongSupplier clock) {
            this.invocation = invocation; this.operation = operation; this.request = request; this.id = id; this.hold = hold;
            this.deadline = deadline; this.clock = clock;
        }
        String holdId() { return hold; }
        long deadlineNanos() { return deadline; }
        synchronized HttpRequest beginSend() throws IOException {
            if (sent || settled) throw new IOException("pilot HTTP grant already consumed");
            if (!operation.cleanup && stopping.getAsBoolean()) throw new IOException("pilot HTTP workload stopped");
            long remaining = deadline - clock.getAsLong();
            if (remaining <= 0) throw new HttpTimeoutException("pilot HTTP deadline elapsed before send");
            HttpRequest bounded = HttpRequest.newBuilder(request, (name, value) -> true)
                    .timeout(Duration.ofNanos(remaining)).build();
            sent = true; started = System.nanoTime(); return bounded;
        }
        // Called only after the delegate has returned a complete bounded response.
        // An unknown charge remains null; this helper never assumes a free request.
        synchronized void complete(int status, Long confirmedChargeMicrousd, String remoteStarted) throws IOException {
            if (!sent || settled || status < 100 || status > 599
                    || (confirmedChargeMicrousd != null && confirmedChargeMicrousd < 0)
                    || (operation == Operation.CREATE ? remoteStarted == null || !java.util.Set.of("started", "not-started", "unknown").contains(remoteStarted)
                        : remoteStarted != null)) throw new IOException("pilot HTTP settlement invalid");
            if (transportMillis == null) responseReturned();
            settle(true, status, confirmedChargeMicrousd, remoteStarted);
        }
        // Capture body-close time before policy parsing, monitor contention or IPC.
        synchronized void responseReturned() throws IOException {
            if (!sent || settled || transportMillis != null) throw new IOException("pilot transport end invalid");
            transportMillis = (System.nanoTime() - started) / 1e6;
        }
        private void settle(boolean ended, int status, Long charge, String remote) throws IOException {
            settled = true; // Never retry an ambiguous IPC write.
            var fields = new LinkedHashMap<String, Object>();
            fields.put("opId", id); fields.put("ended", ended); fields.put("chargedMicrousd", charge);
            fields.put("sent", sent); fields.put("remoteStarted", remote); fields.put("status", status);
            fields.put("transportMs", sent ? (transportMillis == null ? (System.nanoTime() - started) / 1e6 : transportMillis) : null);
            sink.send("HTTP_SETTLE", fields);
            if (invocations != null) invocations.httpSettled(invocation);
        }
        @Override public synchronized void close() throws IOException {
            if (!settled) settle(!sent, 0, sent ? null : 0L,
                    operation == Operation.CREATE ? (sent ? "unknown" : "not-started") : null);
        }
        @Override public String toString() { return "PilotHttpLease[redacted]"; }
    }
    @Override public String toString() { return "PaidPilotHttpAdmission[redacted]"; }
}
