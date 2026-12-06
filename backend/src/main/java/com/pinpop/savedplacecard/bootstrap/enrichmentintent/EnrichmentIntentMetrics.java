package com.pinpop.savedplacecard.bootstrap.enrichmentintent;

import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Committed transitions only. Export/scrape never queries private rows or exports their identities. */
public final class EnrichmentIntentMetrics implements EnrichmentIntentTelemetry {
    private final MeterRegistry registry;
    private record Sample(EnrichmentIntentStore.Backlog backlog,long capturedNanos) { }
    private volatile Sample backlog;
    private volatile double lastObservedAt=Double.NaN;
    public EnrichmentIntentMetrics(MeterRegistry registry) {
        this.registry = registry;
        safely(() -> {
            gauge("pinpop.enrichment.intent.waiting",value->value.waiting());
            gauge("pinpop.enrichment.intent.oldest.seconds",value->value.oldestMillis()/1000.0);
            Gauge.builder("pinpop.enrichment.intent.observed.at",this,metrics->metrics.lastObservedAt).register(registry);
            gauge("pinpop.enrichment.intent.deferred",value->value.deferred());
            Gauge.builder("pinpop.shared.enrichment.queue.dispatch.ready",this,metrics->metrics.sample(value->value.dispatchReady()?1:0))
                .tag("origin","USER").register(registry);
            queueGauge("WAITING",value->value.waiting());
            queueGauge("DEFERRED",value->value.deferred());
            queueGauge("ELIGIBLE",value->value.eligible());
            queueAge("ACTIVE",value->value.oldestActiveMillis()/1000.0);
            queueAge("ELIGIBLE",value->value.oldestEligibleMillis()/1000.0);
        });
    }
    private void gauge(String name,java.util.function.ToDoubleFunction<EnrichmentIntentStore.Backlog> read){
        Gauge.builder(name,this,metrics->metrics.sample(read)).register(registry);
    }
    private void queueGauge(String state,java.util.function.ToDoubleFunction<EnrichmentIntentStore.Backlog> read){
        Gauge.builder("pinpop.shared.enrichment.queue",this,metrics->metrics.sample(read))
            .tags("state",state,"origin","USER").register(registry);
    }
    private void queueAge(String phase,java.util.function.ToDoubleFunction<EnrichmentIntentStore.Backlog> read){
        Gauge.builder("pinpop.shared.enrichment.queue.age.seconds",this,metrics->metrics.sample(read))
            .tags("phase",phase,"origin","USER").register(registry);
    }
    private double sample(java.util.function.ToDoubleFunction<EnrichmentIntentStore.Backlog> read){
        var value=backlog;
        return value==null||System.nanoTime()-value.capturedNanos()>TimeUnit.SECONDS.toNanos(30)?Double.NaN:read.applyAsDouble(value.backlog());
    }
    private void safely(Runnable action) {
        if (registry != null) try { action.run(); } catch (RuntimeException ignored) { }
    }
    private void committed(Runnable action) {
        safely(() -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    public void afterCommit() { safely(action); }
                });
            } else action.run();
        });
    }
    public boolean observesBacklog() { return registry != null; }
    public void backlog(long count,long age,Instant at){
        backlog(new EnrichmentIntentStore.Backlog(count,age,at));
    }
    public void backlog(EnrichmentIntentStore.Backlog sample){
        lastObservedAt=sample.observedAt().toEpochMilli()/1000.0;
        backlog=new Sample(sample,System.nanoTime());
    }
    public void backlogUnavailable(){backlog=null;}
    public void transition(EnrichmentIntentStore.State state, EnrichmentIntentStore.Reason reason) {
        committed(() -> registry.counter("pinpop.enrichment.intent.transitions",
                "state", state.name(), "reason", reason == null ? "NONE" : reason.name()).increment());
    }
    public void latency(Latency stage, long millis) {
        committed(() -> registry.timer("pinpop.enrichment.intent.duration", "stage", stage.name())
                .record(Math.max(0, millis), TimeUnit.MILLISECONDS));
    }
    public void timing(Timing stage, java.time.Duration elapsed) {
        if(elapsed!=null&&!elapsed.isNegative())committed(()->registry.timer(
            "pinpop.enrichment.intent.stage.duration","phase",stage.name()).record(elapsed));
    }
    public void retry(Retry outcome, RetryReason reason) {
        committed(() -> registry.counter("pinpop.enrichment.intent.retries",
                "outcome", outcome.name(), "reason", reason == null ? "NONE" : reason.name()).increment());
    }
    public void failure(Operation operation) {
        safely(() -> registry.counter("pinpop.enrichment.intent.operation.errors", "operation", operation.name()).increment());
    }
    public void row(RowOutcome outcome, RowReason reason, long nanos) {
        safely(() -> {
            var tags = Tags.of("outcome", outcome.name(), "reason", reason == null ? "NONE" : reason.name());
            registry.counter("pinpop.naver.import.save.rows", tags).increment();
            registry.timer("pinpop.naver.import.save.duration", tags).record(Math.max(0, nanos), TimeUnit.NANOSECONDS);
        });
    }
    public void databaseDeadline() { databaseFailure("TIMEOUT"); }
    public void databaseFailure(Throwable failure) {
        // Classify a bounded cause chain; never export exception text, SQL or a connection URL.
        for (int n = 0; failure != null && n < 8; n++, failure = failure.getCause()) {
            if (failure instanceof java.sql.SQLException sql) {
                databaseFailure(sql instanceof java.sql.SQLTimeoutException
                        || sql instanceof java.sql.SQLTransientConnectionException
                        || "57014".equals(sql.getSQLState()) || "55P03".equals(sql.getSQLState())
                        ? "TIMEOUT" : "UNAVAILABLE");
                return;
            }
        }
    }
    private void databaseFailure(String reason) {
        safely(() -> registry.counter("pinpop.enrichment.intent.database.errors", "reason", reason).increment());
    }
}
