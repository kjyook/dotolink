package com.pinpop.savedplacecard.application.port.in;

@FunctionalInterface
public interface SavePlaceCardBatchUseCase {

	SavePlaceCardBatchResult save(SavePlaceCardBatchCommand command);
}
