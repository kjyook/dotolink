package com.pinpop.placeimage.application.port.in;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
public interface PlaceImageQueryUseCase {
    Map<UUID, PlaceImages.Current> current(Collection<UUID> providerPlaceIds);
}
