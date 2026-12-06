package com.pinpop.savedplacecard.application.port.in.query.imagesv1;

@FunctionalInterface
public interface QueryPlaceImagesUseCase {
    PlaceImageBatch.Result query(PlaceImageBatch.Query query);
}
