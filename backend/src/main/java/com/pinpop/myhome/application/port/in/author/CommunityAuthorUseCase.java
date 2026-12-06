package com.pinpop.myhome.application.port.in.author;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Community author pseudonyms owned by My Home: the playground display name and the My Home avatar selection.
 * Never exposes provider identity, and community display ignores {@code rankingVisible}.
 */
public interface CommunityAuthorUseCase {
    String ANONYMOUS = "익명 다람쥐";

    /** Non-fatal V56 playground schema readiness; never throws. */
    boolean ready();

    /** First community write: under the owner lock, reuses the existing name or creates a {@code ranking_visible=false} profile. */
    Author ensure(UUID owner);

    /** Read-only batch lookup; owners without a profile are absent and render as {@link #ANONYMOUS}. */
    Map<UUID, Author> lookup(Collection<UUID> owners);

    /** {@code bodyId} and {@code outfitId} are null when the owner has no My Home avatar selection. */
    record Author(String displayName, String bodyId, String outfitId) {
        public Author {
            if (displayName == null || displayName.isBlank()) throw new IllegalArgumentException("displayName required");
        }
        @Override public String toString() { return "CommunityAuthor[redacted]"; }
    }

    final class Unavailable extends RuntimeException {
        public Unavailable() { super("Community author unavailable", null, false, false); }
    }
}
