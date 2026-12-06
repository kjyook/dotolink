package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOutboxStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;

/** Test-runtime bridge. Correlations remain on the private pipe, never in metrics or reports. */
final class ComparisonJobSignals implements ExtractionJobObservation {
    @FunctionalInterface interface Sink { void send(String type, Map<String, ?> fields) throws IOException; }
    record Identity(int sequence, UUID owner, ExtractionResultProfile profile) {
        Identity { if (sequence < 0 || sequence >= 500) throw new IllegalArgumentException("invalid pilot row"); }
        @Override public String toString() { return "Identity[redacted]"; }
    }
    private static final class State {
        final UUID id;
        final Identity identity;
        final double queueMillis;
        final ComparisonInvocation.Token invocation;
        String cache = "NONE";
        boolean budgetReserved;
        int operation = 1;
        State(UUID id, Identity identity, double queueMillis,ComparisonInvocation.Token invocation) {
            this.id = id; this.identity = identity; this.queueMillis = queueMillis;this.invocation=invocation;
        }
    }
    private final Sink sink;
    private final Function<UUID, Identity> directory;
    private final ExtractionJobObservation metrics;
    private final ComparisonInvocation invocations;
    private final Function<UUID, ComparisonDirectory.Terminal> terminal;
    private final ComparisonDetailedDiagnostics details;
    private final Set<UUID> completed = new HashSet<>();
    private final Set<Integer> claimedRows = new HashSet<>();
    private final IdentityHashMap<ExtractionJobWorkerStore.Lease, Identity> claimedLeases = new IdentityHashMap<>();
    private final Map<UUID,State> active = new HashMap<>();
    private boolean failed;

    ComparisonJobSignals(Sink sink, Function<UUID, Identity> directory, ExtractionJobObservation metrics) {
        this(sink, directory, metrics, null, null);
    }

    ComparisonJobSignals(Sink sink, Function<UUID, Identity> directory, ExtractionJobObservation metrics,
            ComparisonInvocation invocations, Function<UUID, ComparisonDirectory.Terminal> terminal) {
        this(sink, directory, metrics, invocations, terminal, null);
    }
    ComparisonJobSignals(Sink sink, Function<UUID, Identity> directory, ExtractionJobObservation metrics,
            ComparisonInvocation invocations, Function<UUID, ComparisonDirectory.Terminal> terminal,
            ComparisonDetailedDiagnostics details) {
        this.sink = sink; this.directory = directory; this.metrics = metrics;
        this.invocations = invocations; this.terminal = terminal; this.details = details;
    }

    synchronized void claimed(ExtractionJobWorkerStore.Lease lease) {
        require(!failed && !active.containsKey(lease.jobId()) && !completed.contains(lease.jobId()));
        Identity identity = directory.apply(lease.jobId());
        require(identity != null && identity.owner().equals(lease.ownerId()) && identity.profile() == lease.resultProfile()
                && lease.processingFence() > 0 && lease.leaseToken() != null
                && lease.acceptedAt() != null && lease.claimedAt() != null && claimedRows.add(identity.sequence()));
        double queue = Duration.between(lease.acceptedAt(), lease.claimedAt()).toNanos() / 1e6;
        require(queue >= 0);
        active.put(lease.jobId(), new State(lease.jobId(), identity, queue,invocations==null?null:invocations.currentThread()));
        if (invocations != null && claimedLeases.put(lease, identity) != null) require(false);
        if (invocations != null) invocations.claimed(lease, identity.sequence());
        if (details != null) details.execute(identity.sequence(), identity.profile());
        emit("JOB_STARTED", Map.of("jobSeq", identity.sequence(), "correlation", lease.jobId().toString(), "fenced", true));
    }

    synchronized void dispatched(ExtractionJobWorkerStore.Lease lease, ExtractionJobWorkerStore.DispatchAdmission result) {
        if (result == ExtractionJobWorkerStore.DispatchAdmission.STARTED) {
            State state=active.get(lease.jobId()); require(state != null); state.budgetReserved = true;
        }
    }

