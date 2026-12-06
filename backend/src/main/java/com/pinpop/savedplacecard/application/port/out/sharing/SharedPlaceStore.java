package com.pinpop.savedplacecard.application.port.out.sharing;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Owner card listing and public-place membership for community sharing; runs inside a neutral transaction. */
public interface SharedPlaceStore {
    /** ACTIVE cards of every origin, newest save first, keyset after {@code (afterSavedAt, afterCardId)} when given. */
    List<Card> activeCards(UUID owner, UUID epoch, Instant afterSavedAt, UUID afterCardId, int limit);

    Optional<Card> activeCard(UUID owner, UUID epoch, UUID cardId);

    /** Public place UUIDs among {@code publicIds} that the owner already holds as an ACTIVE card. */
    Set<UUID> heldPublicIds(UUID owner, UUID epoch, Collection<UUID> publicIds);

    Optional<UUID> activeCardForPublicId(UUID owner, UUID epoch, UUID publicId);

    /**
     * {@code origin} is NAVER, USER_CONFIRMED or KAKAO; {@code publicPlaceId} is set only for a NAVER card whose observation
     * is {@code NAVER_LOCAL_PUBLIC_V1} with NAVER_LOCAL evidence.
     */
    record Card(UUID cardId, Instant lastSavedAt, String origin, UUID publicPlaceId, String name, String providerCategoryRaw,
            String libraryCategory, String roadAddress, String lotAddress) {
        @Override public String toString() { return "SharedPlaceCard[redacted]"; }
    }
}
