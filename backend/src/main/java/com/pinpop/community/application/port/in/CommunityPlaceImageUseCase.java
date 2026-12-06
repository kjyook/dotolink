package com.pinpop.community.application.port.in;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The place photo of a post visible to the viewer; empty when the post or photo is not visible (404). */
public interface CommunityPlaceImageUseCase {
    record Image(byte[] webp, Instant displayUntil) { }

    /** Throws COMMUNITY_UNAVAILABLE while the community is closed, TEMPORARILY_UNAVAILABLE while its state is unknown. */
    default void requireAvailable() { }

    Optional<Image> image(UUID viewer, UUID postId, int position, long deadlineNanos);
}
