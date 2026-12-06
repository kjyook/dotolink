package com.pinpop.extractionjob.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Owner-bound recent job projection. This read never issues save proofs. */
public interface ReadRecentPostExtractions {
    List<Job> list(UUID owner, UUID epoch, boolean includeTikTok, Position after, int limit, long deadline);

    enum State { QUEUED, PROCESSING, READY, NO_CANDIDATE, FAILED }

    record Position(Instant acceptedAt, UUID jobId) { }

    record Job(UUID jobId, Instant acceptedAt, State state, Integer candidateCount, String platform, Source source) {
        @Override public String toString() { return "RecentPostExtraction[redacted]"; }
    }

    /** The key is the already verified canonical Instagram URL or TikTok event key. */
    record Source(String identityKey, String title, String thumbnailUrl) {
        @Override public String toString() { return "RecentPostExtractionSource[redacted]"; }
    }
}
