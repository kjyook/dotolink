package com.pinpop.myhome.application.port.out;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read-only ranking projections over profile-backed owners. */
public interface PlaygroundRankingStore {
    enum Metric { TEN_WEEK, TEN_ALL_TIME, RICH }
    /** Value plus its sort-tie timestamp; earlier wins on equal value. */
    record Entry(UUID owner, long value, Instant at, String displayName, String bodyId, String outfitId, boolean visible) {}
    /** Top visible entries ordered by value DESC, at ASC, owner. {@code period} is a week or null for all-time. */
    List<Entry> top(Metric metric, LocalDate period, int limit);
    /** The owner's own entry regardless of visibility. */
    Optional<Entry> own(Metric metric, LocalDate period, UUID owner);
    /** Visible owners other than {@code owner} strictly ahead of (value, at). */
    long visibleAhead(Metric metric, LocalDate period, UUID owner, long value, Instant at);
    /** Members of the owner's current-week group with identity projections; empty when not joined. */
    record Member(UUID owner, String displayName, String bodyId, String outfitId, boolean visible) {}
    List<Member> groupMembers(UUID group);
    Optional<UUID> groupOf(UUID owner, LocalDate week);
}