    synchronized int activeSequence() { State state=current(); require(!failed && state != null); return state.identity.sequence(); }
    synchronized int nextOperation() { State state=current(); require(!failed && state != null); return state.operation++; }
    private State current(){return active.get(invocations.currentThread().jobId);}
    synchronized boolean failed() { return failed || invocations != null && invocations.failed()
            || details != null && details.failed(); }

    @Override public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason) {
        metrics.workerFailure(profile, reason);
    }

    @Override public synchronized void workerFailure(ExtractionResultProfile profile, WorkerFailure reason,
            WorkerPhase phase, WorkerCause cause) {
        if (invocations == null) { metrics.workerFailure(profile, reason, phase, cause); return; }
        try { metrics.workerFailure(profile, reason, phase, cause); }
        catch (RuntimeException unavailable) { failed = true; throw unavailable; }
        State state=current(); require(state != null && state.identity.profile() == profile && phase != null && cause != null);
        invocations.workerFailure(reason);
        if (details != null) details.failure(state.identity.sequence(), reason, phase, cause,
                invocations.lastObservedProvider());
    }

    @Override public synchronized void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long nanos) {
        metrics.record(stage, profile, outcome, nanos);
        if (stage == Stage.CACHE_HIT || stage == Stage.CACHE_MISS) {
            State state=current(); require(state != null && state.identity.profile() == profile);
            state.cache = stage == Stage.CACHE_HIT ? "HIT" : "MISS";
        }
    }

    @Override public synchronized void committed(UUID jobId, ExtractionResultProfile profile, Outcome outcome, long nanos) {
        metrics.committed(jobId, profile, outcome, nanos);
        require(!failed && nanos >= 0 && !completed.contains(jobId));
        Identity identity = directory.apply(jobId);
        require(identity != null && identity.profile() == profile);
        State state = active.get(jobId);
        require(state != null || outcome == Outcome.FAILED);
        double e2e = nanos / 1e6, queue = state == null ? e2e : state.queueMillis;
        require(e2e >= queue);
        var fields = new LinkedHashMap<String, Object>();
        fields.put("jobSeq", identity.sequence()); fields.put("correlation", jobId.toString());
        fields.put("afterCommit", true); fields.put("outcome", switch (outcome) {
            case READY, PARTIAL_READY -> outcome.name(); // Preserve quality classification of durable READY.
            case NO_CANDIDATE, FAILED -> outcome.name();
            case UNKNOWN -> "FAILED"; // Durable failure; the child watchdog still stops the campaign.
            default -> throw new IllegalStateException("invalid pilot terminal outcome");
        });
        fields.put("e2eMs", e2e); fields.put("queueMs", queue);
        fields.put("serviceMs", state == null ? null : e2e - queue);
        fields.put("cache", state == null ? "NONE" : state.cache);
        fields.put("budgetReserved", state != null && state.budgetReserved);
        var waits=new LinkedHashMap<String,Object>();waits.put("brokerWaitMs",null);waits.put("workerStartMs",state==null?null:Math.max(0,Duration.between(state.invocation.jobLease.acceptedAt(),state.invocation.invokedAt).toNanos()/1e6));waits.put("capacityWaitMs",state==null||state.invocation.capacityWaitNanos==null?null:state.invocation.capacityWaitNanos/1e6);
        fields.put("waits",waits);var caches=new LinkedHashMap<String,Object>();caches.put("geminiContext",state==null?"NONE":state.cache);caches.put("naverProjection",null);
        fields.put("cacheDetails",caches);
        if (invocations != null) {
            ComparisonDirectory.Terminal durable;
            try { durable = terminal.apply(jobId); }
            catch (RuntimeException unavailable) { failed = true; throw unavailable; }
            require(durable != null && durable.leaseCleared() && (durable.status().equals(fields.get("outcome"))
                    || durable.status().equals("READY") && fields.get("outcome").equals("PARTIAL_READY")));
            fields.put("failureCode", durable.failureCode());
            if(state==null)invocations.unclaimedTerminal(jobId);else invocations.terminal(jobId, durable.processingFence(), durable.leaseCleared());
            if (details != null && state != null) details.terminal(state.identity.sequence(), durable.status(), durable.failureCode());
        }
        emit("JOB_TERMINAL", fields); completed.add(jobId);
        if (state != null && invocations == null) active.remove(jobId);
        if (outcome == Outcome.UNKNOWN && invocations == null) failed = true;
    }

    void executionReturned(ComparisonInvocation.Token token, com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome outcome) {
        if (invocations == null) throw new IllegalStateException("pilot failure policy not bound");
        State state;
        int lastOperation;
        try {
            synchronized (this) {
                state = active.get(token.jobId);
                lastOperation = state != null && state.id.equals(token.jobId) ? state.operation - 1 : 0;
                if (details != null && state != null && state.id.equals(token.jobId))
                    details.run(state.identity.sequence(), outcome.name());
                if (details != null && details.failed()) throw new IllegalStateException("pilot details unavailable");
            }
            // Original lease liveness is checked outside the signal monitor.
            ComparisonInvocation.Drain drain = invocations.returned(token, outcome, lastOperation);
            if (drain == null) return;
            synchronized (this) {
                require(state != null && state.id.equals(token.jobId) && completed.contains(token.jobId));
                if (details != null) {
                    details.quiescent(state.identity.sequence(), drain.lastOpSeq(),drain.stageAdmission());
                    require(!details.failed());
                }
                var fields = new LinkedHashMap<String, Object>();
                fields.put("jobSeq", state.identity.sequence()); fields.put("correlation", token.jobId.toString());
                fields.put("disposition", "ACK"); fields.put("lastOpSeq", drain.lastOpSeq());
                fields.put("workerFailure", drain.workerFailure() == null ? null : drain.workerFailure().name());
                fields.put("quiescent", true);
                emit("JOB_EXECUTION_ENDED", fields);
                invocations.ended(token); active.remove(token.jobId);
            }
        } catch (RuntimeException failure) { synchronized (this) { failed = true; } }
    }

    /** Preserves the real transaction, fence, budget and outbox methods. */
    Object wrapStore(ExtractionJobWorkerStore delegate) {
        var interfaces = delegate instanceof ExtractionJobOutboxStore
                ? new Class<?>[] { ExtractionJobWorkerStore.class, ExtractionJobOutboxStore.class }
                : new Class<?>[] { ExtractionJobWorkerStore.class };
        return Proxy.newProxyInstance(delegate.getClass().getClassLoader(), interfaces, (proxy, method, args) -> {
            if (method.getName().equals("toString")) return "ComparisonWorkerStore[redacted]";
            Object result;
            try { result = method.invoke(delegate, args); }
            catch (InvocationTargetException failure) {
                if (details != null) storeDetail(method.getName(), args, null, failure.getCause());
                throw failure.getCause();
            }
            if (details != null) storeDetail(method.getName(), args, result, null);
            if (method.getName().equals("claim") && result instanceof ExtractionJobWorkerStore.Execute execute) claimed(execute.lease());
            if (method.getName().equals("admitProviderDispatch")) dispatched((ExtractionJobWorkerStore.Lease) args[0],
                    (ExtractionJobWorkerStore.DispatchAdmission) result);
            return result;
        });
    }

    private synchronized void storeDetail(String method, Object[] args, Object result, Throwable failure) {
        if (!method.equals("complete") && !method.equals("failAfterDispatch")) return;
        if (args == null || args.length == 0 || !(args[0] instanceof ExtractionJobWorkerStore.Lease lease)) {
            failed = true; return;
        }
        Identity identity = claimedLeases.get(lease);
        if (identity == null || !identity.owner().equals(lease.ownerId())) { failed = true; return; }
        int sequence = identity.sequence();
        if (method.equals("complete")) details.complete(sequence, failure == null ? (Boolean) result : null, failure);
        else details.failAfterDispatch(sequence, failure);
    }

    private void emit(String type, Map<String, ?> fields) {
        try { sink.send(type, fields); }
        catch (IOException failure) { failed = true; throw new UncheckedIOException(new IOException("pilot event unconfirmed")); }
    }
    private void require(boolean condition) {
        if (!condition) { failed = true; throw new IllegalStateException("pilot job correlation failed"); }
    }
    @Override public String toString() { return "ComparisonJobSignals[redacted]"; }
}
