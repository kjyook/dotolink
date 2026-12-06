package com.pinpop.extractionjob.application.port.out;

import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import java.util.Map;

/** Identifier-free, read-only retained-job projection. */
@FunctionalInterface
public interface ExtractionJobOperationsSnapshotPort {
	Snapshot read();

	enum State { QUEUED, PROCESSING }
	record Backlog(long count, double oldestAgeSeconds) { }
	record Snapshot(Map<State, Backlog> backlog, long deadlineOverdue,
			Map<ExtractionJobFailureCode, Long> failures) {
		public Snapshot {
			backlog = Map.copyOf(backlog);
			failures = Map.copyOf(failures);
		}
	}
}
