package com.pinpop.extractionjob.benchmark.comparison;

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
final class ComparisonHttpAdmission {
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
        NAVER_LOCAL("naver-local", "naverLocal", "GET", "naver-local", false),
        TAVILY_EXTRACT("tavily", "tavilyExtract", "POST", "tavily-basic-extract", false);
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
    private final ComparisonJobSignals.Sink sink;
    private final IntSupplier activeJob, nextOperation;
    private final BooleanSupplier stopping;
    private final ComparisonInvocation invocations;
    private final ComparisonFailureTrace trace;
    // Order allocation and request publication together. Release before the actual
    // transport. Different Jobs must never block each other's Actor cleanup.
    private final java.util.concurrent.ConcurrentMap<Integer,ReentrantLock> ordering = new java.util.concurrent.ConcurrentHashMap<>();

    ComparisonHttpAdmission(ComparisonChannel channel, ComparisonJobSignals jobs) {
        this(channel::request, channel::send, jobs::activeSequence, jobs::nextOperation, channel::stopping);
    }
    ComparisonHttpAdmission(Grant grants, ComparisonJobSignals.Sink sink, IntSupplier activeJob, IntSupplier nextOperation,
            BooleanSupplier stopping) {
        this(grants, sink, activeJob, nextOperation, stopping, null);
    }
    ComparisonHttpAdmission(Grant grants, ComparisonJobSignals.Sink sink, IntSupplier activeJob, IntSupplier nextOperation,
            BooleanSupplier stopping, ComparisonInvocation invocations) {
        this(grants,sink,activeJob,nextOperation,stopping,invocations,null);
    }
    ComparisonHttpAdmission(Grant grants, ComparisonJobSignals.Sink sink, IntSupplier activeJob, IntSupplier nextOperation,
            BooleanSupplier stopping, ComparisonInvocation invocations, ComparisonFailureTrace trace) {
        this.grants = grants; this.sink = sink; this.activeJob = activeJob; this.nextOperation = nextOperation;
        this.stopping = stopping; this.invocations = invocations; this.trace=trace;
    }

    Lease acquire(Operation operation, HttpRequest request) throws IOException, InterruptedException {
        long now = System.nanoTime();
        return acquire(operation, request, now + timeout(request), System::nanoTime, false);
    }

    /** Admission uses the original stage budget; the per-call cap starts at actual send. */
    Lease acquire(Operation operation, HttpRequest request, long deadlineNanos, LongSupplier clock)
            throws IOException, InterruptedException {
        return acquire(operation, request, deadlineNanos, clock, true);
    }

    private Lease acquire(Operation operation, HttpRequest request, long deadlineNanos, LongSupplier clock,
            boolean separateAdmission) throws IOException, InterruptedException {
        ComparisonInvocation.Token invocation = invocations == null ? null : invocations.httpIntent();
        if (!operation.method.equals(request.method())) throw new IOException("pilot HTTP method differs");
        long entered = clock.getAsLong();
        long perCall = timeout(request);
        long duration = separateAdmission ? deadlineNanos - entered : Math.min(perCall, deadlineNanos - entered);
        if (duration <= 0) throw new HttpTimeoutException("pilot HTTP deadline elapsed");
        long deadline = entered + duration;
        int job=activeJob.getAsInt();
        if(job<0||job>=210)throw new IOException("comparison job sequence differs");
        ReentrantLock order=ordering.computeIfAbsent(job,ignored->new ReentrantLock(true));
        if (!order.tryLock(duration, TimeUnit.NANOSECONDS)) throw new HttpTimeoutException("pilot HTTP grant deadline elapsed");
        try {
            long remaining = deadline - clock.getAsLong();
            if (remaining <= 0) throw new HttpTimeoutException("pilot HTTP grant deadline elapsed");
            int sequence = nextOperation.getAsInt();
            if (invocations != null) invocations.httpOperation(invocation, job, sequence, operation.provider);
            if(trace!=null)trace.step(ComparisonFailureTrace.Stage.HTTP_GRANT,job,operation,null);
            // Bind the parent's relative authority before publication, never to receipt time.
            // The parent and this JVM do not share a monotonic clock origin.
            long published = clock.getAsLong();
            remaining = deadline - published;
            if (remaining <= 0) throw new HttpTimeoutException("pilot HTTP grant deadline elapsed");
            JsonNode grant = grants.request("HTTP_REQUEST", Map.of("jobSeq", job, "opSeq", sequence,
                    "provider", operation.provider, "operation", operation.wireName, "method", operation.method,
                    "endpointClass", operation.endpoint), "http/" + job + "/" + sequence,
                    Duration.ofNanos(remaining), operation.cleanup);
            if (!grant.path("opId").isString() || grant.path("opId").asText().isBlank()
                    || !grant.path("remainingMs").isIntegralNumber() || grant.path("remainingMs").asLong() <= 0
                    || grant.path("remainingMs").asLong() > 900000)
                throw new IOException("pilot HTTP grant invalid");
            long received = clock.getAsLong();
            return new Lease(job, invocation, operation, request, grant.path("opId").asText(), grant.path("holdId").asText(),
                    Math.min(deadline, (separateAdmission ? published : received)
                            + TimeUnit.MILLISECONDS.toNanos(grant.path("remainingMs").asLong())), perCall, clock);
        } catch(IOException|InterruptedException|RuntimeException failure){
            if(trace!=null)trace.failure(ComparisonFailureTrace.Stage.HTTP_GRANT,ComparisonFailureTrace.Reason.EXCEPTION,job,operation,null,failure,Map.of());
            throw failure;
        } finally { order.unlock(); }
    }

