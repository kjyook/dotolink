package com.pinpop.placeenrichment.application.service.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishResult;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.ClaimedOutbox;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.Renewal;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.RenewalStatus;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Event;

import org.junit.jupiter.api.Test;

class PlaceEnrichmentOutboxRelayServiceTest {

	private static final UUID TOKEN =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final Instant REQUESTED_AT = Instant.parse("2026-09-02T00:00:00Z");

	@Test
	void publishesTheAuthoritativeRenewedTupleAndMarksOnlyKnownConfirm() {
		ClaimedOutbox staleClaim = claim("123", REQUESTED_AT.minusSeconds(1));
		ClaimedOutbox authoritative = claim("987654321", REQUESTED_AT);
		FakeTransactions transactions = new FakeTransactions(List.of(staleClaim));
		transactions.renewal = new Renewal(RenewalStatus.RENEWED, authoritative);
		AtomicReference<PublishRequest> published = new AtomicReference<>();
		PlaceEnrichmentMessagePublisherPort publisher = (request, route) -> {
			published.set(request);
			assertThat(route).isEqualTo(PlaceEnrichmentMessagePublisherPort.Route.PRIMARY);
			return PublishResult.CONFIRMED;
		};
		List<Event> events = new ArrayList<>();
		PlaceEnrichmentOutboxRelayService relay = new PlaceEnrichmentOutboxRelayService(
				transactions, publisher, events::add, () -> TOKEN);

		var result = relay.runOnce();

		assertThat(result.claimed()).isOne();
		assertThat(result.published()).isOne();
		assertThat(published.get()).isEqualTo(new PublishRequest(
				authoritative.jobId(), "987654321", REQUESTED_AT));
		assertThat(transactions.marked).hasValue(1);
		assertThat(events).singleElement().satisfies(event -> {
			assertThat(event.stage().name()).isEqualTo("OUTBOX_RELAY");
			assertThat(event.reason().name()).isEqualTo("NONE");
			assertThat(event.toString()).doesNotContain(authoritative.jobId().toString());
		});
	}

	@Test
	void staleOrExpiredFenceSkipsWithoutPublishingOrIncrementingAgain() {
		FakeTransactions transactions = new FakeTransactions(List.of(claim("123", REQUESTED_AT)));
		transactions.renewal = new Renewal(RenewalStatus.STALE_OR_EXPIRED, null);
		AtomicInteger publishes = new AtomicInteger();
		PlaceEnrichmentOutboxRelayService relay = relay(transactions, (request, route) -> {
			publishes.incrementAndGet();
			return PublishResult.CONFIRMED;
		});

		var result = relay.runOnce();

		assertThat(result.skipped()).isOne();
		assertThat(publishes).hasValue(0);
		assertThat(transactions.marked).hasValue(0);
	}

	@Test
	void requestedTimeMismatchStopsTheBatchBeforePublish() {
		FakeTransactions transactions = new FakeTransactions(List.of(claim("123", REQUESTED_AT)));
		transactions.renewal = new Renewal(RenewalStatus.REQUESTED_AT_MISMATCH, null);
		AtomicInteger publishes = new AtomicInteger();
		PlaceEnrichmentOutboxRelayService relay = relay(transactions, (request, route) -> {
			publishes.incrementAndGet();
			return PublishResult.CONFIRMED;
		});

		assertThatThrownBy(relay::runOnce)
				.isInstanceOf(PlaceEnrichmentOutboxInvariantException.class)
				.hasMessage("place enrichment outbox invariant failed");
		assertThat(publishes).hasValue(0);
		assertThat(transactions.marked).hasValue(0);
	}

	@Test
	void everyUnknownOrNegativePublishLeavesClaimedForSafeReclaim() {
		for (PublishResult outcome : List.of(
				PublishResult.PUBLISH_NACK, PublishResult.PUBLISH_RETURNED,
				PublishResult.PUBLISH_TIMEOUT, PublishResult.PUBLISH_UNKNOWN)) {
			FakeTransactions transactions = new FakeTransactions(
					List.of(claim("123", REQUESTED_AT)));
			transactions.renewal = new Renewal(
					RenewalStatus.RENEWED, claim("123", REQUESTED_AT));
			var result = relay(transactions, (request, route) -> outcome).runOnce();
			assertThat(result.unconfirmed()).as(outcome.name()).isOne();
			assertThat(transactions.marked).as(outcome.name()).hasValue(0);
		}
	}

	@Test
	void publisherExceptionBecomesUnknownAndAStaleConfirmTransitionIsNotSuccess() {
		FakeTransactions unavailable = new FakeTransactions(List.of(claim("123", REQUESTED_AT)));
		unavailable.renewal = new Renewal(
				RenewalStatus.RENEWED, claim("123", REQUESTED_AT));
		var unknown = relay(unavailable, (request, route) -> {
			throw new RuntimeException("transport detail");
		}).runOnce();
		assertThat(unknown.unconfirmed()).isOne();

		FakeTransactions replaced = new FakeTransactions(List.of(claim("123", REQUESTED_AT)));
		replaced.renewal = new Renewal(
				RenewalStatus.RENEWED, claim("123", REQUESTED_AT));
		replaced.markResult = false;
		var stale = relay(replaced, (request, route) -> PublishResult.CONFIRMED).runOnce();
		assertThat(stale.published()).isZero();
		assertThat(stale.skipped()).isOne();
	}

	private static PlaceEnrichmentOutboxRelayService relay(
			FakeTransactions transactions, PlaceEnrichmentMessagePublisherPort publisher) {
		return new PlaceEnrichmentOutboxRelayService(
				transactions, publisher, ignored -> { }, () -> TOKEN);
	}

	private static ClaimedOutbox claim(String providerPlaceId, Instant requestedAt) {
		return new ClaimedOutbox(
				UUID.fromString("11890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
				UUID.fromString("21890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
				UUID.fromString("31890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
				providerPlaceId, requestedAt, TOKEN, requestedAt.plusSeconds(30), 1);
	}

	private static final class FakeTransactions implements PlaceEnrichmentOutboxTransactions {

		private final List<ClaimedOutbox> claims;

		private final AtomicInteger marked = new AtomicInteger();

		private Renewal renewal;

		private boolean markResult = true;

		private FakeTransactions(List<ClaimedOutbox> claims) {
			this.claims = claims;
		}

		@Override
		public List<ClaimedOutbox> claimBatch(UUID claimToken) {
			assertThat(claimToken).isEqualTo(TOKEN);
			return this.claims;
		}

		@Override
		public Renewal renewForPublish(UUID outboxId, UUID claimToken) {
			assertThat(claimToken).isEqualTo(TOKEN);
			return this.renewal;
		}

		@Override
		public boolean markPublished(UUID outboxId, UUID claimToken) {
			this.marked.incrementAndGet();
			return this.markResult;
		}
	}
}
