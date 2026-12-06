package com.pinpop.community.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Open-report queue and moderation decisions. */
public interface CommunityOperatorStore {
    /** Open reports grouped by target, most recent report first; keyset after {@code (afterAt, afterKey)} where the key is {@link Group#key()}. */
    List<Group> openGroups(Instant afterAt, UUID afterKey, int limit);

    /** A non-deleted post; locked for update when {@code lock}. */
    Optional<Content> post(UUID postId, boolean lock);

    /** A non-deleted comment; locked for update when {@code lock}. */
    Optional<Content> comment(UUID commentId, boolean lock);

    /** The reported user behind an OPEN USER report id. */
    Optional<UUID> reportedUser(UUID reportId);

    void setState(String kind, UUID id, String state);

    /** Closes the target's OPEN reports with {@code UPHELD} or {@code DISMISSED}; returns the count. */
    int closeReports(String kind, UUID targetId, String reviewState);

    void audit(UUID id, UUID actor, String kind, UUID targetId, String action);

    record Group(String kind, UUID target, int reports, Instant lastAt, UUID firstReportId, Map<String, Integer> reasons,
            UUID contextPostId, UUID contextCommentId) {
        /** The opaque external id and keyset key: the public content id, or for USER the oldest open report id (never the owner ID). */
        public UUID key() { return "USER".equals(kind) ? firstReportId : target; }

        @Override public String toString() { return "CommunityReportGroup[redacted]"; }
    }

    record Content(UUID id, UUID authorId, String body, String state) {
        @Override public String toString() { return "CommunityModeratedContent[redacted]"; }
    }
}
