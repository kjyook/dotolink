package com.pinpop.extractionjob.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.out.ExtractionJobOutboxStore;
import org.junit.jupiter.api.Test;

class ExtractionJobOutboxRelayServiceTest {

	private static final Instant NOW = Instant.parse("2026-09-18T00:00:00Z");

	@Test
	void claimsOnlyOneAndPublishesAfterFreshLeaseAndDeadlineCheck() {
		FakeOutbox outbox = new FakeOutbox(true);
		List<UUID> published = new ArrayList<>();
		var service = new ExtractionJobOutboxRelayService(outbox,
				(jobId, finalEligibility) -> {
					if (!finalEligibility.getAsBoolean()) return false;
					published.add(jobId);
					return true;
				},
				Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.runOnce()).isEqualTo(1);
		assertThat(outbox.claimLimit).isEqualTo(1);
		assertThat(outbox.requiredRemaining).isEqualTo(Duration.ofSeconds(6));
		assertThat(outbox.finalRequiredRemaining).isEqualTo(Duration.ofMillis(5_250));
		assertThat(published).containsExactly(outbox.lease.jobId());
		assertThat(outbox.published).isTrue();
	}

	@Test
	void staleLeaseIsRetriedWithoutAnyBrokerPublication() {
		FakeOutbox outbox = new FakeOutbox(false);
		var service = new ExtractionJobOutboxRelayService(outbox,
				(jobId, finalEligibility) -> {
					throw new AssertionError("stale lease must not be published");
				},
				Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.runOnce()).isZero();
		assertThat(outbox.retryAt).isEqualTo(NOW.plusSeconds(5));
		assertThat(outbox.published).isFalse();
	}

	@Test
	void transportSetupCannotPublishAfterTheFinalDurableFenceCloses() {
		FakeOutbox outbox = new FakeOutbox(true);
		outbox.finalEligible = false;
		List<UUID> published = new ArrayList<>();
		var service = new ExtractionJobOutboxRelayService(outbox,
				(jobId, finalEligibility) -> {
					if (!finalEligibility.getAsBoolean()) return false;
					published.add(jobId);
					return true;
				}, Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.runOnce()).isZero();
		assertThat(published).isEmpty();
		assertThat(outbox.canPublishCalls).isEqualTo(2);
		assertThat(outbox.retryAt).isEqualTo(NOW.plusSeconds(5));
	}

	private static final class FakeOutbox implements ExtractionJobOutboxStore {
		private final Lease lease = new Lease(
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1);
		private final boolean eligible;
		private int claimLimit;
		private Duration requiredRemaining;
		private Duration finalRequiredRemaining;
		private boolean published;
		private Instant retryAt;
		private boolean finalEligible = true;
		private int canPublishCalls;

		private FakeOutbox(boolean eligible) { this.eligible = eligible; }
		@Override public List<Lease> claim(int limit) { this.claimLimit = limit; return List.of(lease); }
		@Override public boolean canPublish(Lease lease, Duration requiredRemaining) {
			this.canPublishCalls++;
			if (this.canPublishCalls == 1) {
				this.requiredRemaining = requiredRemaining;
				return this.eligible;
			}
			this.finalRequiredRemaining = requiredRemaining;
			return this.finalEligible;
		}
		@Override public void published(Lease lease) { this.published = true; }
		@Override public void retry(Lease lease, Instant dueAt) { this.retryAt = dueAt; }
	}
}
