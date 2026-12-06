package com.pinpop.placeimage.application.port.in;
import java.util.List;
import java.util.UUID;
public interface PlaceImageCollectionUseCase {
    PlaceImages.Result collect(UUID providerPlaceId, UUID deliveryId, List<PlaceImages.Candidate> candidates);
    default PlaceImages.Result collect(UUID providerPlaceId, UUID deliveryId, List<PlaceImages.Candidate> candidates,
            PlaceImages.SelectionSummary selection) {
        return collect(providerPlaceId, deliveryId, candidates);
    }
    /** Terminal redelivery only reconciles an expired run; it never restores candidates or starts image I/O. */
    default void recover(UUID providerPlaceId, UUID deliveryId) { }
}
