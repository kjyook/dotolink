package com.pinpop.extractionjob.application.port.in;

import java.time.Instant;
import java.util.UUID;

/** Runtime policy for technical readiness, internal access and the permitted use of YouTube results. */
public interface YoutubeAdmissionPolicy {
    boolean ready();

    boolean permits(UUID ownerId, Instant acceptedAt);
}
