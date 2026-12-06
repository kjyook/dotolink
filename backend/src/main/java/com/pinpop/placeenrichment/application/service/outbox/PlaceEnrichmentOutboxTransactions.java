package com.pinpop.placeenrichment.application.service.outbox;

import java.util.List;
import java.util.UUID;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.ClaimedOutbox;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.Renewal;

/** Owns the short, independent JDBC transactions around one relay invocation. */
public interface PlaceEnrichmentOutboxTransactions {

	List<ClaimedOutbox> claimBatch(UUID claimToken);

	Renewal renewForPublish(UUID outboxId, UUID claimToken);

	boolean markPublished(UUID outboxId, UUID claimToken);
}
