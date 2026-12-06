package com.pinpop.extractionjob.application.service;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

import com.pinpop.extractionjob.application.port.in.RelayExtractionJobsUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobMessagePublisher;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOutboxStore;

/** Bounded, lease-rechecked durable Job publication orchestration. */
public final class ExtractionJobOutboxRelayService implements RelayExtractionJobsUseCase {
	private static final Duration PUBLISH_WINDOW = Duration.ofSeconds(6);
	private static final Duration FINAL_CONFIRM_WINDOW = Duration.ofMillis(5_250);

	private final ExtractionJobOutboxStore outbox;
	private final ExtractionJobMessagePublisher publisher;
	private final Clock clock;

	public ExtractionJobOutboxRelayService(ExtractionJobOutboxStore outbox,
			ExtractionJobMessagePublisher publisher, Clock clock) {
		this.outbox = Objects.requireNonNull(outbox, "outbox");
		this.publisher = Objects.requireNonNull(publisher, "publisher");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	@Override
	public int runOnce() {
		int confirmed = 0;
		for (ExtractionJobOutboxStore.Lease lease : this.outbox.claim(1)) {
			if (!this.outbox.canPublish(lease, PUBLISH_WINDOW)) {
				this.outbox.retry(lease, this.clock.instant().plusSeconds(5));
				continue;
			}
			if (this.publisher.publish(lease.jobId(),
					() -> this.outbox.canPublish(lease, FINAL_CONFIRM_WINDOW), lease.originTraceparent())) {
				this.outbox.published(lease);
				confirmed++;
			}
			else {
				long delay = lease.attemptCount() <= 1 ? 5 : 30;
				this.outbox.retry(lease, this.clock.instant().plusSeconds(delay));
			}
		}
		return confirmed;
	}
}
