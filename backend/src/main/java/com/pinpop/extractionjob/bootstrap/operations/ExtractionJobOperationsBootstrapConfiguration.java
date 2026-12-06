package com.pinpop.extractionjob.bootstrap.operations;

import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobOperationsSnapshotReader;
import com.pinpop.extractionjob.infrastructure.observability.ExtractionJobRuntimeObservation;
import com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobRuntimeObservation;
import com.pinpop.extractionjob.infrastructure.observability.ObservedExtractionJobRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.JdbcTemplate;

@WorkerRuntime
@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
public class ExtractionJobOperationsBootstrapConfiguration {
	@Bean
	ExtractionJobOperationsSnapshotPort extractionJobOperationsSnapshot(DataSource dataSource) {
		// Reuse the same pool, but bound this read independently from business transactions.
		var jdbc = new JdbcTemplate(dataSource);
		jdbc.setQueryTimeout(3);
		return new JdbcExtractionJobOperationsSnapshotReader(JdbcClient.create(jdbc));
	}
	@Bean(initMethod = "start", destroyMethod = "close")
	ExtractionJobOperationsMetricsBinder extractionJobOperationsMetricsBinder(
			ExtractionJobOperationsSnapshotPort reader, Clock clock) {
		// A delayed/blocked observation must never occupy the relay/push/retention lane.
		var scheduler = new ScheduledThreadPoolExecutor(1,
				Thread.ofPlatform().daemon(true).name("pinpop-extraction-metrics-").factory());
		scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
		scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
		return new ExtractionJobOperationsMetricsBinder(reader, clock, scheduler);
	}
	@Bean
	ObservedExtractionJobRuntime observedExtractionJobRuntime(ObjectProvider<MeterRegistry> registries, Clock clock) {
		MeterRegistry registry = registries.getIfAvailable();
		return new ObservedExtractionJobRuntime(registry == null ? ExtractionJobRuntimeObservation.noop()
				: new MicrometerExtractionJobRuntimeObservation(registry, clock));
	}
}
