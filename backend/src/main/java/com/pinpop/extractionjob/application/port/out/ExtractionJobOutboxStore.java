package com.pinpop.extractionjob.application.port.out;

import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/** Durable identifier-only Rabbit handoff leases. */
public interface ExtractionJobOutboxStore {

	List<Lease> claim(int limit);

	boolean canPublish(Lease lease, Duration requiredRemaining);

	void published(Lease lease);

	void retry(Lease lease, Instant dueAt);

	record Lease(UUID eventId, UUID jobId, UUID leaseToken, int attemptCount, String originTraceparent) {
        public Lease(UUID eventId, UUID jobId, UUID leaseToken, int attemptCount) { this(eventId, jobId, leaseToken, attemptCount, null); }
        public Lease { originTraceparent = com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext.normalize(originTraceparent); }
    }
}
