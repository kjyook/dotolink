package com.pinpop.extractionjob.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort.*;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ExtractionJobOperationsMetricsBinderTest {
	@Test
	void snapshotCachePreservesUnknownAndStaleValuesWithoutScrapeQueries() {
		var calls = new AtomicInteger();
		ExtractionJobOperationsSnapshotPort reader = () -> {
			int call = calls.incrementAndGet();
			if (call == 2) throw new IllegalStateException("private-sql-message");
			return snapshot(call == 1 ? 3 : 0);
		};
		var binder = new ExtractionJobOperationsMetricsBinder(reader,
				Clock.fixed(Instant.ofEpochSecond(123456), ZoneOffset.UTC), mock(ScheduledExecutorService.class));
		var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
		try {
			binder.bindTo(registry);
			assertThat(registry.scrape()).contains("pinpop_extraction_jobs_backlog{state=\"queued\"} NaN",
					"pinpop_extraction_jobs_snapshot_valid 0.0");
			assertThat(calls).hasValue(0);
			binder.refresh();
			assertThat(registry.scrape()).contains("pinpop_extraction_jobs_backlog{state=\"queued\"} 3.0",
					"pinpop_extraction_jobs_oldest_age_seconds{state=\"queued\"} 15.0");
			registry.scrape();
			assertThat(calls).hasValue(1);
			binder.refresh();
			assertThat(registry.scrape()).contains("pinpop_extraction_jobs_backlog{state=\"queued\"} 3.0",
					"pinpop_extraction_jobs_snapshot_valid 0.0",
					"pinpop_extraction_jobs_snapshot_last_success_timestamp 123456.0").doesNotContain("private-sql-message");
			binder.refresh();
			assertThat(registry.scrape()).contains("pinpop_extraction_jobs_backlog{state=\"queued\"} 0.0",
					"pinpop_extraction_jobs_snapshot_valid 1.0");
		}
		finally { registry.close(); }
	}
	static Snapshot snapshot(long count) {
		var failures = new EnumMap<ExtractionJobFailureCode, Long>(ExtractionJobFailureCode.class);
		for (var reason : ExtractionJobFailureCode.values()) failures.put(reason, 0L);
		return new Snapshot(Map.of(State.QUEUED, new Backlog(count, count == 0 ? 0 : 15),
				State.PROCESSING, new Backlog(0, 0)), 0, failures);
	}
}