    private static long timeout(HttpRequest request) throws IOException {
        Duration timeout = request.timeout().orElseThrow(() -> new IOException("pilot request timeout missing"));
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofMinutes(15)) > 0)
            throw new IOException("pilot request timeout invalid");
        return timeout.toNanos();
    }

    final class Lease implements AutoCloseable {
        private final ComparisonInvocation.Token invocation;
        private final int job;
        private final Operation operation;
        private final HttpRequest request;
        private final String id, hold;
        private final long deadline;
        private final long perCall;
        private final LongSupplier clock;
        private boolean sent, settled;
        private long started;
        private Double transportMillis;
        private Long usageMicrounits, inputTokens, outputTokens;
        private ComparisonFailureTrace.Stage stage=ComparisonFailureTrace.Stage.HTTP_SEND;
        private Integer status;
        private Lease(int job,ComparisonInvocation.Token invocation, Operation operation, HttpRequest request,
                String id, String hold, long deadline, long perCall, LongSupplier clock) {
            this.job=job;
            this.invocation = invocation; this.operation = operation; this.request = request; this.id = id; this.hold = hold;
            this.deadline = deadline; this.perCall = perCall; this.clock = clock;
        }
        String holdId() { return hold; }
        long deadlineNanos() { return deadline; }
        synchronized HttpRequest boundedRequest() throws IOException {
            if (sent || settled) throw new IOException("pilot HTTP grant already consumed");
            if (!operation.cleanup && stopping.getAsBoolean()) throw new IOException("pilot HTTP workload stopped");
            long remaining = deadline - clock.getAsLong();
            if (remaining <= 0) throw new HttpTimeoutException("pilot HTTP deadline elapsed before send");
            HttpRequest bounded = HttpRequest.newBuilder(request, (name, value) -> true)
                    .timeout(Duration.ofNanos(Math.min(perCall, remaining))).build();
            return bounded;
        }
        synchronized void dispatched() throws IOException {
            if(sent||settled||(!operation.cleanup&&stopping.getAsBoolean())||deadline-clock.getAsLong()<=0)throw new IOException("comparison dispatch not authorized");
            sent=true;started=System.nanoTime();
            if(trace!=null)trace.step(ComparisonFailureTrace.Stage.HTTP_SEND,job,operation,null);
        }
        synchronized HttpRequest beginSend() throws IOException {var bounded=boundedRequest();dispatched();return bounded;}
        synchronized void usage(Long units,Long input,Long output){usageMicrounits=units;inputTokens=input;outputTokens=output;}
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
            stage=ComparisonFailureTrace.Stage.HTTP_RESPONSE;
        }
        synchronized void responseStatus(int status){this.status=status;if(trace!=null)trace.step(stage,job,operation,status);}
        synchronized void failure(Throwable failure){
            if(trace!=null)trace.failure(stage,ComparisonFailureTrace.Reason.EXCEPTION,job,operation,status,failure,
                    Map.of("sent",sent,"responseReturned",transportMillis!=null,"settlementFrameReturned",settledFrameReturned));
        }
        private boolean settledFrameReturned;
        private void settle(boolean ended, int status, Long charge, String remote) throws IOException {
            settled = true; // Never retry an ambiguous IPC write.
            stage=ComparisonFailureTrace.Stage.HTTP_SETTLE;
            var fields = new LinkedHashMap<String, Object>();
            fields.put("opId", id); fields.put("ended", ended); fields.put("chargedMicrousd", charge);
            fields.put("sent", sent); fields.put("remoteStarted", remote); fields.put("status", status);
            fields.put("transportMs", sent ? (transportMillis == null ? (System.nanoTime() - started) / 1e6 : transportMillis) : null);
            // Keep an unconfirmed sent request nullable; a primitive ternary unboxes null
            // and prevents HTTP_SETTLE from reaching the parent on transport failure.
            fields.put("usageMicrounits",sent?usageMicrounits:Long.valueOf(0));fields.put("inputTokens",inputTokens);fields.put("outputTokens",outputTokens);
            try { sink.send("HTTP_SETTLE", fields); settledFrameReturned=true; }
            catch(IOException|RuntimeException failure){failure(failure);throw failure;}
            if (invocations != null) invocations.httpSettled(invocation);
        }
        @Override public synchronized void close() throws IOException {
            if (!settled) settle(!sent, 0, sent ? null : 0L,
                    operation == Operation.CREATE ? (sent ? "unknown" : "not-started") : null);
        }
        @Override public String toString() { return "PilotHttpLease[redacted]"; }
    }
    @Override public String toString() { return "ComparisonHttpAdmission[redacted]"; }
}
