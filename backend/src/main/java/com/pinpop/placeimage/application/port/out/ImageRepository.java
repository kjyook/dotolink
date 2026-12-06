package com.pinpop.placeimage.application.port.out;

import java.time.Instant;
import java.time.Duration;
import java.util.*;

/** Every mutation is its own short transaction; callers must not hold a transaction around image I/O. */
public interface ImageRepository {
    record Claim(UUID id, UUID placeId, long fence, Instant expiresAt) { }
    record PendingAsset(UUID id, String objectKey, String sourceOrigin, String sourceDigest,
        String selectionPath, int candidateOrder, int width, int height, int bytes, String contentHash) { }
    enum ReadState { NOT_COLLECTED, READY, EMPTY, FAILED, PENDING }
    record StoredAsset(UUID id, String objectKey, int order, int width, int height, int bytes, Instant collectedAt) { }
    record Current(ReadState status, List<StoredAsset> images) {
        public Current { images = List.copyOf(images); }
    }
    Optional<Claim> claim(UUID placeId, UUID deliveryId, Duration remaining);
    boolean reserve(Claim claim, PendingAsset asset, Duration remaining);
    boolean uploaded(Claim claim, UUID assetId, Duration remaining);
    boolean finish(Claim claim, List<UUID> assets, String reason, Duration remaining);
    default Optional<Claim> claim(UUID placeId, UUID deliveryId) { return claim(placeId, deliveryId, Duration.ofSeconds(2)); }
    default boolean reserve(Claim claim, PendingAsset asset) { return reserve(claim, asset, Duration.ofSeconds(2)); }
    default boolean uploaded(Claim claim, UUID assetId) { return uploaded(claim, assetId, Duration.ofSeconds(2)); }
    default boolean finish(Claim claim, List<UUID> assets, String reason) { return finish(claim, assets, reason, Duration.ofSeconds(2)); }
    /** Expired matching delivery only: no claim, candidate lookup or image I/O. */
    default boolean recoverExpired(UUID placeId, UUID deliveryId, Duration remaining) { return false; }
    Map<UUID, Current> current(Collection<UUID> placeIds);
}
