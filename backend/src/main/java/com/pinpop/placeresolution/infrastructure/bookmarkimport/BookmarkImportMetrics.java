package com.pinpop.placeresolution.infrastructure.bookmarkimport;

import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkImportTelemetry;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkAcquisition;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.concurrent.TimeUnit;

/** Values accepted by the existing production private-metric filter. */
public final class BookmarkImportMetrics implements BookmarkImportTelemetry {
    private final MeterRegistry registry;
    public BookmarkImportMetrics(MeterRegistry registry) { this.registry = registry; }
    public void retry(BookmarkAcquisition.FailureKind reason) {
        if (registry != null) try { registry.counter("pinpop.naver.import.retries", "reason", reason.name()).increment(); }
        catch (RuntimeException ignored) { }
    }
    public void finished(Stage stage, Outcome outcome, Reason reason, long nanos, int rows) {
        if (registry == null) return;
        try {
            var tags = Tags.of("stage", stage.name(), "outcome", outcome.name(),
                    "reason", reason == null ? "NONE" : reason.name(),
                    "normalizationPolicy", stage == Stage.DIRECT_PREPARATION ? "bookmark-import-direct.v2" : "bookmark-import-match.v1");
            registry.counter("pinpop.naver.import.outcomes", tags).increment();
            registry.timer("pinpop.naver.import.duration", tags).record(Math.max(0, nanos), TimeUnit.NANOSECONDS);
            if (stage == Stage.ACQUISITION && (outcome == Outcome.COMPLETE || outcome == Outcome.PARTIAL))
                registry.summary("pinpop.naver.import.rows", tags).record(Math.max(0, Math.min(1000, rows)));
        } catch (RuntimeException ignored) { /* No payload or exporter exception is logged. */ }
    }
}
