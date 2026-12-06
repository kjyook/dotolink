package com.pinpop.petcompanion.domain;

/** Nullable slots in wire order {@code time, category, region, period, visit}. */
public record PetSlots(PetTime time, PetCategory category, PetRegion region, PetPeriod period, PetVisit visit) {
    public static final PetSlots EMPTY = new PetSlots(null, null, null, null, null);
}
