package com.pinpop.savedplacecard.application.port.out.query.imagesv1;

import java.util.List;
import java.util.UUID;

@FunctionalInterface
public interface PlaceImageOwnerReader {
    record Card(UUID id, UUID providerPlaceId) { }
    List<Card> ownedActive(UUID ownerId, List<UUID> cardIds);
}
