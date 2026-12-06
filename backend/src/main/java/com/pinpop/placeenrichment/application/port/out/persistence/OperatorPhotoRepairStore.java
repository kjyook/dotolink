package com.pinpop.placeenrichment.application.port.out.persistence;

import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Root;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OperatorPhotoRepairStore {
    enum DescriptionState { UNAVAILABLE, PRESENT, HAS_PHOTOS }
    record StoredResult(UUID publicPlaceId, String status, String reason, Instant retryAt) { }
    record Receipt(String digest, List<StoredResult> results) { }

    boolean schemaReady();
    Instant clock();
    Optional<UUID> currentEpoch();
    boolean hasActiveCard(UUID epoch, UUID place);
    boolean activeAccount(UUID actor);
    List<Root> savedRoots(UUID epoch, UUID after, int limit);
    DescriptionState descriptionState(Root root, List<SharedEnrichmentSourceProfile> profiles, Instant now);
    Optional<Receipt> receipt(UUID actor, String key);
    void record(UUID actor, String key, String digest, Instant now, Instant expires, List<StoredResult> results);
}
