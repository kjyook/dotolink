package com.pinpop.myhome.application.port.out;

import java.time.Instant;
import java.util.UUID;

/** Joins the source transaction: lifecycle lock and journal only, without an economic lock. */
public interface MyHomeActivityStore {
    void prepareOwner(UUID owner);
    Instant cutover();
    void append(UUID owner, String kind, UUID provider, UUID card, Instant occurredAt);
    default void appendNeutral(UUID owner,String kind,UUID rewardGroup,UUID card,Instant occurredAt) {
        throw new IllegalStateException("neutral activity persistence unavailable");
    }
}
