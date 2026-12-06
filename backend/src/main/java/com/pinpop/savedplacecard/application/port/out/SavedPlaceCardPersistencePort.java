package com.pinpop.savedplacecard.application.port.out;

import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds;

/** Transaction-scoped persistence operation. The bootstrap layer supplies the transaction. */
@FunctionalInterface
public interface SavedPlaceCardPersistencePort {

	SavedPlaceCardPersistenceResult save(
			SavedPlaceCardBatch batch, SavedPlaceCardPersistenceIds ids);

	default SavedPlaceCardPersistenceResult save(
			SavedPlaceCardBatch batch, SavedPlaceCardPersistenceIds ids,
			SavedPlaceCardV3ReplayVerifierPort.Binding replayBinding) {
		return save(batch, ids);
	}
}
