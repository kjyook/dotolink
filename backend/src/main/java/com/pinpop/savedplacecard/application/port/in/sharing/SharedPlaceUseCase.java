package com.pinpop.savedplacecard.application.port.in.sharing;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Members-only place sharing for the community. Only {@code NAVER_LOCAL_PUBLIC_V1} cards are shareable and only public
 * place facts leave this port: name, category label, a two-unit region label and photo availability. Memos, tags,
 * visit state, sources, coordinates, full addresses, card identifiers of other users and owner-private images never do.
 */
public interface SharedPlaceUseCase {
    String SCHEME = "NAVER_LOCAL_PUBLIC_V1";
    int ATTACHABLE_PAGE = 20;

    /** A public place reference; {@code placeId} is the public place UUID of {@link #SCHEME}. */
    record PlaceRef(UUID placeId) {
        public PlaceRef { if (placeId == null) throw new IllegalArgumentException("placeId required"); }
        @Override public String toString() { return "SharedPlaceRef[redacted]"; }
    }

    enum Reason { OWNER_PRIVATE, USER_CONFIRMED, LEGACY_PROVIDER }

    /** {@code cardId} is the requester's own card and is returned only to that requester. */
    record Attachable(UUID cardId, String name, String categoryLabel, String regionLabel, boolean thumbnailAvailable,
            boolean shareable, Reason reason) {
        @Override public String toString() { return "AttachablePlace[redacted]"; }
    }

    record AttachablePage(List<Attachable> items, String nextCursor) {
        public AttachablePage { items = List.copyOf(items); }
    }

    /** Unavailable places carry no facts (tombstone). */
    record Projection(boolean available, String name, String categoryLabel, String regionLabel, boolean thumbnailAvailable) {
        public static final Projection TOMBSTONE = new Projection(false, null, null, null, false);
        @Override public String toString() { return "SharedPlaceProjection[redacted]"; }
    }

    record Saved(UUID cardId, boolean created) { }

    record Image(byte[] webp, Instant displayUntil) {
        @Override public String toString() { return "SharedPlaceImage[redacted]"; }
    }

    AttachablePage attachable(UUID owner, String cursor, long deadlineNanos);

    /**
     * As {@link #attachable(UUID, String, long)}; when no photo read lease is available the page is still answered with
     * {@code thumbnailAvailable=false} and {@code photoSkipped} runs once.
     */
    default AttachablePage attachable(UUID owner, String cursor, long deadlineNanos, Runnable photoSkipped) {
        return attachable(owner, cursor, deadlineNanos);
    }

    Optional<Attachable> attachableCard(UUID owner, UUID cardId, long deadlineNanos);

    /** As {@link #attachableCard(UUID, UUID, long)} with the photo-lease fallback of {@link #attachable(UUID, String, long, Runnable)}. */
    default Optional<Attachable> attachableCard(UUID owner, UUID cardId, long deadlineNanos, Runnable photoSkipped) {
        return attachableCard(owner, cardId, deadlineNanos);
    }

    /** Re-verifies ownership, ACTIVE state and shareability; any failure is {@link Code#NOT_SHAREABLE}. */
    List<PlaceRef> resolveForAttachment(UUID owner, List<UUID> cardIds, long deadlineNanos);

    /** Current public projection gated by the live shared-projection rights of each place. */
    Map<PlaceRef, Projection> project(UUID viewer, Collection<PlaceRef> refs, long deadlineNanos);

    /**
     * As {@link #project(UUID, Collection, long)}; when no photo read lease is available the rights decision and facts are
     * unchanged, only {@code thumbnailAvailable} is false, and {@code photoSkipped} runs once.
     */
    default Map<PlaceRef, Projection> project(UUID viewer, Collection<PlaceRef> refs, long deadlineNanos, Runnable photoSkipped) {
        return project(viewer, refs, deadlineNanos);
    }

    Set<PlaceRef> savedRefs(UUID viewer, Collection<PlaceRef> refs, long deadlineNanos);

    /** Creates the viewer's own card through the neutral save path; replays by {@code idempotencyKey} (UUIDv4). */
    Saved saveShared(UUID viewer, PlaceRef ref, String idempotencyKey, long deadlineNanos);

    /** The one published shared-enrichment photo of the place, re-checked after the object read; no read lease is {@link Code#UNAVAILABLE}. */
    Optional<Image> representativeImage(UUID viewer, PlaceRef ref, long deadlineNanos);

    enum Code { REQUEST_INVALID, NOT_SHAREABLE, PLACE_UNAVAILABLE, IDEMPOTENCY_CONFLICT, UNAVAILABLE }

    final class Rejected extends RuntimeException {
        private final Code code;
        public Rejected(Code code) { super(code.name(), null, false, false); this.code = code; }
        public Code code() { return code; }
    }
}
