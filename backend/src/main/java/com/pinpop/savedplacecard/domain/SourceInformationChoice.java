package com.pinpop.savedplacecard.domain;

import java.util.Objects;
import java.util.UUID;

public record SourceInformationChoice(UUID expectedCardId, Long expectedRevision, Decision decision) {
    public enum Decision { AUTO, KEEP_EXISTING, USE_INCOMING }
    public SourceInformationChoice {
        Objects.requireNonNull(decision);
        if ((expectedCardId == null) != (expectedRevision == null)
                || expectedRevision != null && (expectedRevision < 1 || expectedRevision > 9_007_199_254_740_991L))
            throw new IllegalArgumentException("source information version");
    }
    @Override public String toString() { return "SourceInformationChoice[redacted]"; }
}
