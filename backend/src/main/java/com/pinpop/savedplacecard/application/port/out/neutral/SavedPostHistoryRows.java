package com.pinpop.savedplacecard.application.port.out.neutral;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;

/** Read-only, current owner-private sources derived from eligible saved-card links. */
public interface SavedPostHistoryRows {
    List<Post> list(Scope scope, Position after, int limit, Rights rights);

    Optional<Detail> detail(Scope scope, UUID sourceId, Position after, int limit, Rights rights);

    Map<SourceIdentity, UUID> match(Scope scope, List<SourceIdentity> identities, Rights rights);

    interface Rights extends BiPredicate<Scope, List<NeutralPlacePersistenceStore.Right>> { }

    enum Platform { INSTAGRAM, TIKTOK }

    record Scope(UUID owner, UUID epoch, boolean includeTikTok) { }

    record Position(Instant time, UUID id) { }

    /** Internal matching key. Never returns as part of a history HTTP response. */
    record SourceIdentity(Platform platform, String key) {
        @Override public String toString() { return "SavedPostIdentity[redacted]"; }
    }

    record Post(UUID sourceId, Platform platform, String title, String thumbnailUrl,
            Instant lastLinkedAt, long savedPlaceCount) {
        @Override public String toString() { return "SavedPostHistory[redacted]"; }
    }

    record Place(UUID cardId, String displayName, String address, Instant linkedAt) {
        @Override public String toString() { return "SavedPostHistoryPlace[redacted]"; }
    }

    record Detail(Post post, List<Place> places) {
        public Detail { places = List.copyOf(places); }
    }
}
