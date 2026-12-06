package com.pinpop.placeenrichment.bootstrap.outbox;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.ClaimedOutbox;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.Renewal;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentOutboxTransactions;

import org.springframework.transaction.support.TransactionTemplate;

/** Opens a distinct local transaction for claim, per-row renewal and published transition. */
public final class JdbcPlaceEnrichmentOutboxTransactions
		implements PlaceEnrichmentOutboxTransactions {

	private final PlaceEnrichmentOutboxPersistencePort persistence;

	private final TransactionTemplate transactions;

	public JdbcPlaceEnrichmentOutboxTransactions(
			PlaceEnrichmentOutboxPersistencePort persistence,
			TransactionTemplate transactions) {
		this.persistence = Objects.requireNonNull(persistence, "persistence");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
	}

	@Override
	public List<ClaimedOutbox> claimBatch(UUID claimToken) {
		List<ClaimedOutbox> result = this.transactions.execute(
				ignored -> this.persistence.claimBatch(claimToken));
		return Objects.requireNonNull(result, "claim transaction result");
	}

	@Override
	public Renewal renewForPublish(UUID outboxId, UUID claimToken) {
		Renewal result = this.transactions.execute(
				ignored -> this.persistence.renewForPublish(outboxId, claimToken));
		return Objects.requireNonNull(result, "renew transaction result");
	}

	@Override
	public boolean markPublished(UUID outboxId, UUID claimToken) {
		Boolean result = this.transactions.execute(
				ignored -> this.persistence.markPublished(outboxId, claimToken));
		return Boolean.TRUE.equals(result);
	}
}
