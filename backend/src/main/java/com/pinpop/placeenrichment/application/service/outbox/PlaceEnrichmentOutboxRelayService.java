package com.pinpop.placeenrichment.application.service.outbox;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.placeenrichment.application.port.in.scheduling.RunPlaceEnrichmentOutboxRelayUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishResult;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.Route;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.RenewalStatus;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Event;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Operation;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Outcome;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Provider;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Reason;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Stage;

/** Bounded transaction-publish-transaction relay; the publisher is never called in JDBC scope. */
public final class PlaceEnrichmentOutboxRelayService
		implements RunPlaceEnrichmentOutboxRelayUseCase {

	private final PlaceEnrichmentOutboxTransactions transactions;

	private final PlaceEnrichmentMessagePublisherPort publisher;

	private final PlaceEnrichmentObservation observation;

	private final Supplier<UUID> claimTokens;

	public PlaceEnrichmentOutboxRelayService(
			PlaceEnrichmentOutboxTransactions transactions,
			PlaceEnrichmentMessagePublisherPort publisher,
			PlaceEnrichmentObservation observation) {
		this(transactions, publisher, observation, UUID::randomUUID);
	}

	PlaceEnrichmentOutboxRelayService(
			PlaceEnrichmentOutboxTransactions transactions,
			PlaceEnrichmentMessagePublisherPort publisher,
			PlaceEnrichmentObservation observation,
			Supplier<UUID> claimTokens) {
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.publisher = Objects.requireNonNull(publisher, "publisher");
		this.observation = Objects.requireNonNull(observation, "observation");
		this.claimTokens = Objects.requireNonNull(claimTokens, "claimTokens");
	}

	@Override
	public RelayResult runOnce() {
		long started = System.nanoTime();
		UUID token = Objects.requireNonNull(this.claimTokens.get(), "claim token");
		var claims = this.transactions.claimBatch(token);
		int published = 0;
		int skipped = 0;
		int unconfirmed = 0;
		for (var claimed : claims) {
			var renewal = this.transactions.renewForPublish(claimed.outboxId(), token);
			if (renewal.status() == RenewalStatus.REQUESTED_AT_MISMATCH) {
				record(Outcome.FAILED, Reason.UNEXPECTED_INTERNAL, started, 1);
				throw new PlaceEnrichmentOutboxInvariantException();
			}
			if (renewal.status() == RenewalStatus.STALE_OR_EXPIRED) {
				skipped++;
				record(Outcome.PAUSED, Reason.STALE_FENCE, started, 1);
				continue;
			}
			var authoritative = renewal.claim();
			PublishResult result;
			try {
				result = this.publisher.publish(new PublishRequest(
						authoritative.jobId(), authoritative.providerPlaceExternalId(),
						authoritative.requestedAt()).withTraceparent(authoritative.originTraceparent()), Route.PRIMARY);
			}
			catch (RuntimeException failure) {
				result = PublishResult.PUBLISH_UNKNOWN;
			}
			if (result.confirmed()) {
				if (this.transactions.markPublished(authoritative.outboxId(), token)) {
					published++;
					record(Outcome.SUCCEEDED, Reason.NONE, started, 1);
				}
				else {
					skipped++;
					record(Outcome.PAUSED, Reason.STALE_FENCE, started, 1);
				}
			}
			else {
				unconfirmed++;
				record(Outcome.PAUSED, reason(result), started, 1);
			}
		}
		return new RelayResult(claims.size(), published, skipped, unconfirmed);
	}

	private static Reason reason(PublishResult result) {
		return Reason.valueOf(result.telemetryReason());
	}

	private void record(Outcome outcome, Reason reason, long started, int count) {
		try {
			this.observation.record(new Event(Provider.NONE, Operation.NONE,
					Stage.OUTBOX_RELAY, outcome, reason,
					Duration.ofNanos(Math.max(0L, System.nanoTime() - started)), count));
		}
		catch (RuntimeException ignored) {
			// Telemetry must not affect durable relay decisions.
		}
	}
}
