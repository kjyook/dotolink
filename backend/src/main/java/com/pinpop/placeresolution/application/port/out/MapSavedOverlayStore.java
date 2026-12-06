package com.pinpop.placeresolution.application.port.out;
import java.util.List;
import java.util.Map;
import java.util.UUID;
/** Read-only active owner overlay; never creates source/provider/card rows. */
public interface MapSavedOverlayStore {
    Map<String,UUID> find(UUID owner,List<String> providerPlaceIds);
    default Map<String,UUID> find(UUID owner,List<String> providerPlaceIds,long deadlineNanos,java.util.function.BooleanSupplier cancelled) {
        return find(owner,providerPlaceIds);
    }
}
