package com.pinpop.extractionjob.bootstrap;

import static com.pinpop.extractionjob.domain.RetentionNotificationPolicy.eligibleWeeklyRun;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.extractionjob.api.RetentionNotificationController;
import com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases;
import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcRetentionNotificationStore;
import com.pinpop.extractionjob.worker.push.ApnsTransport;
import com.pinpop.extractionjob.worker.retention.RetentionNotificationTurn;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.savedplacecard.application.port.in.query.ReadRetentionSavedPlaceUseCase;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
@ConditionalOnProperty(name = "pinpop.retention-notifications.api-enabled", havingValue = "true")
@Import(RetentionNotificationController.class)
public class RetentionNotificationConfiguration {

    @Bean
    RetentionNotificationUseCases retentionNotificationUseCases(ObjectProvider<JdbcClient> db,
            ObjectProvider<JdbcTransactionManager> manager, ObjectProvider<OperatorAuthority> authority,
            ObjectProvider<ReadRetentionSavedPlaceUseCase> cards, Environment environment,
            ObjectProvider<MeterRegistry> meters) {
        JdbcClient jdbc = db.getIfAvailable();
        JdbcTransactionManager transactionManager = manager.getIfAvailable();
        OperatorAuthority operators = authority.getIfAvailable();
        ReadRetentionSavedPlaceUseCase library = cards.getIfAvailable();
        if (jdbc == null || transactionManager == null || operators == null || library == null) return null;
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setTimeout(3);
        var store = store(jdbc, operators, library, null, environment);
        return new RetentionNotificationUseCases() {
            @Override public Resolved resolve(UUID owner, UUID installation, byte[] digest) {
                var result = transaction.execute(context -> store.resolve(owner, installation, digest));
                if (result.firstOpen()) meters.ifAvailable(registry ->
                    registry.counter("pinpop.retention.notification.tap",
                        "type", type(result.operator()), "outcome", "RESOLVED", "reason", "FIRST_VALID_TAP").increment());
                return result;
            }
            @Override public Preview preview(UUID actor, Audience audience, String title, String body) {
                return transaction.execute(context -> store.preview(actor, audience, title, body));
            }
            @Override public Receipt confirm(UUID actor, UUID preview, byte[] keyDigest) {
                var admission = transaction.execute(context -> store.confirm(actor, preview, keyDigest));
                if (admission.queued() > 0) meters.ifAvailable(registry ->
                    record(registry, true, "PENDING", "OPERATOR_CONFIRMATION", admission.queued()));
                return admission.receipt();
            }
            @Override public List<Batch> batches(UUID actor) {
                return transaction.execute(context -> store.batches(actor));
            }
        };
    }

