package com.pinpop.extractionjob.domain;

public record ExtractionBacklogPolicy(boolean enabled, int maximum) {
    public ExtractionBacklogPolicy {
        if (maximum < 1 || maximum > 6) throw new IllegalArgumentException("extraction backlog must be 1..6");
    }
    public static ExtractionBacklogPolicy off() { return new ExtractionBacklogPolicy(false, 6); }
    public boolean allows(long active) { return !enabled || active < maximum; }
}
