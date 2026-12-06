package com.pinpop.savedplacecard.enrichmentintent;

import com.pinpop.opsobservability.bootstrap.ProductionMetricsConfiguration;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkImportTelemetry;
import com.pinpop.placeresolution.infrastructure.bookmarkimport.BookmarkImportMetrics;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry;
import com.pinpop.savedplacecard.bootstrap.enrichmentintent.EnrichmentIntentMetrics;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ImportMetricsPrivacyTest {
    SimpleMeterRegistry registry;
    EnrichmentIntentMetrics metrics;
    @BeforeEach void prepare() {
        registry = new SimpleMeterRegistry();
        MeterFilter productionFilter = ReflectionTestUtils.invokeMethod(
                new ProductionMetricsConfiguration() { }, "privateMetricLabels");
        registry.config().meterFilter(Objects.requireNonNull(productionFilter));
        metrics = new EnrichmentIntentMetrics(registry);
    }
    @AfterEach void close() {
        TransactionSynchronizationManager.clear();
        registry.close();
    }
    @Test void actualProductionFilterExportsClosedLabelsWithoutSensitiveData() {
        String secret = "private-owner-url-proof-token-sentinel";
        var imports = new BookmarkImportMetrics(registry);
        imports.finished(BookmarkImportTelemetry.Stage.ACQUISITION, BookmarkImportTelemetry.Outcome.PARTIAL,
                null, 500_000_000L, 20);
        imports.finished(BookmarkImportTelemetry.Stage.LOCAL_PREPARATION, BookmarkImportTelemetry.Outcome.REJECTED,
                BookmarkImportTelemetry.Reason.RATE_LIMITED, 100_000_000L, 0);
        metrics.transition(EnrichmentIntentStore.State.NOT_QUEUED, EnrichmentIntentStore.Reason.BACKLOG_FULL);
        metrics.transition(EnrichmentIntentStore.State.EXPIRED, EnrichmentIntentStore.Reason.DEADLINE_EXCEEDED);
        metrics.transition(EnrichmentIntentStore.State.FAILED, EnrichmentIntentStore.Reason.JOB_UNKNOWN);
        metrics.retry(EnrichmentIntentTelemetry.Retry.REJECTED, EnrichmentIntentTelemetry.RetryReason.RATE_LIMITED);
        metrics.latency(EnrichmentIntentTelemetry.Latency.ADMISSION, 3000);
        metrics.row(EnrichmentIntentTelemetry.RowOutcome.SAVED, null, 50_000_000L);
        metrics.failure(EnrichmentIntentTelemetry.Operation.QUERY);
        metrics.databaseFailure(new RuntimeException(secret, new java.sql.SQLTransientConnectionException(secret)));
        metrics.databaseFailure(new java.sql.SQLException(secret, "23514"));
        metrics.backlog(901, 40_000, Instant.parse("2026-11-09T00:00:00Z"));
        assertThat(registry.get("pinpop.naver.import.outcomes").tag("stage", "ACQUISITION").counter().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.naver.import.duration").tag("stage", "LOCAL_PREPARATION").timer().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.naver.import.save.duration").timer().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.enrichment.intent.duration").timer().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.enrichment.intent.waiting").gauge().value()).isEqualTo(901);
        assertThat(registry.get("pinpop.enrichment.intent.oldest.seconds").gauge().value()).isEqualTo(40);
        assertThat(registry.get("pinpop.enrichment.intent.database.errors").tag("reason", "TIMEOUT").counter().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.enrichment.intent.database.errors").tag("reason", "UNAVAILABLE").counter().count()).isEqualTo(1);
        for (Meter meter : registry.getMeters()) {
            assertThat(meter.getId().toString()).doesNotContain(secret);
            assertThat(meter.getId().getTags()).allSatisfy(tag -> {
                assertThat(tag.getKey()).isIn("stage", "outcome", "reason", "state", "operation", "normalizationPolicy", "origin", "phase");
                assertThat(tag.getValue()).matches("[A-Z_]+|bookmark-import-match\\.v1");
            });
        }
        double observation = registry.get("pinpop.enrichment.intent.observed.at").gauge().value();
        metrics.backlogUnavailable();
        assertThat(registry.get("pinpop.enrichment.intent.waiting").gauge().value()).isNaN();
        assertThat(registry.get("pinpop.enrichment.intent.observed.at").gauge().value()).isEqualTo(observation);
        assertThat(registry.find("pinpop.enrichment.intent.transitions").tag("reason", "JOB_FAILED").counter()).isNull();
    }
    @Test void rolledBackChangesNeverEmitCommittedStateOrRetrySuccess() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        metrics.transition(EnrichmentIntentStore.State.WAITING, null);
        metrics.latency(EnrichmentIntentTelemetry.Latency.ADMISSION, 10);
        metrics.retry(EnrichmentIntentTelemetry.Retry.ACCEPTED, null);
        metrics.databaseDeadline();
        assertThat(registry.find("pinpop.enrichment.intent.transitions").counter()).isNull();
        var rolledBack = TransactionSynchronizationManager.getSynchronizations();
        rolledBack.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        TransactionSynchronizationManager.clear();
        assertThat(registry.find("pinpop.enrichment.intent.retries").counter()).isNull();
        assertThat(registry.find("pinpop.enrichment.intent.duration").timer()).isNull();
        assertThat(registry.get("pinpop.enrichment.intent.database.errors").counter().count()).isEqualTo(1);

        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        metrics.transition(EnrichmentIntentStore.State.WAITING, null);
        metrics.retry(EnrichmentIntentTelemetry.Retry.ACCEPTED, null);
        var committed = TransactionSynchronizationManager.getSynchronizations();
        committed.forEach(TransactionSynchronization::afterCommit);
        committed.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        TransactionSynchronizationManager.clear();
        assertThat(registry.get("pinpop.enrichment.intent.transitions").counter().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.enrichment.intent.retries").counter().count()).isEqualTo(1);
    }
    @Test void telemetryFailureNeverEscapesIntoBusinessOrCommitCallbacks() {
        var target = mock(EnrichmentIntentTelemetry.class);
        doThrow(new IllegalStateException("private sentinel")).when(target).transition(any(), any());
        doThrow(new IllegalStateException("private sentinel")).when(target).row(any(), any(), anyLong());
        var safe = EnrichmentIntentTelemetry.safe(target);
        assertThatCode(() -> safe.transition(EnrichmentIntentStore.State.WAITING, null)).doesNotThrowAnyException();
        assertThatCode(() -> safe.row(EnrichmentIntentTelemetry.RowOutcome.UNKNOWN, null, 0)).doesNotThrowAnyException();
        var importTarget = mock(BookmarkImportTelemetry.class);
        doThrow(new IllegalStateException("private sentinel")).when(importTarget).finished(any(), any(), any(), anyLong(), anyInt());
        assertThatCode(() -> BookmarkImportTelemetry.safe(importTarget).finished(
                BookmarkImportTelemetry.Stage.ACQUISITION, BookmarkImportTelemetry.Outcome.ERROR, null, 0, 0))
                .doesNotThrowAnyException();
    }
}