    @WorkerRuntime
    @ConditionalOnProperty(name = {"pinpop.extraction-jobs.enabled", "pinpop.extraction-jobs.push-enabled",
        "pinpop.retention-notifications.dispatch-enabled"}, havingValue = "true")
    public static class Dispatch {
        @Bean
        RetentionNotificationTurn retentionNotificationTurn(
                @Qualifier("extractionJobMaintenanceScheduler") ScheduledExecutorService scheduler,
                ObjectProvider<JdbcClient> db, ObjectProvider<HikariDataSource> pool,
                ObjectProvider<OperatorAuthority> authority, ObjectProvider<ReadRetentionSavedPlaceUseCase> cards,
                ObjectProvider<ExtractionDataCipher> cipher, ObjectProvider<ApnsTransport> transport,
                Environment environment, ObjectProvider<MeterRegistry> meters) {
            var startAt = configuredStart(environment);
            if (startAt.isEmpty() || !bindingReady(environment)) return null;
            JdbcClient jdbc = db.getIfAvailable();
            HikariDataSource dataSource = pool.getIfAvailable();
            OperatorAuthority operators = authority.getIfAvailable();
            ReadRetentionSavedPlaceUseCase library = cards.getIfAvailable();
            ExtractionDataCipher keys = cipher.getIfAvailable();
            ApnsTransport apns = transport.getIfAvailable();
            if (jdbc == null || dataSource == null || operators == null || library == null || keys == null || apns == null) return null;
            var store = store(jdbc, operators, library, keys, environment);
            var transactions = new RetentionTransactions(dataSource, jdbc);
            return new RetentionNotificationTurn(scheduler, new RunRetentionNotificationUseCase() {
                @Override public boolean prepare(long deadline) {
                    var preparation = transactions.execute(deadline, () -> {
                        Instant now = store.now();
                        if (now.isBefore(startAt.get())) return null;
                        var changes = store.maintain(now);
                        int queued = eligibleWeeklyRun(now, startAt.get()).map(friday -> store.snapshot(friday, now)).orElse(0);
                        return new Preparation(changes, queued);
                    });
                    if (preparation == null) return false;
                    meters.ifAvailable(registry -> {
                        if (preparation.queued() > 0) {
                            record(registry, false, "PENDING", "WEEKLY_SNAPSHOT", preparation.queued());
                        }
                        preparation.changes().forEach(change ->
                            record(registry, change.operator(), change.status(), change.reason(), 1));
                    });
                    return true;
                }
                @Override public List<Claim> claim(long deadline) {
                    return transactions.execute(deadline, () -> {
                        Instant now = store.now();
                        return store.claim(now, startAt.orElseThrow(), now.plusNanos(deadline - System.nanoTime()));
                    });
                }
                @Override public Optional<Submission> begin(Claim claim, long deadline) {
                    var result = transactions.executeWithFailureBudget(deadline,
                        lookupDeadline -> store.begin(claim, startAt.orElseThrow(),
                            () -> transactions.limitLibraryLookup(lookupDeadline)), () -> store.failLookup(claim));
                    if (result.failureRecorded()) meters.ifAvailable(registry ->
                        record(registry, false, "FAILED", "LIBRARY_LOOKUP", 1));
                    result.submission().ifPresent(sent -> meters.ifAvailable(registry -> registry
                        .timer("pinpop.retention.notification.queue.age", "type", type(sent.operator()))
                        .record(sent.queueAgeMillis(), TimeUnit.MILLISECONDS)));
                    return result.submission();
                }
                @Override public void finish(Submission submission, Outcome outcome, Instant retryAfter, long providerNanos, long deadline) {
                    boolean persisted = transactions.execute(deadline,
                        () -> store.finish(submission, outcome, retryAfter));
                    if (persisted) meters.ifAvailable(registry -> {
                        var type = type(submission.operator());
                        registry.counter("pinpop.retention.notification.result", "type", type,
                            "outcome", outcome.name(), "reason", "PROVIDER").increment();
                        registry.timer("pinpop.retention.notification.provider.latency", "type", type)
                            .record(providerNanos, TimeUnit.NANOSECONDS);
                    });
                }
            }, apns);
        }
    }

    private record Preparation(List<JdbcRetentionNotificationStore.StateChange> changes, int queued) {}

    private static void record(MeterRegistry registry, boolean operator, String outcome, String reason, int count) {
        registry.counter("pinpop.retention.notification.result", "type", type(operator),
            "outcome", outcome, "reason", reason).increment(count);
    }

    private static String type(boolean operator) {
        return operator ? "operator" : "weekly";
    }

    private static JdbcRetentionNotificationStore store(JdbcClient jdbc, OperatorAuthority authority,
            ReadRetentionSavedPlaceUseCase cards, ExtractionDataCipher cipher, Environment env) {
        return new JdbcRetentionNotificationStore(jdbc, authority, cards, cipher,
            env.getProperty("APNS_BUNDLE_ID", ""), env.getProperty("APNS_ENVIRONMENT", ""),
            env.getProperty("PINPOP_AUTH_TERMS_VERSION", ""), env.getProperty("PINPOP_AUTH_PRIVACY_VERSION", ""));
    }

    private static boolean bindingReady(Environment environment) {
        String apnsEnvironment = environment.getProperty("APNS_ENVIRONMENT", "");
        String bundle = environment.getProperty("APNS_BUNDLE_ID", "");
        return ("SANDBOX".equals(apnsEnvironment) || "PRODUCTION".equals(apnsEnvironment))
            && bundle.matches("[\\x21-\\x7e]{1,255}")
            && !environment.getProperty("PINPOP_AUTH_TERMS_VERSION", "").isBlank()
            && !environment.getProperty("PINPOP_AUTH_PRIVACY_VERSION", "").isBlank();
    }

    static Optional<Instant> configuredStart(Environment environment) {
        String value = environment.getProperty("pinpop.retention-notifications.start-at", "");
        if (!value.endsWith("Z")) return Optional.empty();
        try { return Optional.of(Instant.parse(value)); }
        catch (DateTimeParseException ex) { return Optional.empty(); }
    }
}
