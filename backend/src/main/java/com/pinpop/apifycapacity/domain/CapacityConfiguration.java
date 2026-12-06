package com.pinpop.apifycapacity.domain;

/** Configuration is compared to the durable authority, never written by a replica. */
public record CapacityConfiguration(boolean enabled, String accountScope, int capacity, long generation) {
    public CapacityConfiguration {
        if (capacity < 1 || capacity > 4 || generation < 1)
            throw new IllegalArgumentException("invalid Apify capacity or generation");
        accountScope = accountScope == null ? "" : accountScope;
        if ((!accountScope.isEmpty() && !accountScope.matches("[A-Za-z0-9_-]{1,64}"))
                || (enabled && accountScope.isEmpty()))
            throw new IllegalArgumentException("invalid Apify capacity account scope");
    }
    @Override public String toString() { return "CapacityConfiguration[redacted]"; }
}
